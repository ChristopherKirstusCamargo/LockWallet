# ADR 0014 — Gate 0 and platform hardening

- **Status:** Accepted
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §2.1 (targetSdk via Gate 0), §4.1, §16; v2.2 §8.3–8.4.

## Decision
minSdk 31; **targetSdk 36 / compileSdk 36** (Play has required API 36 for new apps and updates since 2026-08-31; API 37 already exists but requires AGP 9 and its behavior is still untested). Manifest: `allowBackup=false` **and** `dataExtractionRules` excluding every cloud-backup and device-transfer domain (Android documents that `allowBackup=false` does not stop D2D transfer on some OEMs); `usesCleartextTraffic=false`; NSC with system CAs only (no user CAs, not even in debug); no permissions in Phase A (INTERNET arrives with `:data:rpc`); only the launcher activity is exported (profileinstaller receiver removed); R8 strips `android.util.Log`. applicationId `com.lockwallet.devnet` (mainnet would use a different app id by formal decision).

## Rejected alternatives
Certificate pinning now (conflicts with an editable RPC; re-evaluate in Phase D).

## Consequences
The release APK is inspected automatically (`verifyReleaseApk`).

## Residual risk
Robolectric runs an API 35 sandbox (SDK 36 requires Java 21).

## Evidence
G0-1, G-BKP-1.

## Test
`verifyReleaseApk`, `ManifestAndWindowSecurityTest`, lint (`AllowBackup`, `DataExtractionRules`… as errors).

## Condition for reopening
A new Play requirement or migration to API 37.
