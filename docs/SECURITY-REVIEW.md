# Security review (history up to 2026-11-26/28)

> **Update note (`v5.3.0`–`v5.5.0`, 2026-11-30):** this document preserves the historical record of rounds F-01 to F-25. For the current architecture — including the persistent offline RSA-4096 key (`1705dd89...`), Quick Send with contextual biometrics restricted to HMAC-approved destinations, and the `v5.5.0` adversarial fixes `R1`–`R7` (private `UpdateStatusReceiver`, direct `PinnedIpSslSocketFactory` without a second DNS lookup, official V1 `DepositIxData`/`TransactIxData` deserializers, explicit `Finding.blocking` and `SendPolicy` without `System.currentTimeMillis()`) — see [`../SECURITY.md`](../SECURITY.md) and [`../CHANGELOG.md`](../CHANGELOG.md).

Date: 2026-11-26 · Original scope: the `main` code at the time, the signed release APK and the GitHub publication.

Internal review in two roles: **attack** (trying to break each area below, treating the wallet as if it held
large amounts) and **defense** (fixing, testing and documenting). It is not an external audit or a statement of
compliance; the OWASP MASVS areas served as a guide.

## Findings and fixes

| ID | Area | Finding | Severity | Status |
|---|---|---|---|---|
| F-01 | Confidential balance / RPC | The confidential operation's simulation only checked whether there was an error. A tampered endpoint or bridge could prepare an operation that removed more SOL from the public balance than the reviewed amount. | High | 🔧 The simulation must return the wallet balance after the operation. If the drop exceeds the deposit amount + fee + a rent margin (0.01 SOL), the operation is refused. Without the simulated balance, it is also refused. `CoordinatorTest`. |
| F-02 | Confidential balance / tampering | The review showed whatever the native bridge returned, without confirming that it matched the user's request. | Medium | 🔧 The returned operation, amount and public destination must equal the requested ones; for transfers, the typed destination is mandatory. Any difference discards the message. |
| F-03 | Storage / screen | The Helius endpoint URL, including the API key, appeared in the clear in Settings. | Low | 🔧 Masked field; the interface shows only the host. |
| F-04 | Overlay (tapjacking) | `filterTouchesWhenObscured` discards touches when the window is **fully** covered; a **partial** overlay could still pass touches through. | Medium | 🔧 On the PIN, lock, review, confidential balance, phrase and export screens, touches with `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` are discarded and the user is warned. This adds to `HIDE_OVERLAY_WINDOWS`. |
| F-05 | Accessibility | A malicious accessibility service can read the screen and simulate taps. | Medium | 🔧 On Android 14+, the window is marked as sensitive data (`ACCESSIBILITY_DATA_SENSITIVE_YES`): only services declared as accessibility tools can see it. The Security Center lists active services that do not declare themselves tools. |
| F-06 | Clipboard | A copied address stayed on the clipboard indefinitely. | Low | 🔧 Cleared after 2 min if it is still the same. Pasting the phrase or the key still clears the clipboard immediately. |
| F-07 | Address poisoning | The defense depended on reading the full address and on the similarity warning against previous destinations. | Medium | 🔧 A new destination requires typing the last 4 characters before signing (on by default). The similarity warning also considers contacts. Optional: “Contacts only”. |
| F-08 | Root signals | Only classic `su` paths and `test-keys`. | Low | 🔧 Also Magisk, KernelSU, APatch, `userdebug`/`eng` and Magisk mounts. Still informational: hidden root goes unnoticed. |
| F-09 | Supply chain | Components that were no longer used remained in `gradle/verification-metadata.xml`. | Low | 🔧 Removed; hash verification covers only what goes into the build. `cargo test --locked`. |
| F-10 | Clock | A time-based rule (daily limit, 24 h waits) would be vulnerable to anyone who changes the device clock. | Medium | 🔧 The rules use the time of the network's last finalized block, the lower of two servers. Without a response, the send is refused. |
| F-11 | RPC / expiry | The default secondary server (PublicNode) returns the **slot** from `getBlockHeight`. When the primary failed, every new blockhash looked expired and sends stalled. | Medium | 🔧 Expiry uses the lower of `getBlockHeight` and `getEpochInfo.blockHeight` (`blockHeightForExpiry`). Found by the real Mainnet test. `CoordinatorTest`. |
| F-12 | Daily limit | The record kept only the 200 most recent sends: 200 dust sends erased a large send and freed the limit. The previous code failed on 12 of 250 seeds of the property test. | High | 🔧 Beyond 200 records, the oldest ones are merged into one (sum and most recent time) without losing value; saturating sums. `SendLimitPropertyTest` (250). |
| F-13 | Send protections / tampering | Tampered preferences (invalid value, wrong type or corrupted record) could turn off the limit or “Contacts only”, or crash the app. | Medium | 🔧 Fail closed: an invalid limit becomes 1 lamport; a present key keeps “Contacts only”; a corrupted record counts as a full window for 24 h; a wrong type does not crash. `SendPolicyTamperTest` (96). |
| F-14 | Address poisoning | The similarity warning required 4+4 matching characters and was case-sensitive: addresses with 3+3 matches or with only case changes slipped through. | Medium | 🔧 Similar if the start and end have ≥ 3 matches, or the start or end has ≥ 5, case-insensitively. `PoisonedAddressIsFlaggedTest` (250), `UnrelatedAddressIsNotFlaggedTest` (150), `AllowlistLookalikeTest` (120). |
| F-15 | Malicious RPC | A malformed blockhash in `getLatestBlockhash` escaped as an `IllegalArgumentException` instead of a handled network error. | Low | 🔧 Becomes an `RpcException` (invalid response). `HostileRpcResultTest` (720), `HostileRpcEnvelopeTest` (360). |
| F-16 | PIN / tampering | The attempt counter has two copies. Restoring an old copy next to a deleted or corrupted one reset the counter. | Medium | 🔧 While the vault exists, a missing or invalid copy locks for 24 h (state written). `PinStateTamperTest` (183), `PinBruteForcePropertyTest` (200). Replacing **both** copies with old versions requires root (limit below). |
| F-17 | RPC / availability | The default secondary server refuses `getMultipleAccounts` with more than 10 accounts. With the primary rate-limited (HTTP 429), the stake list and token metadata failed. | Low | 🔧 Batches of 10 accounts; a primary returning 429 gets up to three retries (0.9 s, 1.8 s, 3.6 s) when the secondary does not respond. Found by the real Mainnet test. `FallbackBatchTest` (100), `NetworkTest`. |
| F-18 | Confidential balance / reconciliation | `TxCoordinator.reconcile()` tried to decode the blockhash via `LegacyMessage.parse(WireTransaction.split(...))`, which always failed for V1 transactions (`0x81`). An expired, unconfirmed confidential operation never became `EXPIRED` and locked the wallet permanently (`BUSY`). | High | 🔧 Added `WireTransaction.splitV1` and `V1MessageFee.blockhash` for reconciliation and dual-evidence expiry for V1 transactions as well. `CoordinatorTest.expiredPrivacyV1TransactionReconcilesAndUnblocksWallet`. |
| F-19 | Confidential balance / send protections | `ChainModel.signPrivacyAndSubmit()` did not re-apply `enforcePrivacyPolicy` immediately before signing (unlike `signAndSubmit`) and read `privacyReview?.counterparty` instead of the immutable `prepared.publicCounterparty`. | High | 🔧 Mandatory re-validation of `enforcePrivacyPolicy` immediately before `signPrivacyPrepared` (closing the session when blocked) and exclusive use of `prepared.publicCounterparty`. |
| F-20 | Send protections / clock | (a) A hostile primary RPC returning `blockTime = 1` won `answers.min()` and made `spentInWindow` discard real spends; (b) `recordPolicySpend` and `addContact` fell back to the device's local clock on a transient failure, allowing the date to be backdated to reset the limit/cooldown. | High | 🔧 `NetworkManager.networkTimeMs()` fails closed when two RPCs diverge by more than 1 h; `ChainModel` keeps a monotonic `lastNetworkTimeMs` floor for fallback writes. `CoordinatorTest`. |
| F-21 | Confidential balance / V1 fee | In `V1MessageFee.maxFeeLamports()`, `u64le` returned a signed `Long`: a priority fee `>= 2^63` became negative and bypassed the ceiling saturation. | Medium | 🔧 Any `priorityFee < 0L` saturates immediately to `Long.MAX_VALUE`, blocking the operation. `V1MessageFeeTest`. |
| F-22 | Transactions / arithmetic | Direct sums (`fee + ataRent`, `amount + rent + fee`, `rent + fee`) in `ChainModel` could overflow `Long` under hostile RPC responses. | Medium | 🔧 Checks rewritten as subtractions with guards against negative values and safe saturation. |
| F-23 | GIF photo / sanitization | `GifSanitizer` copied any chain of sub-blocks in `NETSCAPE2.0`/`ANIMEXTS1.0` extensions (up to 4 MB), allowing a hidden payload to be smuggled. | Medium | 🔧 Keeps only the canonical 3-byte loop sub-block (`03 01 lo hi 00`); any extra payload is discarded. `GifProfilePhotoTest`. |
| F-24 | RPC / explorer | `getSignaturesForAddress` accepted arbitrary strings as signatures, concatenated directly into the explorer URL (`explorer.solana.com/tx/<sig>`). | Low/Medium | 🔧 Strict Base58 validation (1–128 characters) in `RpcClient.getSignaturesForAddress`, `Cluster.explorerTx` and `Cluster.explorerAddress`. `NetworkTest`. |
| F-25 | Security Center | Leftover default label `"Devnet"` in `DeviceSecurityCapabilityManager` in a Mainnet-only app. | Low | 🔧 Default changed to `"Solana"`. |

## Areas checked with no new finding

| Area | What was checked |
|---|---|
| Malicious RPC | Pinned genesis hash, TLS with system CAs only, JSON-RPC `id` checked, sending to multiple servers, expiry only with evidence from two servers, local decoding. |
| Transaction tampering | The reviewed hash is the signed hash; the signer checks the fee payer, the allowlist and the mandatory simulation. |
| Intents and deep links | Only the main Activity is exported; it reads no data or extras. The profileinstaller receiver was removed. `verify_apk_manifest.py` and `ManifestAndWindowSecurityTest`. |
| Backup and restore | `allowBackup=false`, `fullBackupContent=false` and empty extraction rules (cloud and device-to-device transfer). |
| Memory | PIN in a `CharArray` wiped after use; seeds in `SecretBytes` zeroed (best effort, ADR 0012). |
| Timing | PIN checked through KDF + AEAD; constant-time MAC comparisons (`MessageDigest.isEqual`). |
| Authentication | PIN mandatory for every signature, enforced by the custody layer; biometrics only open the view. |

## New optional protections

Under **Settings › Security**:

- **Contacts** (up to 200) and **Contacts only**: SOL and tokens only to contacts or your own wallets; a new contact
  can only receive funds 24 h after being added.
- **Daily SOL limit:** a rolling 24 h window for SOL sends, confidential transfers and withdrawals to
  third parties. Staking does not count. Tokens are covered by “Contacts only”.
- **Confirm new address** (on by default).
- Tightening takes effect immediately. Loosening (turning off “Contacts only”, raising or removing the limit, turning off the confirmation)
  requires the PIN and only takes effect 24 h later; it can be cancelled.
- The rules are applied during preparation, during authorization and immediately before signing.

Evaluated and not included: **a delay before large sends.** A signed Solana transaction expires in roughly 60 to
90 s, so the delay would have to happen before signing; against someone who already knows the PIN it adds little beyond
what the daily limit and the 24 h wait for loosening already provide. There is also no “panic button”: a fake lockdown
would give a sense of security that the app cannot guarantee.

## Remaining limits

- **No independent external audit.** Automated tests run on a simulated Android (Robolectric); there was no test
  on a physical device with real funds in this environment.
- The send protections live in the app's private storage. Someone with root can change them; they protect against
  someone who has the unlocked device and the PIN, not against a compromised system.
- If the daily-limit send record is corrupted, the app treats the window as full for 24 h (fail closed).
- The daily limit counts SOL; tokens are covered by “Contacts only”.
- The default secondary server refuses the list of token accounts by owner; if the primary is rate-limited for a long time,
  the token list is unavailable until the primary responds.
- A custom RPC could report a false time; the app uses the lower of its time and the secondary server's.
- The accessibility marking applies on Android 14+; services declared as accessibility tools
  can still see the screen.
- Text typed into fields (for example, the phrase during restore) goes through a Compose `String` and cannot be
  reliably wiped from memory.
- Root, a compromised system, biometric coercion within the chosen window and colluding RPCs remain as described
  in `docs/threat-model.md` and `docs/SECURITY-REPORT.md`.

## Previous review (kept)

- Workflows that generated keys in CI and published Releases were removed; a single CI workflow remains, with no
  signing, no Secrets and no publishing.
- Inspection variant (screen capture allowed) only in a debug build with package `com.lockwallet.app.test`; the release
  pins `FLAG_SECURE` (`ReleaseScreenPolicyTest`).
- Sanitized, bounded GIF photo (`GifSanitizer`: ≤ 4 MB, ≤ 1024 px, ≤ 300 frames; `GifProfilePhotoTest`).
- Inactivity lock (1/2/5/10 min, default 5); deleting the wallet removes the photo.

## Signing and repository

- **Single-use disposable signature (*burn-after-signing*):** each final published APK was born with an ephemeral RSA-4096 key, destroyed immediately after signing. No private key, keystore, `signing.properties`, `local.properties` or token remains with the author, in agents, in Git or in GitHub Secrets.
- The SHA-256 of the APK and of this Release's single certificate are published in the Release notes and in `README.md`. Earlier installations with a different certificate require a verified backup, uninstalling, a clean install and a restore.

## Tests

- `./gradlew ciCheck`: 5,590 JVM/Robolectric tests (0 failures, 0 errors, 0 skipped), release lint (0 errors),
  architecture guards and inspection of the release APK manifest. Per module: app 2,767, custody/local 465, core/solana 833, core/crypto 215, data/rpc 1,302, data/price 8.
- `cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib`: 4 tests.
- `./gradlew :data:rpc:mainnetTest`: real Mainnet simulation of the send and stake messages, without signing or sending
  (outside the hermetic suite because it depends on the network). Passed on 2026-11-26.

New groups in this review (executed cases):

| Group | Suites | Cases |
|---|---|---|
| Security · send protections (app) | SendLimitPropertyTest 250, SendCooldownBypassTest 72, SendPolicyTamperTest 96, AllowlistLookalikeTest 120, PoisonedAddressIsFlaggedTest 250, UnrelatedAddressIsNotFlaggedTest 150 | 938 |
| Security · hostile input (app) | UserAmountAbuseTest 30, DisplayedAmountRoundTripTest 150, SecretPasteTest 24, HostileIntentTest 28 | 232 |
| Security · PIN (custody) | PinBruteForcePropertyTest 200, PinStateTamperTest 183 | 383 |
| Security · transactions and formats (core/solana) | DecodeDivergenceTest 300, AnalyzerRefusalTest 12, Base58PropertyTest 200, AmountParseTest 41, AmountRoundTripTest 200, QrPayloadTest 29 | 782 |
| Security · backup (core/crypto) | BackupTamperTest 133, BackupShapeTest 24, BackupPasswordNearMissTest 16 | 173 |
| Security · hostile RPC (data/rpc) | HostileRpcResultTest 720, HostileRpcEnvelopeTest 360, ConfidentialGuardTest 84, FallbackBatchTest 100 | 1,264 |
| Design · huge amounts and decimal places | CompactBoundaryTest 40, CompactPropertyTest 400, CompactFiatTest 120, CompactUnitsTest 112, CompactEdgeTest 4, DisplayDecimalsTest 200, DisplayDecimalsEdgeTest 7 | 883 |
| Design · layout (4 widths × 4 font scales × 2 themes) | HeroBalanceLayoutTest 160, AssetRowLayoutTest 96, SettingsRowLayoutTest 32, ReviewAmountLayoutTest 96 | 384 |
| Design · glass contrast | ContrastMatrixTest 168, MonochromeTest 24 | 192 |
| **Total** | security 3,772 · design 1,459 | **5,231** |
