<p align="center">
  <img src="docs/assets/banner.svg" alt="Lock Wallet — self-custody Solana wallet for Android" width="100%">
</p>

<p align="center">
  <a href="https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/ChristopherKirstusCamargo/LockWallet?style=flat-square&labelColor=000000&color=ffffff"></a>
  <a href="https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml"><img alt="CI" src="https://img.shields.io/github/actions/workflow/status/ChristopherKirstusCamargo/LockWallet/ci.yml?branch=main&style=flat-square&label=CI&labelColor=000000&color=ffffff"></a>
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/license-Apache--2.0-ffffff?style=flat-square&labelColor=000000"></a>
  <img alt="Android 12+ (API 31+)" src="https://img.shields.io/badge/Android-12%2B%20(API%2031%2B)-ffffff?style=flat-square&labelColor=000000">
  <img alt="Kotlin 2.2" src="https://img.shields.io/badge/Kotlin-2.2-ffffff?style=flat-square&labelColor=000000">
  <img alt="Solana mainnet" src="https://img.shields.io/badge/Solana-mainnet-ffffff?style=flat-square&labelColor=000000">
</p>

<p align="center">
  <a href="https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest"><strong>Download</strong></a> ·
  <a href="#built-with-ai-yes-we-know-how-that-sounds">Built with AI</a> ·
  <a href="#features">Features</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#security-model">Security</a> ·
  <a href="#verify-a-release">Verify</a> ·
  <a href="#build-from-source">Build</a>
</p>

Lock Wallet is a minimalist, local-first Solana vault wallet for Android, built to eliminate blind signing. It is deliberately **not** a general-purpose DeFi wallet: there is no embedded dApp browser, no swaps or bridges, and a strict program-and-instruction allowlist decides what can be signed. Every transaction is decoded and simulated locally before it can be signed.

Custody is local-first: seeds and private keys are generated, stored and used on the device and never leave it in plaintext. There is no backend, account, analytics or advertising. Client-side encrypted cloud backup (Google Drive or GitHub) is strictly opt-in and stays off until you connect a provider yourself.

## Built with AI. Yes, we know how that sounds.

Lock Wallet was designed, written and adversarially reviewed with AI assistance, steered by a human maintainer. "An AI-built crypto wallet" is exactly the sentence that should make you suspicious, so do not take our word for it. **Give it a chance and read the code.** We made that as cheap as we could:

| Skeptic's question | What you can check |
|---|---|
| Is there a real test suite? | **6,000+ automated test cases** (JVM and Robolectric) across `:core:crypto`, `:core:solana`, `:custody:local`, `:data:rpc`, `:data:price` and `:app`, plus Rust unit tests for the confidential-balance bridge. Run by [`ci.yml`](.github/workflows/ci.yml) on every push to `main` and every pull request. |
| Is it more than unit tests? | A deterministic campaign of **100,000 fuzz and property samples** across 6 domains, with fixed seeds and a published [report](docs/verification/final-report.json) and [methodology](docs/verification/methodology.md), plus **159,808 deterministic samples** dedicated to the optional cloud backup (password policy, package gates, hostile provider responses, OAuth return parsing). |
| How is the key material protected? | **LWLE v2**, the local vault envelope: Argon2id (64 MiB, t=3) with its cost authenticated in the header, an HKDF-SHA-256 key per write, AES-256-GCM, and a non-exportable Android Keystore key. See [ADR 0024](docs/adr/0024-envelope-lwle-v2-e-atualizacao.md) and [ADR 0025](docs/adr/0025-dados-do-app-selados.md). |
| Why were things built this way? | **26 Architecture Decision Records** in [`docs/adr/`](docs/adr/README.md), plus a living [threat model](docs/threat-model.md). |
| Can I trust the APK? | Every release publishes the APK SHA-256, a pinned signing-certificate SHA-256 and a CycloneDX SBOM. The signed APK's contents can be compared against the unsigned APK built by public CI ([how](docs/RELEASE-CHECKLIST.md)). |
| Does CI enforce the architecture? | Yes. `verifyModuleBoundaries` and `verifyForbiddenApis` fail the build on layering violations, logging, floating-point money and test-network endpoints. |

What we do **not** claim: there has been **no independent third-party security audit**. AI-assisted review and automated suites raise the bar; they do not replace a human audit or testing on physical StrongBox/TEE hardware. Start with small amounts, and read [`SECURITY.md`](SECURITY.md).

## Screens

<p align="center">
  <img src="docs/assets/screens.png" alt="Lock Wallet screens: welcome, home, stake, send, transaction review, Lightning Send, Lightning Send settings and lock screen" width="100%">
</p>

<sub>UI renders from the project's Robolectric suite with placeholder data, so glass blur is not shown. The interface language follows the device locale (these captures use en-US).</sub>

## Features

- **Self-custody.** BIP-39 recovery phrase (12 or 24 words) and SLIP-0010 Ed25519 derivation (`m/44'/501'/n'/0'`). Seeds and keys stay on the device. Restore and export through standard formats, plus an encrypted `.lwrp` backup ([ADR 0004](docs/adr/0004-lwrp-v1.md)).
- **Opt-in encrypted cloud backup.** Nothing is synced, uploaded or scheduled unless you connect a provider yourself. For people who would rather not depend on a single sheet of paper, the wallet can keep a client-side encrypted copy in the user's own Google Drive hidden app folder (native Android sign-in) or a secret GitHub Gist. The first screen can also continue straight from a Google or GitHub account: an existing backup there is restored, otherwise a new wallet is created on the device and its encrypted copy is uploaded once the wallet is sealed locally. Only a client-side encrypted LWRP v2 package (Argon2id 64 MiB + AES-256-GCM) leaves the device; plaintext seeds and private keys never do, and the vault file (LWLE v2) is never uploaded. No servers of our own, no `client_secret` in the APK, access tokens held in memory only ([ADR 0026](docs/adr/0026-backup-em-nuvem-opcional.md), [setup](docs/cloud-backup-setup.md)).
- **Solana mainnet only.** SOL, SPL Token and Token-2022 (allowlisted), native staking with a curated validator list, and a transaction history journal. No embedded dApp browser, no Mobile Wallet Adapter, no swaps or bridges.
- **No blind signing.** A closed program-and-instruction allowlist decides what can be signed. The hash reviewed on screen is the hash that gets signed, and a prior simulation is mandatory ([ADR 0006](docs/adr/0006-parser-allowlist.md), [ADR 0018](docs/adr/0018-analisador-allowlist-def.md)).
- **Hostile-network aware.** RPC endpoints are checked against the Solana mainnet genesis hash, critical reads cross two independent endpoints, and custom RPC hosts are resolved and pinned to public IPs to resist DNS rebinding ([ADR 0019](docs/adr/0019-rede-rpc-coordenador.md)).
- **Spending protections.** Contacts-only mode, a rolling 24-hour daily limit, new-address confirmation with typed address tail, and delayed loosening of policies, all driven by network time rather than the device clock.
- **Network fees under your control.** Minimum, Standard and Fast tiers plus an optional fee limit in lamports. Minimum pays only Solana's protocol base fee (5,000 lamports per signature); compute-unit limits are sized to the measured cost of each transaction, and any transaction whose bytes would cost more than the limit is refused before signing ([details](#network-fees)).
- **Lightning Send.** Fast transfers limited to pre-approved addresses, gated by PIN plus strong biometrics for setup and per-transfer confirmation.
- **Confidential balance (Default Ring).** Optional shielded balance through a Rust/JNI bridge that verifies proofs locally before signing ([ADR 0023](docs/adr/0023-privacy-rings-integracao.md)).
- **Device security.** PIN with authenticated progressive back-off that never wipes the wallet, optional view-only biometric unlock ([ADR 0021](docs/adr/0021-desbloqueio-biometrico.md)), `FLAG_SECURE`, tapjacking protection, backups disabled.
- **Private by construction.** No backend, no telemetry, no analytics, no automatic sync, no logging in production code.
- **Signed in-app updates.** Updates are accepted only if the APK hash and the pinned signing certificate match.
- **Design.** Monochrome, dark-first interface with fluid motion, 10 languages and native RTL layout.

## Network fees

A Solana transaction pays a protocol base fee of **5,000 lamports per signature** plus an optional priority fee of `ceil(compute-unit limit × micro-lamports per CU / 1,000,000)`. Lock Wallet keeps both visible and under the user's control in the Send screen:

| Tier | Unit price | SOL transfer total |
|---|---|---|
| Minimum | 0 micro-lamports/CU | **5,000 lamports** (0.000005 SOL), base fee only |
| Standard | median of recent non-zero prioritization fees for the accounts involved | base fee + `600 CU × price` |
| Fast | 75th percentile of the same samples (floor 20,000 micro-lamports/CU) | base fee + `600 CU × price` |

- **Tight compute budgets.** A SOL transfer measures 450 CU on Mainnet (system transfer and the two Compute Budget instructions, 150 CU each); the wallet requests 600 CU instead of the previous 1,500. Other transactions are probe-simulated and sized at the measured consumption plus 10 % and 300 CU, instead of the previous 20 % and 1,000 CU.
- **Fee limit.** An optional ceiling between 5,000 and 1,005,000 lamports clamps the unit price so the total never exceeds it. The ceiling is enforced again from the exact message bytes right before authorization, so prioritization quotes or fee answers from an RPC cannot raise the real cost past it.
- **Hard limits.** Priority fees on traditional transactions never exceed 0.001 SOL; Lightning Send keeps its own 2x–5x multiplier and is bound to the exact fee shown before signing. The analyzer refuses any message whose priority fee exceeds 0.005 SOL.
- Priority fees improve scheduling under congestion; they do not guarantee inclusion. The Minimum tier usually lands when the network is not congested.

## Architecture

```mermaid
flowchart LR
  app[":app<br/>Compose UI, session, send policy"] --> custody[":custody:local<br/>vault, PIN, Keystore, journal"]
  app --> rpc[":data:rpc<br/>RPC coordinator"]
  app --> price[":data:price<br/>public SOL quote"]
  app --> backup[":data:backup<br/>optional encrypted cloud transport"]
  app --> solana[":core:solana<br/>codec, analyzer, state machine"]
  custody --> crypto[":core:crypto<br/>BIP-39, SLIP-0010, Argon2id, AES-GCM"]
  custody --> solana
  custody --> ring["native/privacy-ring<br/>Rust, JNI"]
  rpc --> solana
```

`:app` never depends on `:core:crypto` directly; the build enforces it. Module responsibilities, local persistence and CI guards are described in [`docs/architecture.md`](docs/architecture.md). Design decisions live in the [ADR index](docs/adr/README.md).

## Security model

- Keys are protected by the PIN-derived layer (Argon2id) and a non-exportable Android Keystore key; biometrics only unlock read access and never authorize spending without the PIN, except for the pre-approved Lightning Send path.
- The app talks only to Solana RPC endpoints, public SOL quote sources, GitHub Releases (optional updater) and, optionally, a user-configured Helius endpoint for the confidential balance. If the user opts into cloud backup, it also talks to the chosen provider (Microsoft Graph or the GitHub API) and that provider's sign-in page in the external browser.
- **LockWallet 5.XIV hardening** (from an internal, read-only review; there has been no external audit): custody enforces a 10 SOL ceiling on every Lightning Send transfer, new vault and biometric keys must be hardware-backed, sessions left behind a file picker or the system installer lock after 2 minutes in the background, phrase and secret screens are hidden from accessibility services outside the system image on every Android version, touches through overlays are refused on every screen that shows or types a secret, signing is refused while Frida or Xposed/LSPosed is loaded into the app or a debugger is attached to the release build (no data is ever deleted), the fee screen says when the live fee quote is unavailable, damaged fee settings fail safe, and the updater accepts only canonical tags and this repository's own download path.
- Known limits are stated openly in [`SECURITY.md`](SECURITY.md) and the [threat model](docs/threat-model.md).

Report vulnerabilities privately as described in [`SECURITY.md`](SECURITY.md).

## Verify a release

Every release is published at [Releases](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) with `LockWallet.apk`, `LockWallet.apk.sha256` and a CycloneDX SBOM.

```bash
sha256sum -c LockWallet.apk.sha256
apksigner verify --verbose --print-certs LockWallet.apk
```

The signing certificate SHA-256 must be exactly:

```text
1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a
```

The app pins the same value. [**LockWallet 5.XXI**](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/tag/v5.XXI) (`v5.XXI`, `versionCode` 42) fixes Helius private balance synchronization and checks private-service access before saving an endpoint. Download the signed APK and its [`LockWallet.apk.sha256`](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download/v5.XXI/LockWallet.apk.sha256) from that release and verify them with the commands above.

The signing key is kept offline and is never part of the repository, CI or GitHub secrets. To compare a signed APK with the unsigned artifact produced by public CI, follow section 3 of [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md).

## Build from source

Pinned requirements: JDK 21, Gradle 8.14.3 (wrapper), Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust `1.98.1` ([`rust-toolchain.toml`](rust-toolchain.toml)) with `cargo-ndk`, and Python 3 with [`tools/requirements-security.txt`](tools/requirements-security.txt).

```bash
git clone https://github.com/ChristopherKirstusCamargo/LockWallet.git
cd LockWallet
python3 -m pip install --user -r tools/requirements-security.txt
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib
./gradlew ciCheck
```

`ciCheck` runs the architecture guards, the JVM and Robolectric tests, `assembleDebug`, the release manifest inspection and release lint. Without signing properties, `:app:assembleRelease` produces an unsigned APK. In CI, that APK and its SBOM are built in a separate job on a clean runner with no unit tests and no restored Gradle cache, and their SHA-256 values are written to the run summary. Gitleaks scans the full Git history on every push to `main`, and `cargo audit` checks the Rust crates.

## Documentation

| | |
|---|---|
| [`docs/architecture.md`](docs/architecture.md) | Modules, persistence, CI guards |
| [`docs/adr/`](docs/adr/README.md) | Architecture Decision Records |
| [`docs/threat-model.md`](docs/threat-model.md) | Living threat model |
| [`docs/verification/`](docs/verification/methodology.md) | Verification campaign methodology and report |
| [`docs/cloud-backup-setup.md`](docs/cloud-backup-setup.md) | Free OAuth registrations for the optional cloud backup |
| [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md) | Release, signing and provenance procedure |
| [`CHANGELOG.md`](CHANGELOG.md) | Release history |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | How to contribute |
| [`SECURITY.md`](SECURITY.md) | Disclosure policy, supported versions, known limits |

All project documentation, including the ADRs, the threat model, the changelog and the release notes, is written in English. The app itself is localized into 10 languages.

## License

Apache-2.0. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). The software is provided "as is", without warranty.
