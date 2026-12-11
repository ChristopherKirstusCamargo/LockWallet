# ADR 0007 — No telemetry, backend or updater; distribution, signing and license

- **Status:** Accepted; license decided: Apache-2.0 (owner, 2026-11-19)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §16; v2.1 §9 (compare MIT × Apache-2.0, do not publish without approval).

## Decision
No Firebase/analytics/crash reporting/backend/updater. `dependenciesInfo` is disabled in the APK. Releases are signed by the project, with the APK SHA-256, certificate, SBOM and changelog published. **License: Apache-2.0 (decided by the owner on 2026-11-19)** (explicit patent grant, NOTICE; compatible with Bouncy Castle (MIT-like), AndroidX (Apache-2.0), Kotlin (Apache-2.0)). `LICENSE` (full text) and `NOTICE` live at the repository root.

## Rejected alternatives
MIT (no patent clause); GPL (friction with app-store distribution).

## Consequences
No usage data; diagnostics depend on voluntary reports.

## Residual risk
The Play Store may re-sign the app; a first-party distribution channel is mandatory.

## Evidence
Spec §16.

## Test
`verifyReleaseApk`; absence of telemetry SDKs in the dependency graph (verification-metadata).

## Condition for reopening
A change in the distribution model.
