#!/usr/bin/env python3
"""Generate a CycloneDX 1.5 JSON SBOM for the LOCK WALLET release APK.

Input: output of `./gradlew :app:dependencies --configuration releaseRuntimeClasspath -q` (file or stdin)
       + gradle/verification-metadata.xml (sha256 of the exact artifacts Gradle verified).
Hardened against XXE/entity expansion and path traversal (§3.3, §3.4).
Usage:
  tools/sbom.py deps.txt --version 5.8.0 --apk-sha256 <hex> -o dist/LockWallet-5.8.0.cdx.json
"""
import argparse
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
            rank = 0 if n.endswith((".jar", ".aar")) else 1 if n.endswith(".module") else 2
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
            comps.append(comp)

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
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
