#!/usr/bin/env python3
"""Generate a CycloneDX 1.5 JSON SBOM for the LOCK WALLET release APK.

Input: output of `./gradlew :app:dependencies --configuration releaseRuntimeClasspath -q` (file or stdin)
       + gradle/verification-metadata.xml (sha256 of the exact artifacts Gradle verified).
Hardened against XXE/entity expansion and path traversal (§3.3, §3.4).
Usage:
  tools/sbom.py deps.txt --version 5.8.0 --apk-sha256 <hex> -o dist/LockWallet-5.8.0.cdx.json
"""
import argparse
import hashlib
import json
import re
import sys
import tomllib
import uuid
import xml.etree.ElementTree as stdlib_et
from pathlib import Path

try:
    import defusedxml.ElementTree as safe_et  # type: ignore
except ImportError:
    safe_et = None

MAX_INPUT_BYTES = 16 * 1024 * 1024
VERSION_RE = re.compile(r"^[A-Za-z0-9._+\-]{1,64}$")
SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
FORBIDDEN_XML_DECL = re.compile(rb"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE)
LINE = re.compile(r"^[\s|\\+`-]*([A-Za-z0-9_.\-]+):([A-Za-z0-9_.\-]+):?([^\s]*)(?:\s*->\s*([^\s]+))?")


def safe_read_bytes(path: Path, max_bytes: int, root_dir: Path | None = None) -> bytes:
    if path.is_symlink():
        raise ValueError(f"Refusing symlink path: {path}")
    resolved = path.resolve(strict=True)
    if root_dir is not None and not resolved.is_relative_to(root_dir):
        raise ValueError(f"Path escapes authorized root {root_dir}: {resolved}")
    if not resolved.is_file():
        raise ValueError(f"Not a regular file: {resolved}")
    size = resolved.stat().st_size
    if size > max_bytes:
        raise ValueError(f"File exceeds {max_bytes} bytes: {resolved}")
    return resolved.read_bytes()


def safe_parse_xml_bytes(raw: bytes):
    if len(raw) > MAX_INPUT_BYTES:
        raise ValueError("XML input exceeds maximum size")
    if FORBIDDEN_XML_DECL.search(raw):
        raise ValueError("Forbidden DOCTYPE/ENTITY declaration in XML input")
    if safe_et is not None:
        return safe_et.fromstring(raw)
    return stdlib_et.fromstring(raw)


def resolved_deps(text: str) -> dict:
    out = {}
    for raw in text.splitlines():
        if not re.match(r"^[\s|\\+`-]+", raw) or "project :" in raw:
            continue
        m = LINE.match(raw)
        if not m:
            continue
        g, a, v, arrow = m.groups()
        ver = arrow or v
        ver = ver.strip("()*c ").split("{")[0]
        if not ver or ver in ("(*)", "(c)", "(n)"):
            continue
        out[(g, a)] = ver
    return out


def hashes(meta_path: Path, repo_root: Path) -> dict:
    ns = {"v": "https://schema.gradle.org/dependency-verification"}
    res = {}
    raw = safe_read_bytes(meta_path, MAX_INPUT_BYTES, root_dir=repo_root)
    root = safe_parse_xml_bytes(raw)
    for comp in root.iterfind(".//v:components/v:component", ns):
        key = (comp.get("group"), comp.get("name"), comp.get("version"))
        for art in comp.iterfind("v:artifact", ns):
            n = art.get("name") or ""
            s = art.find("v:sha256", ns)
            if s is None or n.endswith(("-sources.jar", "-javadoc.jar")):
                continue
            # L-65: prefer the exact release artifact ({name}-{version}.jar/.aar) over
            # suffixed variants (e.g. kotlin-stdlib-*-all.jar, which sorts first because
            # '-' < '.') and over metadata files, so the recorded hash is the artifact
            # that actually lands on the release runtime classpath.
            plain = f"{comp.get('name')}-{comp.get('version')}"
            if n in (plain + ".jar", plain + ".aar"):
                rank = 0
            elif n.endswith((".jar", ".aar")):
                rank = 1
            elif n.endswith(".module"):
                rank = 2
            else:
                rank = 3
            res.setdefault(key, []).append((rank, n, s.get("value")))
    for k in res:
        res[k] = [(n, v) for _, n, v in sorted(res[k])]
    return res


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("deps", nargs="?")
    ap.add_argument("--root", default=".")
    ap.add_argument("--meta", default="gradle/verification-metadata.xml")
    ap.add_argument("--cargo-lock")
    ap.add_argument("--version", required=True)
    ap.add_argument("--apk-sha256")
    ap.add_argument("--native-lib", action="append", default=[],
                    help="Built native .so extracted from the unsigned APK; repeatable. "
                         "The parent directory name is used as the ABI (e.g. arm64-v8a).")
    ap.add_argument("--strict", action="store_true",
                    help="Fail (exit 1) if any Maven component lacks a SHA-256 or if "
                         "--apk-sha256 was not given. Used by CI; local runs stay lenient.")
    ap.add_argument("-o", "--out", required=True)
    a = ap.parse_args()

    if not VERSION_RE.match(a.version):
        print("Invalid --version format", file=sys.stderr)
        return 1
    if a.apk_sha256 and not SHA256_RE.match(a.apk_sha256):
        print("Invalid --apk-sha256 (expected 64 hex chars)", file=sys.stderr)
        return 1

    repo_root = Path(a.root).resolve(strict=True)
    if a.deps:
        text = safe_read_bytes(Path(a.deps), MAX_INPUT_BYTES).decode("utf-8", errors="strict")
    else:
        raw_stdin = sys.stdin.buffer.read(MAX_INPUT_BYTES + 1)
        if len(raw_stdin) > MAX_INPUT_BYTES:
            print("stdin exceeds maximum allowed size", file=sys.stderr)
            return 1
        text = raw_stdin.decode("utf-8", errors="strict")

    deps = resolved_deps(text)
    hs = hashes(repo_root / a.meta, repo_root)
    comps, missing = [], []
    for (g, n), v in sorted(deps.items()):
        purl = f"pkg:maven/{g}/{n}@{v}"
        c = {"type": "library", "bom-ref": purl, "group": g, "name": n, "version": v, "purl": purl}
        h = hs.get((g, n, v))
        if h:
            c["hashes"] = [{"alg": "SHA-256", "content": h[0][1]}]
        elif not n.endswith("-bom") and n != "bom":
            missing.append(purl)
        comps.append(c)

    if a.cargo_lock:
        cargo_raw = safe_read_bytes(Path(a.cargo_lock), MAX_INPUT_BYTES, root_dir=repo_root)
        cargo_doc = tomllib.loads(cargo_raw.decode("utf-8", errors="strict"))
        for pkg in sorted(cargo_doc.get("package", []), key=lambda p: (p.get("name", ""), p.get("version", ""))):
            cname = pkg.get("name", "")
            cver = pkg.get("version", "")
            if not cname or not cver:
                continue
            purl = f"pkg:cargo/{cname}@{cver}"
            comp = {"type": "library", "bom-ref": purl, "name": cname, "version": cver, "purl": purl}
            csum = pkg.get("checksum")
            if isinstance(csum, str) and SHA256_RE.match(csum):
                comp["hashes"] = [{"alg": "SHA-256", "content": csum.lower()}]
            else:
                # M-36: git dependencies carry no registry checksum in Cargo.lock; record
                # the pinned git revision as VCS provenance instead of emitting the
                # component silently without any verifiable origin.
                src = pkg.get("source")
                if isinstance(src, str) and src.startswith("git+"):
                    comp["externalReferences"] = [{"type": "vcs", "url": src[len("git+"):]}]
                    if "#" in src:
                        rev = src.rsplit("#", 1)[1]
                        if rev:
                            comp["properties"] = [{"name": "lockwallet:cargo-git-rev", "value": rev}]
            comps.append(comp)

    # L-66: record the SHA-256 of each built native .so (extracted from the unsigned
    # APK) so the final binary — not just its Rust source crates — is attested.
    for lib_path in a.native_lib:
        raw = safe_read_bytes(Path(lib_path), MAX_INPUT_BYTES)
        digest = hashlib.sha256(raw).hexdigest()
        abi = Path(lib_path).parent.name
        name = f"lockwallet-privacy-jni-{abi}"
        purl = f"pkg:generic/{name}@{a.version}"
        comps.append({
            "type": "library",
            "bom-ref": purl,
            "name": name,
            "version": a.version,
            "purl": purl,
            "hashes": [{"alg": "SHA-256", "content": digest}],
            "properties": [{"name": "lockwallet:apk-entry", "value": f"lib/{abi}/liblockwallet_privacy.so"}],
        })

    app = {
        "type": "application",
        "bom-ref": "lockwallet-app",
        "name": "LockWallet",
        "version": a.version,
        "licenses": [{"license": {"id": "Apache-2.0"}}],
    }
    if a.apk_sha256:
        app["hashes"] = [{"alg": "SHA-256", "content": a.apk_sha256.lower()}]

    bom = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "serialNumber": "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, f"lockwallet/{a.version}/{a.apk_sha256}")),
        "version": 1,
        "metadata": {"component": app, "tools": [{"name": "lockwallet tools/sbom.py"}]},
        "components": comps,
        "dependencies": [{"ref": "lockwallet-app", "dependsOn": [c["bom-ref"] for c in comps]}],
    }
    out_path = Path(a.out).expanduser()
    if out_path.exists() and out_path.is_symlink():
        print(f"Refusing to write through symlink: {out_path}", file=sys.stderr)
        return 1
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(bom, indent=2, sort_keys=False) + "\n", encoding="utf-8")
    print(f"SBOM: {len(comps)} components, {len(comps) - len(missing)} with SHA-256; without hash: {len(missing)}")
    for m in missing:
        print("  no-hash:", m)
    # L-64: in CI the SBOM must fail loudly instead of degrading silently; the
    # Gradle verification gate normally prevents hash-less components from reaching
    # this point, so a failure here means the gate itself was bypassed.
    if a.strict:
        problems = list(missing)
        if not a.apk_sha256:
            problems.append("<root component: --apk-sha256 is required in --strict mode>")
        if problems:
            print(f"STRICT: refusing SBOM with {len(problems)} unprovenanced component(s)", file=sys.stderr)
            for p in problems:
                print(f"  unprovenanced: {p}", file=sys.stderr)
            return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
