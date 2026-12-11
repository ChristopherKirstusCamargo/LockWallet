# Security policy and design (detailed)

> Summary and disclosure policy: [`SECURITY.md`](../SECURITY.md). This document keeps the detailed technical write-up of each control.

Lock Wallet is a self-custody Solana wallet for the main network (Mainnet, real funds). Security reviews
combine internal audits (`SECURITY-REPORT.md`, `SECURITY-REVIEW.md`), AI-assisted automated adversarial
analysis and deterministic verification suites in CI. **No independent external audit by a third-party firm has been
performed**, and the automated tests run on the JVM, Robolectric and the Rust host (no physical StrongBox/TEE hardware in CI).
Always start with small amounts.

## How to report
- Report vulnerabilities **privately**, through the **“Report a vulnerability”** feature (*GitHub Private Vulnerability Reporting*, *Security → Advisories* tab) of the repository: `https://github.com/ChristopherKirstusCamargo/LockWallet/security/advisories/new`. Do not open a public issue or discussion with exploitable details.
- Include in the report: version (`versionName` / `versionCode`), APK SHA-256, device model/Android version, network configuration (default or custom RPC) and minimal reproduction steps or a proof of concept (PoC).
- Covered scope: the Android application (`:app`), the `:core:*`, `:custody:*` and `:data:*` modules, the native Rust bridge (`native/privacy-ring`), CI workflows and verification scripts in `tools/`. Out of scope: outages of third-party public RPCs, social engineering outside the app and devices already compromised with active root/Xposed/Frida.
- Honest operational expectations: the project is maintained independently by a single volunteer maintainer, with no 24/7 on-call team, commercial SLA or paid *bug bounty* program. Critical reports of loss or lockup of funds receive top triage priority as soon as they arrive; coordinated public disclosure preferably happens after a signed corrective Release is published.

## Supported versions, signing key and operational continuity
- Only the most recent Release published in this repository (`releases/latest`) is actively supported, verified by the **APK SHA-256** (`LockWallet.apk.sha256`) and by the **fixed SHA-256 digest of the signing certificate**:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- **Persistent offline RSA-4096 PKCS12 key:** the private key stays **strictly offline** in the maintainer's exclusive possession — it never enters the Git repository, CI artifacts or GitHub Actions secrets. Keeping the same offline key enables safe *in-place* updates through `AppUpdater`, which requires a constant-time match against this single certificate (`hasMultipleSigners() == false`) before installing any package.
- **Single-maintainer risk and contingency plan:** because there is no shared custody of the signing key, an irreversible loss of the offline master file would prevent future *in-place* updates (Android and `AppUpdater` would refuse a new key). User funds are **never tied** to the signed APK: every wallet uses open standards (a 12/24-word English BIP-39 phrase with SLIP-0010 `m/44'/501'/n'/0'`, an Ed25519 key or the documented `.lwrp` v1 package). In the event of an emergency key rotation, a signed notice in the repository will instruct users to validate their BIP-39/`.lwrp` backup before uninstalling the old version and installing the new signing line.

## Design guarantees (summary)
- **No backend, no telemetry, no analytics.** The app only talks over HTTPS to Solana Mainnet RPCs (checked by
  *genesis hash*), public SOL quotes (Coinbase/Kraken), official GitHub Releases (in the optional updater) and,
  optionally, a dedicated Helius endpoint configured by the user for the confidential balance.
- **DNS rebinding and SSRF protection for custom RPCs (`R2`):** `HttpsRpcTransport` resolves every A/AAAA record, rejects the endpoint if any resolved IP falls into private, loopback, link-local, CGNAT, ULA, multicast, documentation, IPv4-mapped or NAT64 ranges, and opens the HTTP/1.1 + TLS connection directly through `PinnedIpSslSocketFactory` over the ordered list of approved public IPs (with *failover* and no implicit new DNS resolution), requiring `HTTPS` endpoint identification, `SNIHostName` and a `HostnameVerifier` in every `SSLSocketFactory` overload. Critical balance and account reads are cross-checked between two independent RPCs (`balanceVerified` / `accountVerified`).
- **No blind signing (`R4`).** Regular sends, Quick Send and staking go through the closed-allowlist analyzer with explicit boolean classification (`Finding.blocking`); programs outside it are refused. In every flow, the reviewed SHA-256 hash is exactly the hash signed in the custody layer, and a prior simulation is mandatory.
- **Journal resistant to a hostile validity window (`V-06` LVBI, red team 5.6.0):** the window reported by
  `getLatestBlockhash` is bounded to the real block height + 500 blocks at preparation time (regular send and confidential
  V1 operation), preventing a hostile or faulty endpoint from minting an immortal journal record; legacy records
  with an implausible window are governed by their own blockhash — they rebroadcast the same signed bytes while the
  primary accepts it and only retire as `EXPIRED` when **two independent endpoints** with a verified genesis
  declare it dead, with a history lookup showing no inclusion on both (dual evidence E-41; `blockhashInvalidEverywhere`).
- **Lock that cannot be switched off (`V-05` EXTU and `V-14` ARPS, red team 5.6.0):** no system-screen flow
  (document picker, permission dialog, OS installer) can disable the wallet lock: the
  `externalPicker` flag is always cleared in `onResume`, and the inactivity lock stops honoring it after a few
  continuous minutes in the foreground; an orphaned biometric prompt (callback never delivered because of a ROM bug) locks the vault
  after 60 s off screen, and a late biometric success does not restore the session.
- **Contact book as a send protection (`V-02` CTSW, red team 5.6.0):** creating, renaming or deleting contacts
  requires the PIN (a biometric view session never authorizes it); a contact created or renamed within the last 24 h
  of the dual network clock is treated as a new destination (acknowledgment + the 4-character tail in the review, failing
  closed when there is no verified time); contact chips always show name + abbreviated address.
- **Confidential withdrawal with the same destination defenses (`V-17` WDLQ, red team 5.6.0):** the Default Ring
  `withdraw_sol` applies the look-alike address warning, new-destination acknowledgment and typed tail exactly like a
  normal send, and the authorization button is only enabled after the check.
- **Stake resistant to on-curve seeds (`V-07` STKC, red team 5.6.0):** `nextStakeSeed` filters candidates by
  `Ed25519Curve.isOnCurve` (the same decompression test the Solana runtime applies), guaranteeing that stake account creation
  and the split destination always land on a derivable index; account discovery still scans the
  16 seeds and the withdrawer scan, so existing accounts are never hidden.
- **In-app updater without TOFU (`AppUpdater` + `UpdateStatusReceiver`, `R1`/`R7`/`UPD-SIG`):** in addition to a constant-time comparison with the certificate of the current installation, `verifyDownloadedApk` requires the compiled official digest `OFFICIAL_SIGNING_CERT_SHA256` (`1705dd89...`), uses `USER_ACTION_NOT_REQUIRED` with direct *streaming* into `PackageInstaller.Session`, and routes callbacks only to the non-exported `UpdateStatusReceiver`.
- **Journal and parser resistant to rollback and *slow-drip* (`RT-N02..N08`, red team 5.8.0):** `TxJournal` writes the `LWTXJ2` format with an HMAC-authenticated monotonic epoch and an anti-rollback `.epoch` watermark; `TxCoordinator` caps rebroadcasts at `MAX_REBROADCASTS = 45`; `HttpsRpcTransport` enforces a total deadline per call and incremental allocation in `readFixedBody`.
- **Session, custody and Bidi hygiene (`PHRS-IDLE`, `IDLE-SYN`, `CLPR`, `CLIP-BIDI`, `RAC-SEAL`, `LKA-01`):** phrase screens have a 10-minute foreground ceiling; only physical (`deviceId > 0`), unobscured touches renew the inactivity timer; contact names/addresses strip Bidi controls (`Cf`); and `LocalSecureProvider` serializes vault operations under `vaultLock`.
- **Secrets never leave the device** and never appear in logs or persisted UI state. No `Log`, `println` or
  `printStackTrace` in production code (`verifyForbiddenApis`; R8 strips `android.util.Log` from dependencies in release).
- **Protected window:** `FLAG_SECURE`, `filterTouchesWhenObscured`, `HIDE_OVERLAY_WINDOWS`; touches under a partial overlay
  discarded on sensitive screens; window marked as sensitive data for accessibility (Android 14+); `allowBackup=false`,
  empty extraction rules and zero cleartext traffic.
- **Local custody:** encrypted seed (`Argon2id` 64 MiB + `AES-256-GCM`) wrapped by a non-exportable Android
  Keystore KEK (TEE / StrongBox); the envelope is LWLE v2, with an authenticated KDF cost
  and a per-file PIN key via HKDF (ADR 0024), and the send protections are sealed under a Keystore key (ADR 0025); the PIN has an HMAC-authenticated progressive delay that **never wipes** the wallet; the Keystore alias
  is never silently recreated.
- **Strict biometric roles (`BIOMETRIC_STRONG` + `CryptoObject`):**
  1. **View unlock (`BioVault`, optional):** grants read-only access for `1/4/24/72 h` (default `24 h`); requires the PIN
     after a reboot, a failure or “Lock now” (which immediately disables biometric unlock in *fail-closed* mode). It never
     authorizes a regular send, staking, the confidential balance or exports.
  2. **Administrative 2FA for Quick Send:** opening `Settings → Quick Send` or registering trusted addresses requires
     **PIN + strong biometrics**.
  3. **Per-transfer contextual confirmation in Quick Send:** authorizes fast sends **exclusively** to addresses
     already approved in `lightning-policy.json` (protected by an `LWLP1` HMAC in the Keystore and a minimum 1 h interval on the dual
     clock), showing the exact amount, nickname and full 44-character address in the `BiometricPrompt` and re-validating the destination in
     the custody layer (`signLightningApproved`). Without usable biometrics, Quick Send requires the PIN for every send and enforces
     a hard ceiling of `0.5 SOL`.
  4. **Every other signature is PIN-only:** regular sends, SPL/Token-2022 tokens, native staking, Confidential Balance
     operations, loosening policies and exporting the phrase/backup always require the vault PIN.
- **Separate policy domains and an anti-coercion dual clock:**
  - The `Contacts` list (`SendPolicy`, 24 h wait in “Contacts only” mode) and the `Quick Send` trusted list
    (`LightningPolicy`, 1 h wait with PIN + biometrics) are independent domains; however, the **rolling 24 h daily limit
    (`dailyLimitLamports`)** is shared by every outgoing flow and re-validated immediately before signing under
    mutual exclusion (`spendMutex`).
  - Network time (`networkTimeMs`) requires an agreeing response (maximum divergence of `600 s`) from **two RPC endpoints on
    independent domains**, returning `min(primary, secondary)` and failing closed if either one fails. No policy path
    reads `System.currentTimeMillis()` (`R5`): spends confirmed without an available network clock are recorded in
    `sp.unanchored` and anchored on the first `settle` with a validated time.
- **Confidential balance (Default Ring — V1, `R3`):**
  - Confidential identities (`ShieldedAddress`) are validated and pinned by their **complete 97 canonical bytes** in Base58
    (`curve_tag || signing_pk || nullifier_pk || viewing_pk`), preventing forgery through an embedded 32-byte Solana public
    key (`SendPolicy.checkShielded`).
  - `TxCoordinator.preparePrivacyV1` requires simulation and a check of the maximum public balance change on **two independent
    RPCs**; the native Rust bridge locally validates the Groth16 proof, canonically decodes the V1 instruction with the SDK's official
    deserializers (`DepositIxData::deserialize` / `TransactIxData::deserialize`), checks the pre-proof cryptographic
    witness (`SppProofInputs`: `private_tx_hash`, `tx_viewing_pk`, `salt`, `nullifiers`, `outputs`, `owner_tag`) and
    validates exact account positions and `settlement_accounts` before the single-use consumption in `verify_and_consume`.
  - Public withdrawals to third-party addresses show an explicit warning about on-chain amount and timing correlation.
- **In-app updater (`AppUpdater` + `UpdateStatusReceiver`, `R1`/`R7`):** queries only pinned GitHub HTTPS hosts,
  rejects APKs with multiple signers, validates the SHA-256 while *streaming* directly into the `PackageInstaller.Session` write
  (`USER_ACTION_NOT_REQUIRED`, zero on-disk TOCTOU window), pins the official certificate in constant time and delivers callbacks
  exclusively to the private `UpdateStatusReceiver` (`android:exported="false"`, built with `applicationContext`), requiring
  a random 128-bit token from the active session and `MATCH_SYSTEM_ONLY` sanitization of any confirmation `EXTRA_INTENT`.
- **Safe internationalization:** 10 languages (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`)
  with automatic detection via Android's `LocaleList` (no GPS, IP or carrier), full RTL support with LTR isolation for
  addresses/hashes/PIN/phrase, and the BIP-39 phrase always kept in the canonical 2,048-word English wordlist.

## Supply chain and release
- Exact versions in `gradle/libs.versions.toml`; SHA-256 hashes verified (`gradle/verification-metadata.xml`).
- The `.github/workflows/ci.yml` and `.github/workflows/verification-campaign.yml` workflows build, test and inspect the
  *unsigned* APK without storing private keys or Secrets. The final signature is applied offline by the maintainer.

## Known limits
- Rolling back local files by someone with root who restores a full snapshot of the app's storage remains possible
  without a hardware monotonic counter; the Argon2id memory inside the cryptographic library cannot be zeroed by the application.
- No commissioned external audit and no automated execution on physical StrongBox hardware in CI.
- A rooted device or compromised operating system can observe the screen or interact with the UI; Security Center
  signals are heuristic and informational.
- Colluding RPC servers can omit transactions or simulate incorrect states, although they can never sign messages; for the
  Confidential Balance, the Helius provider sees network metadata (IP address, timing and public input/output accounts).

## Release verification
- Always check the **APK SHA-256** (`LockWallet.apk.sha256`) and the **certificate SHA-256**
  (`1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`) published in the official Release and in [`README.md`](../README.md).
