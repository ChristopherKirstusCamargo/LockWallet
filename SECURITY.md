# Security Policy

Lock Wallet is a self-custody Solana wallet for **mainnet, real funds**. Security reports are welcome and taken seriously.

> **Audit status.** The project has been reviewed internally ([`docs/RELATORIO-SEGURANCA.md`](docs/RELATORIO-SEGURANCA.md), [`docs/REVISAO-SEGURANCA.md`](docs/REVISAO-SEGURANCA.md)), with AI-assisted adversarial review and deterministic verification suites in CI. **No independent third-party security audit has been performed**, and automated tests run on the JVM, Robolectric and Rust host rather than on physical StrongBox/TEE hardware. Start with small amounts.

## Reporting a vulnerability

Report privately through GitHub's **Report a vulnerability** form:
<https://github.com/ChristopherKirstusCamargo/LockWallet/security/advisories/new>

Do **not** open a public issue, discussion or pull request containing exploitable details.

Please include:

- App version (`versionName` / `versionCode`) and the APK SHA-256.
- Device model and Android version.
- Network configuration (default RPC or custom endpoint).
- Minimal reproduction steps or a proof of concept, and the impact you expect.

**In scope:** the Android app (`:app`), `:core:*`, `:custody:*`, `:data:*`, the Rust bridge in `native/privacy-ring`, CI workflows and the scripts in `tools/`.

**Out of scope:** availability of third-party public RPC endpoints, social engineering outside the app, and devices already compromised (for example active root, Xposed or Frida).

**What to expect.** The project is maintained independently by volunteers: there is no 24/7 on-call, commercial SLA or paid bug bounty. Reports about loss or lock-up of funds are triaged first. Coordinated disclosure normally happens after a signed fix release is published.

## Supported versions

Only the latest published release ([`releases/latest`](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest)) receives security fixes. Releases are identified by the APK SHA-256 (`LockWallet.apk.sha256`) and by the pinned signing-certificate SHA-256.

## Verify what you install

```bash
sha256sum -c LockWallet.apk.sha256
apksigner verify --verbose --print-certs LockWallet.apk
```

The certificate SHA-256 must be exactly:

```text
1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a
```

Releases are signed offline with an RSA-4096 key (APK Signature Scheme v3). The private key is never stored in the repository, in CI artifacts or in GitHub secrets. The app's updater refuses any package whose signer does not match the pinned certificate. The provenance procedure, which compares the signed APK with the unsigned artifact built by public CI, is in [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md).

**Key continuity.** Updates in place depend on that single signing key. If it were lost, users would need to restore their wallet from the BIP-39 recovery phrase (or an encrypted `.lwrp` backup) in a fresh install. Funds are never bound to the APK: wallets use open standards (BIP-39, SLIP-0010 `m/44'/501'/n'/0'`, Ed25519).

## Threat model summary

| Area | Design |
|---|---|
| Keys at rest | LWLE v2 envelope: Argon2id (64 MiB, t=3, p=1) authenticated in the header, per-write HKDF-SHA-256 key, AES-256-GCM, and a non-exportable Android Keystore key ([ADR 0024](docs/adr/0024-envelope-lwle-v2-e-atualizacao.md)). App data such as spending protections is sealed with Keystore AES-256-GCM ([ADR 0025](docs/adr/0025-dados-do-app-selados.md)). |
| Authentication | PIN with authenticated progressive back-off that never erases the wallet. Biometrics unlock read-only access; spending requires the PIN, except the pre-approved Lightning Send path. |
| Signing | Closed program and instruction allowlist; reviewed hash equals signed hash; mandatory simulation; no unknown-program signing. |
| Network | HTTPS only; genesis-hash check; two independent RPC endpoints for critical reads and for network time; DNS-rebinding and private-range protection for custom RPC hosts. |
| Local device | `FLAG_SECURE`, touch filtering under overlays, backups disabled, no logging, no telemetry. |
| Updates | Hash verified while streaming into the installer session, pinned certificate, anti-downgrade, single-signer requirement. |
| Supply chain | Pinned dependency versions with SHA-256 verification metadata, pinned GitHub Actions, Gitleaks scan in CI, CycloneDX SBOM including Rust crates. |

The full table is in the [threat model](docs/threat-model.md). A detailed Portuguese write-up of each control is in [`docs/security-design.pt-BR.md`](docs/security-design.pt-BR.md).

## Known limits

- A user with root access who restores a full snapshot of the app's storage can roll back local files; there is no hardware-backed monotonic counter.
- The Argon2id working memory of the cryptographic library cannot be zeroed by the app.
- A rooted or otherwise compromised OS can observe the screen or drive the UI. Security Center signals are heuristic and informational.
- Colluding RPC servers can omit transactions or return false simulation results, though they can never sign. With the optional confidential balance, the configured Helius provider can see network metadata (IP address, timing and the public accounts involved).
- No independent audit and no automated runs on physical StrongBox hardware (see above).
