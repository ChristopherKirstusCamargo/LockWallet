#!/usr/bin/env python3
"""Inspect the compiled AndroidManifest of a built APK (spec §16, test #15; v2.2 SEC-08/SEC-09; R1/R7; §3.5).
Fails (exit 1) unless: allowBackup=false, dataExtractionRules set, usesCleartextTraffic=false,
networkSecurityConfig set, not debuggable (release), only allowlisted permissions, the launcher
activity is the only exported component, and UpdateStatusReceiver is present with exported=false."""
import argparse
import os
import pathlib
import re
import subprocess
import sys

MAX_APK_BYTES = 256 * 1024 * 1024
ALLOWED_AAPT2_NAMES = {"aapt2", "aapt2.exe"}
ALLOWED_PERMISSION_SUFFIXES = (
    ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",  # androidx.core signature perm
    "android.permission.USE_BIOMETRIC",
    "android.permission.HIDE_OVERLAY_WINDOWS",
    "android.permission.REQUEST_INSTALL_PACKAGES",  # verified self-update via PackageInstaller
    "android.permission.INTERNET",  # HTTPS only (NSC: cleartext off)
    "android.permission.CAMERA",  # QR scanning, runtime-requested at use
)
EXPECTED_EXPORTED = {"com.lockwallet.app.MainActivity"}
EXPECTED_PRIVATE_RECEIVER = "com.lockwallet.app.update.UpdateStatusReceiver"


def resolve_executable(raw: str) -> pathlib.Path:
    p = pathlib.Path(raw).expanduser().resolve(strict=True)
    if not p.is_file() or p.name not in ALLOWED_AAPT2_NAMES or not os.access(p, os.X_OK):
        raise ValueError(f"Invalid or non-executable aapt2 binary: {raw}")
    return p


def resolve_apk(raw: str) -> pathlib.Path:
    p = pathlib.Path(raw).expanduser().resolve(strict=True)
    if not p.is_file() or p.suffix.lower() != ".apk":
        raise ValueError(f"APK path must be an existing .apk file: {raw}")
    size = p.stat().st_size
    if size <= 0 or size > MAX_APK_BYTES:
        raise ValueError(f"APK size out of bounds ({size} bytes): {raw}")
    return p


def attr(block: str, name: str):
    m = re.search(r"A: http://schemas\.android\.com/apk/res/android:%s\(0x[0-9a-f]+\)=([^\s]+)" % re.escape(name), block)
    return m.group(1) if m else None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--aapt2", required=True)
    ap.add_argument("--apk", required=True)
    ap.add_argument("--release", action="store_true")
    a = ap.parse_args()

    try:
        aapt2_bin = resolve_executable(a.aapt2)
        apk_file = resolve_apk(a.apk)
    except (OSError, ValueError) as exc:
        print(f"APK manifest verification input error: {exc}", file=sys.stderr)
        return 1

    try:
        proc = subprocess.run(
            [str(aapt2_bin), "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk_file)],
            check=False,
             shell=False,
            capture_output=True,
            text=True,
            timeout=30,
        )
    except subprocess.TimeoutExpired:
        print("APK manifest verification timed out running aapt2", file=sys.stderr)
        return 1

    if proc.returncode != 0:
        err = (proc.stderr or "").strip()[:400]
        print(f"aapt2 failed with exit code {proc.returncode}: {err}", file=sys.stderr)
        return 1

    tree = proc.stdout
    if "E: application" not in tree:
        print("APK manifest verification FAILED: missing <application> element", file=sys.stderr)
        return 1

    problems = []
    app = tree.split("E: application", 1)[1]
    app_attrs = app.split("E: ", 1)[0]
    if attr(app_attrs, "allowBackup") not in ("false", "(type 0x12)0x0"):
        problems.append("allowBackup is not false")
    if not attr(app_attrs, "dataExtractionRules"):
        problems.append("dataExtractionRules missing")
    if attr(app_attrs, "usesCleartextTraffic") not in ("false", "(type 0x12)0x0"):
        problems.append("usesCleartextTraffic is not false")
    if not attr(app_attrs, "networkSecurityConfig"):
        problems.append("networkSecurityConfig missing")
    if a.release and attr(app_attrs, "debuggable") not in (None, "false", "(type 0x12)0x0"):
        problems.append("release is debuggable")

    perms = re.findall(
        r'E: uses-permission.*?\n\s+A: http://schemas\.android\.com/apk/res/android:name\(0x[0-9a-f]+\)="([^"]+)"',
        tree,
    )
    for p in perms:
        if not p.endswith(ALLOWED_PERMISSION_SUFFIXES):
            problems.append("unexpected permission " + p)

    exported = set()
    private_receivers = set()
    for kind in ("activity", "activity-alias", "service", "receiver", "provider"):
        for blk in re.split(r"\n\s+E: ", tree):
            if not blk.startswith(kind + " "):
                continue
            head = blk.split("\n      E:")[0]
            name = re.search(r'android:name\(0x[0-9a-f]+\)="([^"]+)"', head)
            comp_name = name.group(1) if name else "?"
            exp = attr(head, "exported")
            if exp in ("true", "(type 0x12)0xffffffff"):
                exported.add(comp_name)
            elif kind == "receiver" and exp in ("false", "(type 0x12)0x0"):
                private_receivers.add(comp_name)

    if exported != EXPECTED_EXPORTED:
        problems.append("exported components %s != %s" % (sorted(exported), sorted(EXPECTED_EXPORTED)))
    if EXPECTED_PRIVATE_RECEIVER not in private_receivers:
        problems.append(f"private receiver {EXPECTED_PRIVATE_RECEIVER} missing or not exported=false")

    if problems:
        print("APK manifest verification FAILED:\n  " + "\n  ".join(problems))
        return 1
    print(
        "APK manifest OK: backup off, extraction rules, cleartext off, NSC, permissions=%s, exported=%s, private_receivers=%s"
        % (perms, sorted(exported), sorted(private_receivers))
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
