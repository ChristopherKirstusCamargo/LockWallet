#!/usr/bin/env python3
"""
LOCK WALLET — SECURITY VERIFICATION REPORT & CURVE GENERATOR

Parses real JUnit XML test reports across all Gradle modules, Rust cargo test
output, and deterministic per-domain campaign metrics under
`build/verification-metrics/*.json`, then generates:
  - docs/verification/final-report.json
  - docs/verification/verification-curve.svg

Hardened against XXE/entity expansion and path traversal (§3.3, §3.4).
"""

from __future__ import annotations

import argparse
import datetime
import html
import json
import pathlib
import platform
import re
import subprocess
import sys
import xml.etree.ElementTree as stdlib_et

try:
    import defusedxml.ElementTree as safe_et  # type: ignore
except ImportError:
    safe_et = None

MAX_XML_BYTES = 8 * 1024 * 1024
MAX_JSON_BYTES = 2 * 1024 * 1024
MAX_LOG_BYTES = 8 * 1024 * 1024
FORBIDDEN_XML_DECL = re.compile(rb"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE)

DOMAIN_ORDER = [
    ("A_cryptography", "A. Cryptography", ":core:crypto"),
    ("B_custody_auth", "B. Custody & Auth", ":custody:local"),
    ("C_solana_tx_integrity", "C. Solana & TX Integrity", ":core:solana"),
    ("D_rpc_communication", "D. RPC Communication", ":data:rpc"),
    ("E_policies_and_states", "E. Policies & States", ":app"),
    ("F_app_and_integrity", "F. App & Integrity", ":app"),
]

JUNIT_DIRS = [
    ("core:crypto", "core/crypto/build/test-results/test"),
    ("core:solana", "core/solana/build/test-results/test"),
    ("data:rpc", "data/rpc/build/test-results/test"),
    ("data:price", "data/price/build/test-results/test"),
    ("custody:local", "custody/local/build/test-results/testDebugUnitTest"),
    ("app", "app/build/test-results/testDebugUnitTest"),
]


def resolve_contained(root: pathlib.Path, candidate: pathlib.Path, must_exist: bool = True) -> pathlib.Path:
    if candidate.exists() and candidate.is_symlink():
        raise ValueError(f"Symlink disallowed inside repository path: {candidate}")
    resolved = candidate.resolve(strict=must_exist)
    if not resolved.is_relative_to(root):
        raise ValueError(f"Path {resolved} escapes repository root {root}")
    return resolved


def safe_parse_xml(path: pathlib.Path, root: pathlib.Path):
    resolved = resolve_contained(root, path, must_exist=True)
    if not resolved.is_file():
        raise ValueError(f"Expected regular XML file: {resolved}")
    size = resolved.stat().st_size
    if size > MAX_XML_BYTES:
        raise ValueError(f"XML report exceeds {MAX_XML_BYTES} bytes: {resolved}")
    raw = resolved.read_bytes()
    if FORBIDDEN_XML_DECL.search(raw):
        raise ValueError(f"Forbidden DOCTYPE/ENTITY in XML report: {resolved}")
    if safe_et is not None:
        return safe_et.fromstring(raw)
    return stdlib_et.fromstring(raw)


def parse_junit_reports(root: pathlib.Path) -> dict:
    total = 0
    failures = 0
    errors = 0
    skipped = 0
    total_time_s = 0.0
    by_module = {}

    for mod, rel in JUNIT_DIRS:
        d_candidate = root / rel
        m_tests = m_fail = m_err = m_skip = 0
        m_time = 0.0
        if d_candidate.exists():
            d = resolve_contained(root, d_candidate, must_exist=True)
            if d.is_dir():
                for xml_path in sorted(d.glob("TEST-*.xml")):
                    suite = safe_parse_xml(xml_path, root)
                    t = int(suite.attrib.get("tests", 0))
                    f = int(suite.attrib.get("failures", 0))
                    e = int(suite.attrib.get("errors", 0))
                    s = int(suite.attrib.get("skipped", 0))
                    tm = float(suite.attrib.get("time", 0.0))
                    m_tests += t
                    m_fail += f
                    m_err += e
                    m_skip += s
                    m_time += tm
        passed = m_tests - m_fail - m_err - m_skip
        by_module[mod] = {
            "executed": m_tests,
            "passed": passed,
            "failed": m_fail + m_err,
            "skipped": m_skip,
            "duration_s": round(m_time, 3),
        }
        total += m_tests
        failures += m_fail
        errors += m_err
        skipped += m_skip
        total_time_s += m_time

    return {
        "executed": total,
        "passed": total - failures - errors - skipped,
        "failed": failures + errors,
        "skipped": skipped,
        "duration_s": round(total_time_s, 3),
        "by_module": by_module,
    }


def parse_rust_tests(rust_log_path: pathlib.Path | None, root: pathlib.Path) -> dict:
    if not rust_log_path or not rust_log_path.exists():
        return {"executed": 0, "passed": 0, "failed": 0, "skipped": 0, "source": "not_provided"}
    resolved = resolve_contained(root, rust_log_path, must_exist=True)
    if not resolved.is_file() or resolved.stat().st_size > MAX_LOG_BYTES:
        raise RuntimeError(f"Invalid or oversized Rust log: {resolved}")
    txt = resolved.read_text(encoding="utf-8", errors="replace")
    m = re.search(
        r"test result:\s+\w+\.\s+(\d+)\s+passed;\s+(\d+)\s+failed;\s+(\d+)\s+ignored",
        txt,
    )
    if not m:
        raise RuntimeError(f"Could not parse Rust test summary in {resolved}")
    passed, failed, ignored = int(m.group(1)), int(m.group(2)), int(m.group(3))
    return {
        "executed": passed + failed + ignored,
        "passed": passed,
        "failed": failed,
        "skipped": ignored,
        "source": str(resolved.relative_to(root)),
    }


def load_domain_metrics(metrics_dir: pathlib.Path, root: pathlib.Path) -> list[dict]:
    resolved_dir = resolve_contained(root, metrics_dir, must_exist=True)
    domains = []
    for key, label, module in DOMAIN_ORDER:
        p = resolve_contained(root, resolved_dir / f"{key}.json", must_exist=True)
        if not p.is_file() or p.stat().st_size > MAX_JSON_BYTES:
            raise RuntimeError(f"Invalid or missing verification campaign metrics file: {p}")
        data = json.loads(p.read_text(encoding="utf-8"))
        data["label"] = label
        data["expected_module"] = module
        domains.append(data)
    return domains


def git_commit(root: pathlib.Path) -> str:
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, shell=False, text=True).strip()


def git_short(root: pathlib.Path) -> str:
    return subprocess.check_output(["git", "rev-parse", "--short=10", "HEAD"], cwd=root, shell=False, text=True).strip()


def render_svg(report: dict) -> str:
    domains = report["domains"]
    total_samples = report["campaign"]["total_samples_verified"]
    commit_short = report["metadata"]["commit_short"]
    date_iso = report["metadata"]["executed_at_utc"][:10]
    junit = report["junit"]
    rust = report["rust"]

    points = [("Start", 0)]
    acc = 0
    for d in domains:
        acc += d["samples_verified"]
        short_lbl = d["label"].split(". ", 1)[1]
        points.append((short_lbl, acc))

    max_y = max(100_000, total_samples)
    w, h = 920, 440
    left, right, top, bottom = 86, 868, 92, 344
    pw = right - left
    ph = bottom - top

    def x_at(idx: int) -> float:
        return left + (pw * idx) / (len(points) - 1)

    def y_at(val: int) -> float:
        return bottom - (ph * val) / max_y

    milestones = [10_000, 25_000, 50_000, 75_000, 100_000]
    grid_lines = []
    for mv in milestones:
        if mv <= max_y:
            yy = y_at(mv)
            lbl = f"{mv:,}".replace(",", ".")
            grid_lines.append(
                f'<line x1="{left}" y1="{yy:.1f}" x2="{right}" y2="{yy:.1f}" stroke="#262626" stroke-width="1" stroke-dasharray="3 4"/>'
            )
            grid_lines.append(
                f'<text x="{left - 12}" y="{yy + 4:.1f}" fill="#8c8c8c" font-size="11" text-anchor="end" font-family="ui-monospace, SFMono-Regular, Menlo, monospace">{lbl}</text>'
            )

    poly_pts = " ".join(f"{x_at(i):.1f},{y_at(v):.1f}" for i, (_, v) in enumerate(points))
    area_pts = f"{x_at(0):.1f},{bottom:.1f} " + poly_pts + f" {x_at(len(points) - 1):.1f},{bottom:.1f}"

    node_elems = []
    for i, (lbl, val) in enumerate(points):
        cx, cy = x_at(i), y_at(val)
        is_end = i == len(points) - 1
        r = "5.5" if is_end else "4"
        fill = "#ffffff" if is_end else "#0a0a0a"
        node_elems.append(
            f'<circle cx="{cx:.1f}" cy="{cy:.1f}" r="{r}" fill="{fill}" stroke="#f5f5f5" stroke-width="2"/>'
        )
        if i > 0:
            v_str = f"{val:,}".replace(",", ".")
            dy = -14 if not is_end else -15
            node_elems.append(
                f'<text x="{cx:.1f}" y="{cy + dy:.1f}" fill="#e5e5e5" font-size="11" font-weight="600" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, Menlo, monospace">{v_str}</text>'
            )
        node_elems.append(
            f'<text x="{cx:.1f}" y="{bottom + 22}" fill="#a3a3a3" font-size="10.5" text-anchor="middle" font-family="-apple-system, BlinkMacSystemFont, Segoe UI, Helvetica, Arial, sans-serif">{html.escape(lbl)}</text>'
        )

    total_fmt = f"{total_samples:,}".replace(",", ".")
    junit_fmt = f"{junit['executed']:,}".replace(",", ".")
    fuzz_fmt = f"{report['campaign']['total_fuzz_samples']:,}".replace(",", ".")
    prop_fmt = f"{report['campaign']['total_property_ops']:,}".replace(",", ".")

    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" role="img" aria-label="Lock Wallet Automated Verification Curve">
  <defs>
    <linearGradient id="areaGrad" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#ffffff" stop-opacity="0.16"/>
      <stop offset="100%" stop-color="#ffffff" stop-opacity="0.01"/>
    </linearGradient>
  </defs>
  <rect x="0" y="0" width="{w}" height="{h}" rx="12" fill="#0a0a0a" stroke="#262626" stroke-width="1"/>
  <text x="36" y="40" fill="#fafafa" font-size="15" font-weight="700" letter-spacing="1.4" font-family="-apple-system, BlinkMacSystemFont, Segoe UI, Helvetica, Arial, sans-serif">LOCK WALLET — AUTOMATED TEST CAMPAIGN CURVE</text>
  <text x="36" y="61" fill="#8c8c8c" font-size="11.5" font-family="ui-monospace, SFMono-Regular, Menlo, monospace">DETERMINISTIC CI SUITE · COMMIT {html.escape(commit_short)} · {html.escape(date_iso)}</text>
  <rect x="{right - 178}" y="22" width="178" height="40" rx="8" fill="#141414" stroke="#2e2e2e" stroke-width="1"/>
  <text x="{right - 89}" y="38" fill="#8c8c8c" font-size="9.5" letter-spacing="1" text-anchor="middle" font-family="-apple-system, BlinkMacSystemFont, Segoe UI, Helvetica, Arial, sans-serif">SAMPLES EXECUTED</text>
  <text x="{right - 89}" y="55" fill="#ffffff" font-size="14" font-weight="700" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, Menlo, monospace">{total_fmt}</text>
  {"".join(grid_lines)}
  <line x1="{left}" y1="{top}" x2="{left}" y2="{bottom}" stroke="#404040" stroke-width="1.2"/>
  <line x1="{left}" y1="{bottom}" x2="{right}" y2="{bottom}" stroke="#404040" stroke-width="1.2"/>
  <polygon points="{area_pts}" fill="url(#areaGrad)"/>
  <polyline points="{poly_pts}" fill="none" stroke="#f5f5f5" stroke-width="2.4" stroke-linejoin="round" stroke-linecap="round"/>
  {"".join(node_elems)}
  <line x1="36" y1="390" x2="{w - 36}" y2="390" stroke="#1f1f1f" stroke-width="1"/>
  <text x="36" y="416" fill="#a3a3a3" font-size="11" font-family="ui-monospace, SFMono-Regular, Menlo, monospace">JUnit: {junit_fmt} executed ({junit['failed']} failed) · Rust: {rust['passed']} passed · Fuzz: {fuzz_fmt} · Property ops: {prop_fmt}</text>
  <text x="{w - 36}" y="416" fill="#737373" font-size="10.5" text-anchor="end" font-family="-apple-system, BlinkMacSystemFont, Segoe UI, Helvetica, Arial, sans-serif">Simulated CI (JVM/Robolectric/Rust) · No external audit</text>
</svg>
'''
    return svg


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=".", help="Repository root")
    ap.add_argument("--metrics-dir", default="build/verification-metrics")
    ap.add_argument("--rust-log", default="")
    ap.add_argument("--require-full", action="store_true")
    args = ap.parse_args()

    try:
        root = pathlib.Path(args.root).resolve(strict=True)
        metrics_dir = resolve_contained(root, root / args.metrics_dir, must_exist=True)
        rust_log = resolve_contained(root, root / args.rust_log, must_exist=False) if args.rust_log else None

        junit = parse_junit_reports(root)
        rust = parse_rust_tests(rust_log, root)
        domains = load_domain_metrics(metrics_dir, root)
    except (OSError, ValueError, RuntimeError, stdlib_et.ParseError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    if junit["failed"] != 0 or rust["failed"] != 0:
        print(f"ERROR: failing tests detected (junit={junit['failed']}, rust={rust['failed']})", file=sys.stderr)
        return 1

    total_samples = sum(d["samples_verified"] for d in domains)
    total_fuzz = sum(d["fuzz_samples"] for d in domains)
    total_prop = sum(d["property_ops"] for d in domains)
    total_duration_ms = sum(d["duration_ms"] for d in domains)

    if args.require_full:
        if any(not d.get("campaign_full") for d in domains):
            print("ERROR: partial campaign metrics cannot be published as full", file=sys.stderr)
            return 1
        if total_samples < 100_000:
            print("ERROR: total_samples=%d < 100000" % total_samples, file=sys.stderr)
            return 1

    report = {
        "engine": "LOCK WALLET — AUTOMATED TEST VERIFICATION RUNNER",
        "metadata": {
            "commit": git_commit(root),
            "commit_short": git_short(root),
            "executed_at_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "environment": {
                "os": f"{platform.system()} {platform.release()}",
                "arch": platform.machine(),
                "python": platform.python_version(),
                "java_runtime": subprocess.check_output(
                    ["java", "-version"], stderr=subprocess.STDOUT, shell=False, text=True
                ).splitlines()[0],
            },
        },
        "junit": junit,
        "rust": rust,
        "campaign": {
            "full_campaign": all(d.get("campaign_full") for d in domains),
            "total_samples_verified": total_samples,
            "total_fuzz_samples": total_fuzz,
            "total_property_ops": total_prop,
            "campaign_duration_ms": total_duration_ms,
            "seeds": {d["domain"]: d["seed"] for d in domains},
        },
        "domains": domains,
        "limitations": [
            "Automated tests run on JVM, Robolectric, and host Rust — not on a physical Android device with hardware StrongBox/TEE or live BiometricPrompt hardware.",
            "Live Solana Mainnet RPC tests (:data:rpc:mainnetTest) are separated from hermetic offline CI and campaign suites.",
            "Internal automated testing does not constitute an independent external security audit and does not prove the absence of vulnerabilities.",
        ],
    }

    out_dir = resolve_contained(root, root / "docs" / "verification", must_exist=False)
    out_dir.mkdir(parents=True, exist_ok=True)
    for out_name, payload in (
        ("final-report.json", json.dumps(report, indent=2) + "\n"),
        ("verification-curve.svg", render_svg(report)),
    ):
        target = out_dir / out_name
        if target.exists() and target.is_symlink():
            print(f"ERROR: refusing to write through symlink {target}", file=sys.stderr)
            return 1
        target.write_text(payload, encoding="utf-8")

    print(
        f"Generated docs/verification/final-report.json and verification-curve.svg "
        f"({total_samples} samples, {junit['executed']} JUnit tests, {rust['executed']} Rust tests)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
