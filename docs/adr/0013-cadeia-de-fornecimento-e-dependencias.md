# ADR 0013 — Supply chain, pinned versions and cryptographic library

- **Status:** Accepted (addition to the spec)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §6.4 and §16: identified implementation, version, hash, license and update policy.

## Decision
- **Crypto:** Bouncy Castle `org.bouncycastle:bcprov-jdk18on:1.87` (released 2026-11-11), *lightweight* API (no JCA provider registration/lookup). JAR SHA-256 `12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa` (= Maven Central), valid PGP signature from key `7B12 1B76 A7ED 6CE6 E60A D517 84E9 13A8 E3A7 48C0` (Legion of the Bouncy Castle, Maven signer). License: Bouncy Castle License (MIT). Uses: SHA-256/512, HMAC, PBKDF2, RFC 8032 Ed25519; Phase B: Argon2 (v0x13) and GCM. The envelope's AES-GCM uses the Android Keystore.
- **Everything pinned** in `gradle/libs.versions.toml`; **Gradle dependency verification** (`gradle/verification-metadata.xml`, sha256 of every artifact) — the build fails if a hash changes. Gradle wrapper 8.14.3 with `distributionSha256Sum` and a verified wrapper JAR (`7d3a4ac4…`). CI actions pinned by commit.
- Toolchain: AGP 8.13.2, Kotlin 2.2.21, Compose BOM 2026.06.00 (the newest whose AARs accept compileSdk 36/AGP 8.13; 2026.08+ requires compileSdk 37 + AGP 9.1), core-ktx 1.18.0, activity-compose 1.13.0.
- Updates: monthly, or immediately for a CVE; regenerate verification-metadata in a separate commit with a reviewed diff.

## Rejected alternatives
TweetNaCl/libsodium via JNI (extra native code); Tink (does not cover SLIP-0010/Argon2id in the required way); the JCA provider "BC" by name (ambiguous on Android).

## Consequences
Updating a dependency requires deliberately updating its hashes.

## Residual risk
A hash pins the artifact; it does not prove the absence of an upstream bug.

## Evidence
G-SUP-1..3 in the verification log.

## Test
`./gradlew ciCheck` with strict verification.

## Condition for reopening
A CVE in BC; migration to AGP 9/compileSdk 37 (the next planned step).
