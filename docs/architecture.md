# Architecture

## Overview

Lock Wallet is a multi-module Kotlin/Android project with a small Rust bridge. Dependencies flow in one direction, and the build fails if the layering is violated.

```mermaid
flowchart LR
  app[":app<br/>Compose UI, session, send policy"] --> custody[":custody:local<br/>vault, PIN, Keystore, journal"]
  app --> rpc[":data:rpc<br/>RPC coordinator"]
  app --> price[":data:price<br/>public SOL quote"]
  app -.-> backup[":data:backup<br/>optional encrypted cloud copy"]
  app --> solana[":core:solana<br/>codec, analyzer, state machine"]
  custody --> crypto[":core:crypto<br/>BIP-39, SLIP-0010, Argon2id, AES-GCM"]
  custody --> solana
  custody --> ring["native/privacy-ring<br/>Rust, JNI"]
  rpc --> solana
```

| Module | Responsibility |
|---|---|
| `:core:crypto` (JVM) | BIP-39 (English wordlist pinned by SHA-256), SLIP-0010, `SecretBytes`, Argon2id, AES-GCM, `.lwrp` backups |
| `:core:solana` (JVM) | Base58, public keys, transaction codec, allowlist analyzer, transaction state machine |
| `:custody:local` (Android) | LWLE envelope, Keystore/StrongBox key, PIN with progressive back-off, biometric view unlock, transaction journal, confidential-balance bridge |
| `:data:rpc` (JVM) | RPC coordinator: genesis-hash check, multiple endpoints, expiry only with dual evidence |
| `:data:price` (JVM) | SOL quote (Coinbase, then Kraken) with fresh / stale / unavailable states |
| `:data:backup` (JVM) | Optional cloud copy of an already-encrypted LWRP v2 package: provider contract, size and shape guards, retry and rate limits. No project dependencies; it never sees custody or crypto ([ADR 0026](adr/0026-backup-em-nuvem-opcional.md)) |
| `native/privacy-ring` (Rust) | Confidential-balance (Default Ring) operations with approval bound to the exact message bytes |
| `:app` | Compose UI, `AppController` (navigation and session), `ChainModel`, send protections (`policy/SendPolicy`) |

`:app` cannot see `:core:crypto`, and `:data:backup` cannot depend on any other module in any configuration; `verifyModuleBoundaries` enforces both.

## Cryptography and custody

- **Vault envelope (LWLE v2).** Argon2id (64 MiB, t=3, p=1) with its parameters authenticated in the header; an HKDF-SHA-256 key per write so each AES-256-GCM key encrypts exactly one message; a reserved `kek_gen` field for future key-encryption-key rotation; a non-exportable Android Keystore key wrapping the result. Upgrades from the previous format are two-phase and reversible. See [ADR 0024](adr/0024-envelope-lwle-v2-e-atualizacao.md).
- **Sealed app data.** Spending protections, contacts and recipient history are stored under a non-exportable Keystore AES-256-GCM key, and reads fail closed. See [ADR 0025](adr/0025-dados-do-app-selados.md).
- **Wallet standards.** BIP-39 phrases and SLIP-0010 Ed25519 derivation (`m/44'/501'/n'/0'`), so funds are never tied to this app. See [ADR 0003](adr/0003-bip39-slip10.md).
- **Signing.** Transactions go through a closed allowlist analyzer; the reviewed hash is the signed hash ([ADR 0006](adr/0006-parser-allowlist.md)).

## Continuous integration guards

`./gradlew ciCheck` runs module-boundary and forbidden-API guards (no logging, no floating-point money, no test-network endpoints, no Android or network code in the core modules), JVM and Robolectric tests, `assembleDebug`, release manifest inspection (aapt2) and release lint. [`ci.yml`](../.github/workflows/ci.yml) also runs the Rust tests. No workflow signs or publishes anything.

## Related documents

- [ADR index](adr/README.md): every significant design decision, with context and consequences.
- [Threat model](threat-model.md): adversaries, defenses, tests and residual risk.
- [Verification methodology](verification/methodology.md): deterministic fuzz and property campaign.
- [Release checklist](RELEASE-CHECKLIST.md): signing and provenance procedure.

---

## Module details

```
:app ──► :custody:local ──► :core:crypto
  │            ├──────────► :core:solana
  │            └──────────► native/privacy-ring (Rust, JNI)
  ├──► :data:rpc ─────────► :core:solana
  ├──► :data:price (JVM, no dependencies; public HTTPS quote, ADR 0016)
  ├──► :data:backup (JVM, no dependencies; encrypted LWRP v2 bytes only, ADR 0026)
  └──► :core:solana
```

`:app` does not see `:core:crypto` directly (`verifyModuleBoundaries` guard).

## App components

- **`policy/SendPolicy.kt`**: pure rules for the send protections (contacts, “Contacts only”, a daily limit over a
  rolling 24 h window, new-address confirmation, 24 h pending changes). `ChainModel` applies the rules during
  preparation, during authorization and before signing, using network time (`NetworkManager.networkTimeMs`).
- **`ui/Protections.kt`**: the Private tab (confidential balance), the send-protections block, the daily limit and contacts.
- **`GifSanitizer.kt`** and **`ui/ProfileImage.kt`**: GIF validation and sanitization, decoding at display size
  (`ImageDecoder`), and animation that pauses when the app is not in the foreground or when “Animations” is turned off.
- **Inactivity lock**: `AppController.checkIdle`, called every 5 s while the app is open and unlocked.
- **Inspection variant**: `BuildConfig.SCREENSHOT_CAPTURE_ALLOWED` is `true` only with
  `-Plockwallet.testBuild=true -Plockwallet.inspectionBuild=true` in a debug build (package `com.lockwallet.app.test`).
  The release build pins it to `false`; `MainActivity.screenCaptureAllowed` requires all three conditions.
- **`Motion`** (`ui/Theme.kt`): every animation goes through a single entry point and becomes an immediate transition when the
  user turns “Animations” off.

## Local persistence

| Data | Where | Protection |
|---|---|---|
| Seed / key | LWLE v2 envelope | Argon2id + HKDF-SHA-256 + AES-GCM + Keystore key |
| Interface preferences | private `SharedPreferences` | app-private storage; Android backup disabled |
| Send protections, contacts and recipient history | private `SharedPreferences` (`lwkv2:` values) | AES-256-GCM with a non-exportable Keystore key (ADR 0025) |
| Profile photo | private `files/` (`<hash>.webp` or `<hash>.gif`) | private storage; removed together with the wallet |
