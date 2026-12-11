# Release, Provenance and Operational Continuity Checklist

Official procedure for a verifiable CI build, SBOM generation, offline signing, reproducibility inspection and publication of a new **Lock Wallet** version, while preserving the cryptographic continuity required by the in-app updater (`AppUpdater`).

## Pinned build environment (toolchain)

- **CI system:** GitHub Actions `ubuntu-24.04`
- **JDK:** Temurin `21` on the CI host (Kotlin/Java target `JVM 17`)
- **Gradle:** `8.14.3` (with hash verification in `gradle/verification-metadata.xml`)
- **Android SDK:** `platforms;android-36`, `build-tools;36.0.0`, `ndk;27.2.12479018`
- **Rust:** `1.98.1` (`rust-toolchain.toml`, targets `aarch64-linux-android` and `x86_64-linux-android`, `cargo-ndk`, `--locked`)
- **Python 3:** with `tools/requirements-security.txt` (`defusedxml==0.7.1`)

In the commands below, `$BT` stands for `$ANDROID_HOME/build-tools/36.0.0`.

---

## 1. Code and CI verification

- [ ] Update `versionCode` and `versionName` in `app/build.gradle.kts` and in the `ManifestAndWindowSecurityTest` test (the main interface never shows a version number, a rule checked by `FinalReleaseUiTest`). Starting with **5.XIII**, the minor component may be a canonical Roman numeral (`5.XIII` = 5.13; tag `v5.XIII`); `AppUpdater.isNewerTag` compares it numerically and refuses non-canonical forms.
- [ ] Make sure `cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib` and `./gradlew --no-daemon ciCheck` are green on GitHub Actions (`ci.yml`).
- [ ] Generate the CycloneDX 1.5 SBOM (`LockWallet-<version>.cdx.json`) via `tools/sbom.py` during `ci.yml`.
- [ ] Check the SHA-256 of `app-release-unsigned.apk` and of the SBOM in the run summary of the `release-artifact` job before signing offline; sign only the artifact from that run (isolated job, no tests and no cache).
- [ ] Run the deterministic 100,000-sample campaign (`verification-campaign.yml` with `require_full=true`) and consolidate `docs/verification/final-report.json` and `docs/verification/verification-curve.svg`.
- [ ] Confirm that `README.md`, `CHANGELOG.md`, `SECURITY.md`, `CONTRIBUTING.md` and the GitHub repository description are consistent with each other.

## 2. Persistent offline signing key

- Official releases are signed **exclusively offline** with the maintainer's **RSA-4096 PKCS12** key, whose single certificate has the fixed SHA-256 digest:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- No private key, `.p12`, `.jks`, `signing.properties` or password ever enters Git, the project workspace, artifacts or GitHub Actions secrets.
- Offline signing procedure for the `app-release-unsigned.apk` downloaded from the official CI artifact:
  1. Copy the offline key package into an isolated temporary directory in RAM/tmp (`/tmp/lw-sign-*`), never moving or deleting the maintainer's original master file.
  2. Run `$BT/zipalign -p -f 4 app-release-unsigned.apk LockWallet-aligned.apk`.
  3. Run `$BT/apksigner sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --ks <keystore.p12> --out LockWallet.apk LockWallet-aligned.apk`.
  4. Remove `/tmp/lw-sign-*` immediately after verifying the signed APK.

## 3. Signed APK verification and provenance (comparison with CI)

- [ ] `$BT/apksigner verify --verbose --print-certs --min-sdk-version 31 LockWallet.apk`:
      schemes v2 and v3 `true` (v1 `false`), exactly one signer, and a certificate SHA-256 digest equal to
      `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- [ ] `python3 tools/verify_apk_manifest.py --aapt2 "$BT/aapt2" --apk LockWallet.apk --release`:
      confirms `allowBackup=false`, `usesCleartextTraffic=false`, `MainActivity` as the only exported component and `UpdateStatusReceiver` with `exported=false`.
- [ ] `sha256sum LockWallet.apk > LockWallet.apk.sha256`.
- **Independent provenance verification against CI:**
  - Because `LockWallet.apk` is signed directly from the `app-release-unsigned.apk` produced by the public `ci.yml` workflow (only applying `zipalign` + the APK Signature Scheme v2/v3 block, with no code recompiled outside CI), any auditor can extract both APKs (`unzip`) and confirm that every internal file (`classes*.dex`, `lib/arm64-v8a/liblockwallet_privacy.so`, `lib/x86_64/liblockwallet_privacy.so`, `AndroidManifest.xml` and `resources.arsc`) has **byte-for-byte identical SHA-256 hashes** to the `lockwallet-unsigned-release-apk` artifact from GitHub Actions.
  - Known sources of variation when rebuilding from scratch on another machine outside the same CI runner: absolute Rust/NDK build paths if `CARGO_HOME`/the base directory differ; for that reason the recommended primary verification compares ZIP entries against the public artifact from the `ubuntu-24.04` runner.

## 4. Secret scan before every push

- [ ] `git status` free of `local.properties`, `.p12`, `.jks`, `signing.properties` or `.apk`.
- [ ] A `.gitleaks.toml`-compatible scan with no private keys, `ghp_`/`github_pat_` tokens or passwords in the code or in `.git/config`.

## 5. Operational continuity (single-maintainer risk)

- **Signing key backup:** keep at least two encrypted offline copies on separate physical media, independent of the everyday computer.
- **Independence of user funds:** Lock Wallet wallets use open deterministic standards (BIP-39 2,048-word English list + SLIP-0010 `m/44'/501'/n'/0'` + LWRP v1). Even in the extreme case of the repository being discontinued or the APK signing key being lost, no funds depend on project servers or future updates to be recovered or moved.
- **Emergency key rotation:** if the offline key is lost or compromised, never disable certificate verification in `AppUpdater`; publish a clear notice instructing users to check their BIP-39 phrase / `.lwrp` backup before performing a clean reinstall under the new certificate.
