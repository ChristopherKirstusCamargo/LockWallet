# Changelog

All notable changes in each **Lock Wallet** release. Dates use the YYYY-MM-DD format. The app keeps its clean-interface rule (no version numbers on the main screens) and uses a SemVer `versionName` plus a monotonic `versionCode` in the Android manifest for safe *in-place* updates.

## [5.XXI] - 2026-12-13 - Helius private balance synchronization (versionCode 42)

- **Test the private service before saving:** a successful Mainnet genesis check only established access to the public RPC. Configuration now also checks both SPR read routes (`getShieldedTransactionsByTags` and `getEncryptedUtxosByTags`) with a fixed public probe tag. No wallet identity or keys are used by the probe. An unavailable private service is rejected before saving; a failed replacement preserves the previous configuration. Existing configurations are checked again when opening the private balance.
- **Recover from temporary indexer failures:** the pinned SDK's slot poll returned transport, rate-limit and server errors immediately. Private balance scans, their Solana slot reads and the scans before private transfers/withdrawals now retry these read-only requests up to three times with bounded backoff. Every attempt retains the required Solana slot. Exhaustion, stale responses and malformed data remain errors; they never become a fabricated zero balance. Proving, signing and submission are not retried by this change.
- **Keep RPC and SPR routes separate:** root Helius URLs and `/v1/spr` URLs are normalized into separate root RPC and private-service URLs, preserving the API key encoding. Solana slot/account/blockhash requests no longer accidentally use the SPR path. Duplicate keys, credentials, fragments and unrelated paths are rejected.
- **Explain the failure:** fixed native codes and translated messages distinguish denied access, unavailable Privacy Rings methods, a busy service and an indexer still behind Solana. Provider text and API keys are never shown in these errors.
- **Regression coverage:** real SDK scans against a local HTTP indexer cover a 429 followed by recovery, denied access, stale snapshots and bounded retries. JVM/Robolectric tests cover private capability checks, URL normalization, malformed replies, rejected replacements and error translation. Validation does not use the maintainer's live Helius key or move funds.

## [5.XX] - 2026-12-12 - confidential balance audit fixes, cleaner Lightning Send screens and translated network errors (versionCode 41)

An end-to-end audit of the confidential balance (Solana Privacy Rings, Default Ring): lifecycle and lock wiping, the native session bridge, V1 transaction preparation and the confidential screen. Every finding was checked against the code; the confirmed bugs below are fixed and covered by tests.

- **No UI freeze while preparing a confidential operation:** preparing a deposit, confidential transfer or withdrawal (UTXO sync, Helius TEE proof and blockhash reads) ran its native network calls on the main thread, freezing the screen for the whole round trip and risking an "app not responding" prompt. These calls now run off the main thread, like the balance sync already did.
- **Locking is never delayed by the confidential balance:** closing a session waited for any confidential sync or proof still in flight, so locking, leaving the app or exiting the confidential screen during a sync could block the interface until the network answered. The session is now flagged closed at once (the native layer already discards an interrupted result), a session that is closed never reopens its confidential keys, and a balance sync that finishes after a lock, wallet switch or exit no longer writes its stale result back.
- **Confidential errors in your language:** failures from the native confidential layer were single-language technical sentences. Opening the confidential balance showed them verbatim in every language, while preparing an operation hid them behind a generic error (an insufficient confidential balance looked like an unexpected failure). They are now mapped to clear, translated reasons in all 10 languages: insufficient confidential balance, proof service unavailable, network unreachable, invalid endpoint or destination, session ended, unavailable on this device, or a generic "nothing was signed" fallback. V1 preparation and submission refusals are translated the same way.
- **Translated visibility line in the confidential review:** the "Visibility" line of the review and of the PIN confirmation came untranslated from the native layer; it now uses the app's own 10-language text.
- **The fee limit applies to confidential operations:** the optional network fee limit is a hard ceiling, but confidential deposits, transfers and withdrawals ignored it. Their fee is fixed by the confidential message itself and cannot be lowered, so an operation above the limit is now refused before signing with the usual "fee would exceed your limit" message, matching the 5,000-lamport explanation added in 5.XIX.
- **No dead end after a failed confidential authorization:** when the confirmation PIN was accepted but the operation could not be signed (validity expired, a send protection blocked it, or the review was gone), the app stayed on the PIN screen, where typing the PIN again could only fail. It now returns to the confidential screen to prepare again, or to Home when the confidential session has ended, with the reason shown.
- **Checked and confirmed working:** wallet and network switches and locks wipe the session and pending review; the review is bound to the exact operation, amount and destination, and the native layer re-verifies the exact message and hash before custody signs; signing requires a PIN session; message, hash and signature buffers are wiped; the public-wallet loss guard, dual-RPC simulation and validity bounds hold; withdrawal destination protections apply; the confidential screen respects hidden balances and screenshot protection; the "Public" pill appears only on public sends.
- Covered by the new `ConfidentialBalanceAuditTest` and `ConfidentialSessionCloseTest`, a new `CoordinatorTest` case and the updated version test.

### Lightning Send

- **A cleaner send screen:** the screen now follows the regular Send layout: the account card, the centred amount with SOL shown once, one recipient card and one speed card. The recipient card shows the selected trusted address in full before confirmation; when several addresses are saved, they appear as compact chips in the same card instead of a separate list. The speed card holds the 2x–5x selector and a single network fee line. Removed: the five-line fee breakdown (base fee, priority, impact versus 2x, estimated total and quote source), the Compute Budget note, the repeated "Authentication" line, the no-biometrics banner (the 0.5 SOL cap stays as one line above the confirm button and as the amount warning) and the fee preview on the empty state, which now shows only a short title, one line and the setup button.
- **A cleaner settings screen:** the default speed uses the same speed card. Saved addresses are listed first, followed by the form to add a new one. The explanatory paragraphs were replaced by one short cue ("PIN + biometrics · one new address per hour"), which becomes a countdown while the one-hour interval is active. The address field gained a QR scan button, and the in-screen help text was shortened to three plain sentences.
- **Security unchanged:** opening and changing Lightning settings still requires the PIN; the 10 SOL custody ceiling, the 0.5 SOL limit without biometrics, contacts-only mode, the daily limit, the one-hour interval between new addresses, the integrity check of saved addresses, screenshot protection and the resume-after-unlock exclusion all work as before.

### Network errors

- **Translated network refusals:** when a Solana RPC node returned a JSON-RPC error on the regular path (balance, tokens, staking, preparing a send), the app showed "Network refused:" followed by the node's raw message, which was English or technical in every language and let any endpoint put its own words on screen. The node's message is now classified by its standard error code and never shown. Instead, a clear reason appears in all 10 languages: blockhash expired, not enough SOL, minimum balance (rent), simulation failed, node out of sync, or a generic refusal. Node errors that reach the confidential balance path use the same mapping.
- **No raw error JSON after a failed transaction:** the failure notice appended the node's raw error (for example an InstructionError tuple). It now adds a translated reason when it is known (not enough SOL, minimum balance) and nothing otherwise. The explorer link still holds the full detail.
- Covered by the new `LightningRedesignAndNetErrorsTest`.

## [5.XIX] - 2026-12-12 - clean QR popups, a public-transfer pill, flexible fee limits, trusted validators and single-account cloud backups (versionCode 40)

- **Crisp avatars on the send screens:** the wallet avatar next to the account name was drawn at 16 dp with default font padding, so the initial letter was cut off, and the wallet's profile photo was never passed to that card. The avatar now uses tight text metrics (no font padding, a one-em line centred in the disc), takes the first whole character of the name (accented letters and emoji included) and shows the profile photo on the SOL and token send screens.
- **QR codes open in a clean popup on every screen:** scanning no longer opens the camera inline under the address field. Tapping the scan button on the SOL or token send screens opens an in-window popup with only the camera viewfinder; a valid address fills the field and closes it at once, and a tap outside, a drag or Back dismisses it. On the Receive screen, tapping the QR code opens it full size in the same popup with nothing else on screen. The popup is drawn inside the app window (never a separate dialog window), so screenshot protection and obscured-touch filtering still apply.
- **Network fee limit without the 5,000-lamport floor:** the optional fee limit now accepts any value from 1 lamport up to the existing maximum. Solana charges a fixed base fee of 5,000 lamports per signature, so with a lower limit every transaction is stopped before signing and nothing is sent or charged; when such a limit is entered, a short popup explains this and closes with "Understood". Stored limits that are damaged still fail safe to the base fee.
- **"Public" glass pill on the send screens:** the bottom notice about public transfers was removed. A small glass "Public" pill now sits in the corner of the asset card; tapping it opens a short explanation that addresses, asset and amount are visible on the Solana network and how to hide the amount with the confidential balance.
- **Simpler balance header:** the separate fiat/SOL switch on the Home balance was removed. A single tap on the balance still switches between the fiat currency and SOL, and a double tap still hides it.
- **Recommended validators are widely known operators:** the curated list now holds Helius, Jupiter, Jito, Anza, Solflare, Laine, Everstake and Nansen. Every vote account and node identity was verified on 2026-12-12 (epoch 1112) against Solana mainnet `getVoteAccounts` (active, non-delinquent, commission at or below the 10 % ceiling) and cross-checked with each node's on-chain validator-info name and published website. The live health, commission-jump and concentration checks are unchanged, so an entry that becomes delinquent, raises its commission or changes its node identity is still hidden or blocked automatically.
- **One cloud backup per wallet, and OneDrive removed:** the cloud backup and restore screens now offer only Google Drive and GitHub Gist; OneDrive is no longer shown anywhere. After a wallet is backed up and verified (in Settings or during cloud onboarding), or a backup is verified with its password, the wallet is linked to that provider and account. The link is stored locally per wallet as the provider, a SHA-256 of the provider's account id and a display label, never a token, password or the raw id. A linked wallet's backup screen offers only its provider, rejects a sign-in with another account, refuses a backup to another provider or account, and no longer offers a second backup while one already exists in the linked account. Deleting the wallet removes its link. Google Drive now also reads the account's `permissionId` and GitHub uses the login to identify the account.
- **Profile photo picker no longer locks mid-pick:** opening the system gallery from the profile was treated as leaving the app, so the wallet locked, asked for the PIN while choosing and often dropped the selected photo. The gallery is now handled like the other system pickers: the session is kept within the same bounded watchdog as the document picker, so an abandoned gallery still locks the wallet after the ceiling. If the screen is recreated while the gallery is open, the photo is still applied to the right wallet, and after a watchdog lock unlocking returns to that profile.
- Covered by the new `Release5XIXTest` and updated fee, cloud and version tests.

## [5.XVIII] - 2026-12-11 - return to the same screen after unlocking, a smoother recovery phrase input and a simpler stake picker (versionCode 39)

- **Return to where you were after unlocking:** leaving the app still locks it immediately and wipes every secret, open session, draft, pending signature or review, export data, cloud token and Lightning settings authorization, exactly as before. Previously the unlock always landed on Home by design, because the lock replaced the current screen and nothing remembered it. Now, after unlocking with biometrics or the PIN, the app returns to the screen that was open, but only for an explicit allow-list of screens that hold no secret and no authorization: wallet details, settings sections, network, contacts, receive, token, stake account, new stake, send (with an empty form) and the Security Center. Phrase, reveal, export, review, privacy, authorization, onboarding, transaction status and Lightning settings screens are never remembered and always return to Home. The remembered target is only a navigation reference, is checked against the current wallets, tokens and stake accounts on unlock (falling back to Home if it no longer exists), is consumed on use, and is cleared by the emergency "Lock now" action. Covered by the new `ResumeAfterUnlockTest`.
- **Recovery phrase suggestions no longer move the cursor:** tapping a BIP-39 suggestion used to keep the old cursor position, leaving it in the middle of the completed word. The phrase field now tracks its cursor, replaces only the word being typed (at the end or in the middle of the phrase) and places the cursor right after the inserted word and its space, so the next word can be typed immediately. No space is added after the 24th word. Suggestions follow the cursor, and normalization (lowercase, single spaces) keeps the cursor in place while typing. The same password keyboard, no-autocorrect flags, clipboard wipe and on-exit clearing still apply. Covered by new `MnemonicPhraseInputTest` and `PhraseEditorTest` cases.
- **Refined recovery phrase screen:** suggestions now appear as hairline pills sized for one-handed use, with the typed letters dimmed and the completion in full contrast; a single remaining match is shown inverted as the obvious pick, and the bar folds in and out smoothly above the keyboard. The word counter shows progress toward the next accepted length (for example `9 / 12`) with a thin progress line, and the accepted lengths (12, 15, 18, 21, 24) highlight the next target and the reached one.
- **Redesigned stake picker with an honest estimated APY:** the new-stake screen now opens on a simple view that lists the five best pickable recommended validators with just their name and estimated net APY, large and right-aligned, without vote addresses, commission or stake figures. The estimate is computed only from live on-chain data: the validator inflation rate (`getInflationRate`) × total supply (`getSupply`) ÷ total active stake (`getVoteAccounts`), reduced by each validator's commission and measured performance; it excludes MEV and compounding. If any input is unavailable or implausible the figure is shown as "—" and never guessed. The "Advanced" toggle switches to the detailed view: every recommended validator with commission, performance, active stake and status flags, plus the full validator list with its estimated APY and the vote-address search. Closing the advanced view drops a pick that is no longer visible. The new label is translated into all 10 languages, and the two new RPC reads go through the same strict parser and hostile-response tests as the rest of the client. Covered by the new `StakeApyTest` and `InflationRateParseTest` and the updated `StakePickerUiTest`.

## [5.XVII] - 2026-12-11 - full 10-language localization and cloud onboarding fix (versionCode 38)

- **10-language localization overhaul:** all in-app text is now drawn from the 10 supported languages (Portuguese, English, Spanish, Russian, Chinese, Japanese, Hindi, Bengali, Urdu and Arabic). 473 hardcoded UI strings across onboarding, the lock screen, sending, review, tokens, staking, the private tab, send protections, contacts, Lightning and trusted-address policies, profile photo and in-app update errors were moved into 464 new keys translated in all 10 languages, leaving no hardcoded Portuguese UI string outside `tr(...)`. Arabic number agreement is handled for PIN lengths, word counts and limits, and scheduled send-protection changes and lamport counts now use the selected language's formats. 26 catalogue and formatting issues were fixed across the 10 languages, including mixed-script words in Bengali, Hindi and Urdu, Portuguese leaks in Spanish, the token/tokens label, the "Recovery Package" naming, RPC fallback wording and Help copy. A new automated `LocalizationAuditTest` guards against mixed scripts, Portuguese leaks, hardcoded Portuguese outside `tr(...)` and placeholder mismatches.
- **Google Drive and unified cloud onboarding:** fixed the cloud onboarding screen that could stay on "Searching for backup" indefinitely after signing in. The onboarding draft's `cloudCreate`, `material` and `account` values are now observable Compose state, so the screen updates as soon as the backup search finishes. If listing backups fails after the account is connected, the screen now shows the error with a Back action instead of the spinner, and unexpected errors during authorization end in a clear failure state instead of leaving the flow waiting. Covered by the new `CloudOnboardingStateTest`.
- **GitHub sign-in:** the GitHub Device Flow was verified live against the configured OAuth App Client ID, which is compiled into this build together with the Google Client ID.
- **Validation:** the full `ciCheck` suite passed with 6,155 tests (0 failures, 0 errors, 0 skipped), together with the module-boundary, forbidden-API and release APK manifest checks.

## [5.XVI] — 2026-12-11 — sign in with Google or GitHub from the first screen (versionCode 37)

> **Official release:** APK SHA-256 `aec8bcdd5dbc21b2cfc1b323f8839b03d2e2e5dd1ce6efdc37c8016e38332812` · certificate `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` · 23,967,290 bytes.

- **Frictionless backup password without weakening anything:** "Generate" creates 8 easy-to-read words (88 bits) in one tap, and "Generate another" replaces them instantly; users who prefer to type their own password get a live strength bar, a show/hide toggle and a confirmation field that appears only once the password is already strong. The offline-attack policy and the LWRP v2 Argon2id parameters stay exactly the same, so a file copied from Google Drive or a Gist is no easier to crack.
- **Animations:** smooth transitions between generating and typing the password, animated changes of the generated words and of the password strength; the Google | GitHub pill uses the same spring touch feedback as the rest of the app and respects the system's reduced-motion setting.
- **First screen:** below "Create a wallet" and "Add an existing wallet", one pill with the Google and GitHub marks (monochrome, with an accessible name in all 10 languages). After sign-in, the account decides the path: if a Lock Wallet backup already exists, the restore opens directly (backup password, address check, PIN); if none exists, a new 12-word wallet is created on the device, the backup password (8 generated words or an own password under the same policy) and the PIN are requested, and only after the local vault is sealed is the encrypted LWRP v2 package uploaded, downloaded back and checked byte for byte. The recovery phrase stays available in Settings → Security.
- **Google Drive:** native Google Play services sign-in (`AuthorizationClient`), scope `drive.appdata` only, token in memory only. The `RevocationBoundService` exported by `play-services-auth` (legacy Google Sign-In API, unused) is removed from the manifest: this does not change how the app works, does not open any vulnerability, and does not make the app or its users less safe. SHA-256 checksums of every artifact are pinned in `gradle/verification-metadata.xml`. New `-Plockwallet.googleClientId=` with the same validation as the other providers.
- **Protections kept:** locking or leaving the app at any step discards the token, the pending package and the not-yet-sealed wallet; a sign-in result that arrives after a lock is wiped without being used. The unified screen is covered by FLAG_SECURE, the overlay touch filter and the accessibility shield.

## [5.XV] — 2026-12-11 — secure cloud recovery, design and animations (versionCode 36)

> Version name: **LockWallet 5.XV** (`versionName` `5.XV`; XV = 15). For several releases, Lock Wallet proudly advertised "zero cloud backup". That still holds for anyone who wants it: without connecting a provider, nothing leaves the device. The new option is an optional encrypted copy for people who would rather not depend on a single sheet of paper. There has been no external audit; the adversarial review was internal. The signed APK was built with the offline release key and published in the `v5.XV` release; `LockWallet.apk` SHA-256: `40d4cef578eae5f9be5ac4b0060119aebf99a342f28ec56a7e14a65760abe45d`; signing certificate SHA-256: `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.

### Encrypted cloud backup (optional, off by default)
- **New `:data:backup` module** (pure JVM, no external dependencies): isolated transport on `HttpURLConnection`, HTTPS only, host allowlist, no automatic redirects, bounded bodies, 174 B limit per package, retries with backoff and a local rate limiter, and errors that never echo the server body or the token.
- **Providers:** OneDrive in the isolated app folder (`approot`), with OAuth 2.0 Authorization Code + PKCE S256 and `state` in the external browser; secret GitHub Gist with Device Flow (`gist` scope) and a prior warning, with sign-in starting only after explicit confirmation; Google Drive `appDataFolder` adapter implemented and tested, with native Google Play services sign-in deferred (manifest and checksums pending). Apple was excluded (ADR 0026).
- **No `client_secret` in the APK** and no server of our own. The public client IDs come from `-Plockwallet.onedriveClientId` / `-Plockwallet.githubClientId`; without them, the providers are shown as unavailable. Free setup guide in [`docs/cloud-backup-setup.md`](docs/cloud-backup-setup.md).
- **Only the client-side encrypted LWRP v2 package leaves the device** (Argon2id 64 MiB + AES-256-GCM). The LWLE v2 vault is never uploaded. Each upload is downloaded back and opened with the password before it counts as verified.
- **Password:** 8 generated words by default (visually distinct from BIP-39), or an own password scored live by an offline-attack policy (NFC normalization, sequences, keyboard walks, dates, repeated blocks), with mandatory confirmation and a loss warning.
- **Tokens in memory only**, wiped on disconnect, on lock and when returning home; the OneDrive return is accepted only with a pending sign-in and the correct `state`.
- **Restore from onboarding:** Restore → Cloud → provider → authorize → choose the copy → password → confirm the address → PIN → biometrics → transactional sealing. An existing wallet is never replaced.
- **Remote deletion** with explicit confirmation, separate from local wallet deletion. Manual file backup (SAF) is unchanged.
- **Honest copy in all 10 languages:** absolute claims of "everything stays on this device" and "zero cloud sync" were removed.
- **Verification:** 159,808 deterministic fuzz and property samples (fixed seeds) across `:core:crypto`, `:data:backup`, `:custody:local` and `:app`, plus UI smoke tests.
- **Fixes from the internal adversarial review:** the password policy now scores the NFC form that the KDF actually uses (previously, an NFD spelling gained undue points) and rejects zigzag keyboard patterns; sign-in tokens and recoveries completed after the session ended are now discarded and wiped.

### Design and animations
- Motion foundation with reduced-motion support and unified radius, sheet and touch tokens.
- Typography in whole `sp` values and smoother animations in Lightning Send, Home, the PIN pad, Security Center, the lock screen, secret reveal and the cloud screens.

### Documentation
- ADR 0026, threat model (T-96 to T-105), `SECURITY.md`, READMEs and the free OAuth setup guide.

### Pending
- Native Google Drive sign-in, registration of the OneDrive and GitHub client IDs, and end-to-end tests on a physical device against the real providers.

## [5.XIV] — 2026-12-11 — security hardening (versionCode 35)

> Version name: **LockWallet 5.XIV** (`versionName` `5.XIV`; XIV = 14). A security-focused release based on an internal, read-only review of the 5.XIII code. There has been no independent external audit.

### Custody and keys
- **Lightning Send with an unconditional ceiling (LW-04):** `signLightningApproved` refuses any transfer above 10 SOL, even when the caller passes `null` or a higher ceiling; a zero or negative ceiling refuses everything. The UI warns before preparing the transaction.
- **New keys only in hardware (LW-05):** the KEK of a new vault and the biometric key are deleted and refused if the Android Keystore reports the `SOFTWARE` level or an unreadable level. Existing keys are never blocked (no risk of losing access); Security Center keeps showing the real level.
- **8-digit date PINs (LW-26, partial):** DDMMYYYY, MMDDYYYY and YYYYMMDD (years 1900–2099) are refused for new PINs.
- **Auxiliary keys (LW-25):** the HMAC key of the PIN attempt counter (new vaults) and the HMAC key of the biometric policy require an unlocked device when a secure screen lock is set.

### Session and interface
- **External picker and installer (LW-02):** a session kept open by a document picker, permission prompt or system installer locks after 2 minutes in the background (watchdog), and also on return after that period, wiping the pending export password.
- **Accessibility on Android 12/13 (LW-03, LW-P2):** on every Android version, the phrase, quiz, restore, reveal and export screens are hidden from accessibility services that are not part of the system image; a self-declared "accessibility tool" is no longer considered sufficient.
- **Touches through overlays (LW-11):** also refused on Show phrase, Quiz, Restore, Create PIN, Send, New stake and Contacts.
- **Signing blocked under debugging or instrumentation (LW-12):** signing (send, Lightning Send, confidential) is refused while Frida or Xposed/LSPosed/EdXposed is loaded into the process or a debugger is attached to the release build. Weak signals (root, Zygisk, Riru) remain informational only. No data is deleted.
- **Neutral backup name (LW-31):** the suggested file name becomes `lock-wallet-backup-YYYY-MM-DD.lwrp`, without the wallet name.

### Fees (findings from 5.XIII)
- **LW2-01:** when the live priority-fee quote fails (offline or RPC error), the Send screen shows a notice instead of presenting the floor as a live estimate.
- **LW2-04:** an invalid fee limit is never applied, and the screen shows which limit is currently in effect.
- **LW2-05:** a damaged fee preference fails safe: an unreadable tier becomes Minimum and a damaged ceiling becomes the tightest ceiling (5,000 lamports), never "no ceiling".

### Updater
- **LW2-06:** a release is accepted only with a canonical tag (`v5.XIV`, `v5.12.0`), without duplicate official artifacts and with URLs exactly under `github.com/ChristopherKirstusCamargo/LockWallet/releases/download/<tag>/`. The canonical Roman comparison continues (`v5.XIV` > `v5.XIII` > `5.12.0`).

### Build and CI
- **Isolated artifact (LW-P1, LW-P5, LW-P6):** the unsigned APK and the SBOM are built in a dedicated job, only on push to `main`, after the tests, on a clean runner, without unit tests (Robolectric downloads `android-all` at test time, outside `verification-metadata.xml`) and without the Gradle cache; SHA-256 values in the run summary, `if-no-files-found: error`, and checkout with `persist-credentials: false`. The Gradle wrapper is validated.
- **Gitleaks on the full history (LW-13):** push to `main` scans the entire Git history (`fetch-depth: 0`).
- **Governance (LW-14):** `CODEOWNERS` and `cargo audit` in CI.
- **Rust dependencies:** `serde_json` 1.0.154 → 1.0.157 (RUSTSEC-2026-0649, -0650 and -0659). RUSTSEC-2026-0620 (`curve25519-dalek` 4.1.3, AVX-512 backend only available on Rust nightly) is the only advisory ignored in `cargo audit`, in `native/privacy-ring/.cargo/audit.toml`, with its justification: the project uses stable Rust 1.98.1, and the fix (>= 5.1.0) is incompatible with `ed25519-dalek` 2.2.0 and the pinned Solana crates. Remove it once upstream supports 5.x.
- **SBOM with the right version (LW-21):** the SBOM version now comes from `versionName` (previously fixed at `5.11.0`).
- **Signing outside the repository (LW-23):** the build fails if `lockwallet.signingProps` or `storeFile` points inside the repository.

### Deferred (documented in `docs/RELEASE-CHECKLIST.md` and the release report)
- LW-01 (KEK migration of legacy `PIN_ONLY` vaults), LW-06, LW-07, LW-08, LW-09, LW-10, LW-15 to LW-20, LW-22, LW-24, LW-25, LW-26 (minimum 8-digit PIN for new vaults), LW-27 to LW-30, LW2-03 and LW2-07 remain open in this release; LW2-02 was re-evaluated and kept as is (the extra margin is bounded by the fee ceiling and avoids starving heavier transactions).

## [5.XIII] — 2026-12-11 — network fees under user control (versionCode 34)

> Version name: **LockWallet 5.XIII** (`versionName` `5.XIII`; the Roman numeral XIII corresponds to 13). The updater compares canonical Roman components numerically: `v5.XIII` is newer than `5.12.0`.

### Fees
- **Fee selector on the Send screen:** Minimum (priority 0, only the 5,000-lamport base fee per signature), Standard (median of recent non-zero prioritization fees) and Fast (75th percentile, floor of 20,000 micro-lamports/CU), with the exact estimate in lamports and SOL.
- **Optional fee limit:** between 5,000 and 1,005,000 lamports; the price per CU is lowered to fit the limit, and `TxCoordinator.prepare` refuses (`FEE_OVER_CAP`) any message whose cost, computed from its bytes, exceeds the accepted limit. Lightning Send and SOL sends stay bound to the exact fee shown.
- **Lean Compute Budget:** a SOL transfer measured at 450 CU on Mainnet; limit 1,500 → 600 CU. Simulated transactions: measured consumption + 10% + 300 CU (previously + 20% + 1,000 CU). Priority for traditional sends remains capped at 0.001 SOL.

### Security and hygiene
- Tests without personal names (neutral example names on the onboarding and profile screens).
- No changes to the LWLE v2 envelope, custody, PIN or Keystore; existing vaults open without migration.

## [5.12.0] — 2026-12-06 — design consolidation (versionCode 33)

> **Official release:** APK SHA-256 `91642f77c422cf7cf6b78cfe9d021f1341db0413059e40ea6304f42968678e3c` · certificate `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` · commit `c73ce2d6` · CI run 68 on main (success). Security review of the diff: **SAFE**.

### Design
- **A single source of truth for motion:** `Motion` (120/200/280/380 ms); `LwMotion` delegates everything to it; a single loading spinner (`Motion.spin()`, 1200 ms).
- **Canonical numeric heroes:** large values (40 sp) in `HeroNumberText`; `AnimatedNumber` only for inline values (15–16 sp).
- **A single segmented control:** canonical `Segmented` across the whole app, including the 2x/3x/4x/5x selector of Lightning Send.
- **More professional icons, same grid:** 24u vector set, 1.75u stroke, monochrome — HELP, SPARK, SEARCH, FINGER, RINGS, STAKE and WALLET.
- **Onboarding with the same motion:** quiz and PIN creation/confirmation use the shared push/pop (`LwMotion.step`).
- **No change to palette, flows or security:** nothing in cryptography, custody, RPC, policies, `FLAG_SECURE`, phrase/PIN or Keystore was touched.

## [5.11.0] — 2026-12-04 — encryption of the application itself: LWLE v2 envelope and sealed app data (versionCode 32)

> **Official release:** APK SHA-256 `35e9adb2895c9441cc776c65aca9fb50b8b46b17595841ea1baac4d2f3654f00` · certificate `1705dd89…fbab6a` (same as v5.10.0) · built commit `26e6122` · CI run 47316976015. This release addresses the protection of the **application itself** (local storage); no coin/chain cryptography (BIP-39, SLIP-0010, Ed25519, transactions) was changed. Internal review, no external audit — see `docs/adr/0024-envelope-lwle-v2-e-atualizacao.md` and `docs/adr/0025-dados-do-app-selados.md`.

### Security
- **LWLE v2 local envelope (ADR 0024):** the Argon2id cost (`m`, `t`, `p`) is now recorded in the authenticated header, with bounds on both sides; the PIN-layer key is derived with HKDF-SHA-256 (RFC 5869) from the Argon2id output with a random `wrap_salt` and the header hash, so each AES-256-GCM key of the file encrypts exactly one message; new `kek_gen` field reserved for KEK rotation; `-v2` AAD domains prevent reusing ciphertext across versions. Cost unchanged (64 MiB, t = 3, p = 1): unlock time does not change.
- **Automatic, reversible upgrade:** 5.x wallets are rewritten to v2 after a correct PIN unlock (the existing confirmation flow). The previous ciphertext is kept (`<id>.lwle.prev`) until the first full unlock of the new file; a process crash at any step leaves the vault readable; automatic rollback if the unconfirmed v2 fails; pause after two rollbacks; secure deletion of the copy on confirmation and on wallet removal.
- **Sealed app data (ADR 0025):** spending protections (contacts, contacts-only mode, daily limit, new-address confirmation, pending changes and spending) and recipient history are now written with AES-256-GCM under a non-exportable Keystore key, with the record name as AAD. Migration through a single write; marker in the Keystore; plaintext after migration, a tampered value or a lost key read as damage, and the protections fail closed.
- **Tests:** independent LWLE v2 vectors (Python: libsodium, HKDF per RFC 5869, pycryptodome), real installs in the 5.10.0 format, process death at every durable step, wrong PIN, damaged file, flipping of every byte, and erasure and sealing of preferences.

### Compatibility and *downgrade*
- 5.10.x does **not** read LWLE v2; Android prevents installing a lower `versionCode` over it, and 5.10.x refuses higher envelope versions without rewriting them. Phrases and `.lwrp` files (export) are unchanged; restoring the phrase in any version recovers the funds.
- No interface changes; no new screens.

### Not included (deliberately)
- Replacing the biometric RSA key with an elliptic curve, KEK rotation and rebinding the legacy PIN-only KEK to biometrics; post-quantum release signatures; cascaded AEAD, XChaCha20/BLAKE3 and an entropy mixer — reasons in `docs/adr/0024-envelope-lwle-v2-e-atualizacao.md`.

## [5.10.0] — 2026-12-03 — full visual redesign (R4) and security fixes R4-S1, R4-S2 and R4-S3 (versionCode 31)

> **Official release:** APK SHA-256 `e4e8a085346d3acf72c22321013312b066c18eeb97a47e565846e50e90cde91d` · certificate `1705dd89…fbab6a` (same as v5.9.0) · built commit `8716690` · CI run 47242792873.

### Security — internal R4 review (no external audit)
- **`R4-S1` (high, within the app's threat model) — Lightning Send ignored contacts-only mode:** `sendLightningSol` and `signLightningAndSubmit` checked only the daily limit. Both now apply the same policy as a regular send (`policy.check`: contacts-only + daily limit), the latter under `spendMutex` immediately before signing. Regression tests in `R4SecuritySweepTest`.
- **`R4-S2` (low) — *check-then-launch* race in `AppUpdater`:** two quick taps (or the automatic check plus a tap) could start two downloads, and the cleanup of the second could delete the first download's APK during verification. It failed closed but interrupted the update. There is now a *single-flight* guard (`AtomicBoolean` with `compareAndSet` before launch, released in `finally`).
- **`R4-S3` (low) — older tag offered as an update:** any tag different from `v<versionName>` appeared as "Available", and the download was later rejected by the anti-downgrade check. `AppUpdater.isNewerTag` (dotted numeric comparison) now offers only strictly newer tags; non-standard tags keep the previous behavior and still go through full verification.

### Interface — full visual redesign (R4)
- **Visual language:** minimalist black and white, flat surfaces with a hairline outline, and glass only on floating elements (bottom bar and sheets). Identical quick actions; dark switches, avatars, empty states and highlight icons; light fill only for selection and for the single primary button on each screen.
- **Balance (`BalanceHero`):** anchored below the identity, reserved number line (nothing jumps), a number that fits without wrapping or clipping, BRL/SOL toggle on tap, hide on double tap and exact value on long press.
- **Profile:** compact X-style header that collapses on scroll (`CollapsingHeaderScaffold`), with no ghost content under the translucent bar.
- **Large numbers:** consistent abbreviation into `mi`, `bi` and `tri` (above 999 tri the mantissa grows with a thousands separator; from 10^18 it uses a power of ten), truncated to two decimals without overstating; exact balances grouped on review screens.
- **Text and layout:** `WordSafeText` shrinks the font instead of breaking words mid-way; adaptive detail rows; amount field with the unit shown once and centered; smooth content transition under pinned action bars.
- **Every screen:** welcome, create/restore, PIN, receive, Security Center (summary + "Needs attention / All good / Information"), home, send, review/authorization, Lightning Send, stake, token, privacy, contacts, network, settings and lock.
- **Motion:** single specifications (`LwMotion`) for content, tabs, mode and chrome elements.
- **Quality:** layout suite at 320/360/411 dp with 1.0×/1.3×/2.0× font scales (normal and billion-range balances), WCAG contrast for flat surfaces, and a layout-issue baseline of zero.

## [5.9.0] — 2026-12-02 — Red Team v5.8.0 remediation (P1–P5) and Lightning Send selector redesign (versionCode 30)

### Security — P1–P5 fixes (Z.ai Red Team campaign v5.8.0)
- **P1 — Journal, RPC and JSON parser integrity:**
  - **`RT-N06` (`TxJournal`):** `LWTXJ2` format with an HMAC-authenticated monotonic epoch and a persisted watermark (`.epoch`), blocking rollback of old journal snapshots.
  - **`RT-N05` (`TxCoordinator`):** `MAX_REBROADCASTS = 45` ceiling preventing infinite rebroadcast when a hostile primary RPC falsely reports `isBlockhashValid = true` after expiry confirmed by the secondary.
  - **`RT-N08` (`TxJournal`):** safe enum validation in legacy journals (controlled `IllegalStateException` instead of `IllegalArgumentException`).
  - **`RT-N02` (`Json` / `MiniJson`):** explicit validation of hexadecimal digits in `\uXXXX` escapes, throwing `JsonException`.
- **P2 — CI and supply-chain hardening:**
  - **`CI-TAG` & `CI-NDK`:** all GitHub Actions pinned by immutable 40-character commit SHA; `cargo-ndk` pinned to `4.1.2 --locked`.
  - **`STALE-SO`:** `native/privacy-ring/Cargo.lock` added to the `inputs` of the `buildPrivacyRingNative` Gradle task.
  - **`CI-LEAK`:** automatic Gitleaks scanning (`.gitleaks.toml`) integrated into `ci.yml` with SHA-256 verification of the binary.
  - **`SBX-NAT`:** `tools/sbom.py --cargo-lock` now includes every Rust crate from `Cargo.lock` in the release's CycloneDX 1.5 SBOM.
- **P3 — Session, clipboard and Bidi hygiene:**
  - **`PHRS-IDLE`:** phrase display/restore screens now have a hard 10-minute foreground ceiling (`PHRASE_MAX_IDLE_MS`).
  - **`IDLE-SYN`:** only physical, non-obscured events (`deviceId > 0`) in `dispatchTouchEvent`/`onKeyDown` renew the idle timer.
  - **`BIO-ARPS`:** two-level `BiometricPrompt` watchdog (`60 s` off screen + unconditional `3 min` ceiling even if the ROM suppresses `onPause`/`onStop`).
  - **`CLPR`:** automatic clearing of a copied address after 2 minutes moved to an application-scoped `Handler` (survives Activity recreation).
  - **`CLIP-BIDI`:** removal of Bidi (`Cf`) and ISO control characters from contact names and trusted addresses (`SendPolicy.sanitizeLabel`).
- **P4 — Network anchors and TOFU-free updater:**
  - **`UPD-SIG` (`AppUpdater`):** compile-time pinning of the official certificate `OFFICIAL_SIGNING_CERT_SHA256` (`1705dd89...`), blocking TOFU poisoning through sideloading.
  - **`RT-N03` & `RT-N04` (`HttpsRpcTransport`):** total per-call deadline (`totalDeadlineMs`) against *slow-drip*, and incremental allocation in 8 KiB blocks in `readFixedBody`.
  - **`RT-N01` (`NetworkManager`):** `usesBuiltInAnchor()` method identifies when both endpoints are custom.
- **P5 — Custody, analyzer and lookalikes:**
  - **`RAC-SEAL`:** serialization through `vaultLock` in `seal()`, `rename()`, `removeWallet()` and `quarantineAll()`.
  - **`OUT-01`:** saturating sum in `Analysis.explicitOutflowLamports`.
  - **`LKA-01`:** `Lookalike.ONE_END` reduced from `5` to `4`, blocking `4+2` poisoning.
- **RF-01:** guaranteed cleanup of LWRP export secrets on SAF picker failures, hostile writes and return to `home()`.

### Interface (Lightning Send)
- The `2x · 3x · 4x · 5x` selector in [`Lightning.kt`](app/src/main/kotlin/com/lockwallet/app/ui/Lightning.kt) was redesigned as a Liquid Glass segmented bar (`heightIn(min = 44.dp)`, clean `15.sp` typography without cramped sub-labels), and the fee table is integrated directly into the card without duplicate glass boxes.

## [5.8.0] — 2026-12-01 — complete adversarial remediation of the 5.6.0 red team campaign: V-05, V-02, V-17 and hardening (versionCode 29)

### Security — completion of the approved vectors against 5.6.0
(Adversarial campaign of 100,000,000 instances; report `Ataques_Aprovados_LockWallet_v5.6.0.pdf`, vectors V-01..V-17. 5.7.0 fixed V-06/V-07; this release fixes the three remaining approved vectors and the partial gaps.)

- **V-05 EXTU (P1, severity 7.8) — the `externalPicker` flag no longer disables locking forever (`AppController`):** the two buttons of the update flow ("Authorize update" and "Finish installation") raised `externalPicker` before opening the system screen, and no return path cleared it; with the flag set, `lockForBackground()` (onPause/onStop) and `checkIdle()` returned immediately — a cancelled installation left the wallet permanently without locking in the background, with the screen off or on inactivity, with the recovery phrase still exposed on return. Now fixed in three layers: (a) `onResume` always clears the flag (any external screen has finished when we return; launchers with a callback still clear it themselves); (b) `checkIdle` stops honoring the flag after 3 continuous minutes in the foreground (a real system screen pauses the activity; a flag in that state is a ROM residue); (c) regression covered by a test of the cycle flag→onPause→onStop→return→new exit→locked.
- **V-02 CTSW (P2, severity 7.2) — contacts are a spending protection: editing requires the PIN, and a new/edited contact asks for the tail again:** with brief access to the unlocked device (the biometric view session was enough), it was possible to remove the "Exchange" contact and recreate it with the same name and the attacker's address — the chip showed only the name, the review replaced verification with the label "Contact: name", and the send went through without the last-4-characters check. Now: (a) creating, renaming and deleting contacts goes through the PIN screen (`AuthPurpose.AddContact`/`RenameContact`/`RemoveContact`; biometrics never authorize); (b) `isNewDestination` treats a contact created **or renamed** in the last 24 h (dual network clock; without a verified time, it fails closed) as a new destination — acknowledgement + 4-character tail on review, for both SOL and tokens; (c) renaming re-arms the 24 h window (`Contact.editedAtMs`, persisted and reconciled like `addedAtMs`); (d) the send-screen chips show name + abbreviated address (`Exchange · 7xKd…9fQz`), never the name alone.
- **V-17 WDLQ (P2, severity 4.8) — confidential withdrawal runs the same destination defenses as a normal send:** `withdraw_sol` applied only `policy.check` (daily limit and "Contacts only"); Help promised the last-4-characters check as a defense against clipboard swapping, but it did not exist in that flow. The withdrawal now computes the lookalike-address warning (`poisoning`), new-destination acknowledgement and typed tail (`withdrawProtections`); the review shows the warnings and the tail input, and the "Authorize with PIN" button is enabled only after verification. Withdrawal to the wallet's own address remains frictionless (the normal exit from the pool).
- **V-14 ARPS (partial gap, severity 5.8) — watchdog for an orphaned biometric prompt:** if the `BiometricPrompt` callback never arrives (ROM bug) while the app is in the background, nothing locked the vault; a watchdog now locks the wallet after 60 s off screen (a late biometric success does not restore the session: `lifecycleEpoch` has already advanced in `lockNow`).
- **V-15 CDFB (partial gap, severity 3.8) — floor for the fallback network anchor:** the `networkMs` captured when the Lightning Send was requested could backdate the anchor of the 1 h cooldown by exactly the waiting time on the authorization screen; the fallback now has the floor `max(fallback, lastNetworkTimeMs)` (the latest verified network time in the session), so the anchor never moves backwards.
- **V-16 NTPR (partial gap, severity 3.0) — end of the silence when the secondary is disabled:** a custom primary on the same registrable domain as the secondary silently disabled the secondary (no dual evidence for expiry and UNKNOWN records); the network server screen now warns explicitly while the condition persists (`secondarySuppressedByPrimary`).
- **Hygiene (5.6.0 regression audit):** `submitPin` uses `isLightningAdminPurpose()` (single source) instead of the duplicated inline list of purposes.

### Build fixes inherited from the 5.7.0 push
- `TxCoordinator`: redundant `tx != null` check removed (broke `:data:rpc` with `-Werror`).
- `ChainReaderTest`: triple-quoted strings damaged by the V-07 commit restored (file syntactically invalid since `a4e6210`).
- `RpcVerificationCampaignTest`: fake endpoints now serve `getBlockHeight` (required by E-57).

### Regressions covered by tests
- `LifecycleWatchdogRegressionTest` (6 tests) and `ContactSwapRegressionTest` (11 tests) reproduce the original bugs (the old code fails, the fixed code passes): full EXTU cycle, ARPS and flag watchdogs, PIN on add/rename/delete contact, tail on new/renamed/recreated-with-the-same-name contacts, chip labels and confidential-withdrawal defenses (new destination, own address, aged contact, lookalike address and absence of a verified clock).

### Documentation and build
- The consolidated errata gains **E-58..E-63**; `SECURITY.md` summarizes the new design guarantees; `versionCode 29` / `versionName 5.8.0`; SBOM/CI now point to `LockWallet-5.8.0.cdx.json`.
- No visual changes beyond the contact chip labels, the notices on the network server screen and the defenses described above; no new dependencies; no changes to cryptography, key generation/storage/derivation or Solana integration beyond what is described.

## [5.7.0] — 2026-12-01 — adversarial remediation V-06/V-07 of the 5.6.0 red team campaign (versionCode 28)

### Security — fixes for the approved vectors against 5.6.0
(Adversarial campaign of 100,000,000 instances; report `Ataques_Aprovados_LockWallet_v5.6.0.pdf`, vectors V-01..V-17.)

- **V-06 LVBI (P1, severity 7.5) — an absurd validity window declared by an RPC no longer mints an immortal record (`ExpiryEvidence` / `TransactionState` / `TxCoordinator`):** a hostile or faulty RPC answering `getLatestBlockhash` with an impossible `lastValidBlockHeight` created an immortal journal record — infinite rebroadcast of the same signed bytes, `EXPIRED` unreachable through the dual-evidence path (E-41), and the wallet stuck forever in `PrepBlocker.BUSY`; the only way out was to clear the app data and restore from the recovery phrase. Now fixed in three layers: (a) the reported window is capped at preparation time to the real block height + `LVBH_PLAUSIBILITY_WINDOW` (500 blocks; real Mainnet windows are ~150), for both traditional sends and the Default Ring V1 confidential operation (the review now shows the capped value); (b) `ExpiryEvidence` gains the `blockhashInvalidEverywhere` route: legacy records already stored with an implausible window now decide their lifetime by their own blockhash — they rebroadcast the same bytes while the primary endpoint still accepts it and retire to `EXPIRED` only when **both** independent, genesis-verified endpoints declare the blockhash dead, with a history search showing no inclusion on both and no divergence; (c) the E-41 pattern remains intact — no single-source negative authorizes a replacement payment.
- **V-07 STKC (severity 5.5; ~50% of owners measured in the 5.5.0/5.6.0 campaigns) — Ed25519 on-curve stake seeds no longer break native staking (`ChainReader.nextStakeSeed`):** `Pda.createWithSeed` never checked whether the derived stake address is a valid Ed25519 curve point, so `nextStakeSeed` could return an index whose `createAccountWithSeed` is rejected on chain — in those wallets, native staking failed forever with a generic simulation error (the F-04 fix from 5.5.0 persisted). Seed candidates now pass through `Ed25519Curve.isOnCurve` (the same decompression test the Solana runtime applies), ensuring that stake account creation and the split destination always land on a derivable index; account discovery keeps scanning all 16 seeds and the withdrawer scan, so existing accounts are never hidden.
- **Regressions covered by tests:** `CoordinatorTest` reproduces the minting of the immortal record by the hostile RPC (old code fails, fixed code passes), the retirement of a legacy record only when the blockhash is dead on both endpoints, and the cap applied to the Default Ring V1 window; `ChainReaderTest` pins the fixture payer, whose seeds 1 and 2 are on-curve (seed 0 occupied ⇒ next viable seed is 3, not 1).

### Documentation and build
- The consolidated errata gains **E-56** (V-07 STKC) and **E-57** (V-06 LVBI); `SECURITY.md` summarizes the two new guarantees in the design section; SBOM/CI now point to `LockWallet-5.7.0.cdx.json`; `versionCode 28` / `versionName 5.7.0`.
- No interface, design or user-flow changes; no new dependencies; no changes to cryptography, key generation/storage/derivation, signing or Solana integration beyond the validity-window cap and the stake seed filter described above.

## [5.6.0] — 2026-11-30 — working Lightning Send and layout review of every screen (versionCode 27)

### Functional fix — Lightning Send (the "PIN + biometrics loop that never saves")
- **Navigation race when registering trusted addresses fixed (`LightningSettingsScreen` / `AppController.go`):** when tapping "+ Add address", the settings screen still composed called `go()`, which cleared `lightningSettingsAuthorized`, and the automatic guard re-issued `openLightningSettings()` mid-transition, **silently replacing the `AddLightningAddress` purpose with `OpenLightningSettings`**. The user entered PIN + biometrics, the wallet merely reopened the settings, and the address was never saved — indefinitely. Now: (a) the Lightning Send administrative authorization hop preserves the authorized settings session; (b) the guard re-authenticates only when `Settings(LIGHTNING)` is really the active destination; (c) the same guarantee applies to rename, remove and multiplier changes.
- **Saving survives an unstable RPC:** `applyAddLightningAddress` now reuses the dual-endpoint network time validated at request time (carried in `AuthPurpose.AddLightningAddress` itself) when the second quote fails (rate limiting on public RPCs), instead of discarding the user's whole authentication. The monotonic anchor is still captured at save time, so the 1 h interval never shortens.
- **Form preserved on failure:** the typed address and label are restored on screen when saving fails after the PIN (previously the form came back empty); cleared only on success.
- **Persistence off the main thread:** writing `lightning-policy.json` (I/O + Keystore MAC + fsync) now runs on `Dispatchers.IO`.
- **Feedback instead of silence:** if the session expires mid-confirmation (app in background), the user sees "Session ended for security. Confirm again." instead of nothing happening.
- **Hardened lifecycle around the biometric prompt (`MainActivity` / `AppController`):** `authPromptActive` prevents a ROM pause during the system prompt from invalidating the authorization in progress; if the user leaves the app with the prompt open, the vault locks as soon as the prompt ends (it never stays unlocked in the background).
- **Regressions covered by tests:** `LightningAuthFlowRegressionTest` (4 tests) reproduces the original bug (fails on the old code, passes on the fixed one), protects rename/remove and validates the network-time fallback and form preservation.

### Layout review of every screen (design language preserved)
- **Detail rows (`DetailLine`) never break numbers again:** the label shrinks (10–15 sp) instead of truncating; the value stays on a single right-aligned line (9–15 sp) instead of breaking "0.000" / "05 SOL" mid-number — affects Lightning Send fees, send review, stake and transaction status.
- **Full address on two balanced lines (22+22):** `GroupedAddressLines` replaces the single 44-character block on review screens and on the Lightning Send verified-destination card — no orphan group on the last line, making human verification easier.
- **Status pills and primary buttons survive large fonts:** `Chip` shrinks the text (9.5–13 sp) before ellipsizing ("AUTHORIZATION REQUIRED" shown in full at 320 dp + 1.3×); `PillButton` shrinks first and only then uses a second line ("Set up trusted addresses" without clipping).
- **The source card balance accepts two lines** ("2.00 SOL available" without "av…" on small screens).
- **Stake (`New stake`):** the network's real minimum delegation (shown next to "Minimum") is now loaded via `getStakeMinimumDelegation`; the duplicate help icon in "Recommended" was removed.
- **Clean code:** removed a merge artifact in the `tr()` call of the "Lightning Priority" group in `Lightning.kt`.
- **Full visual simulation:** `LayoutSimulationTest` / `LayoutStressTest` render 58 real captures (360 dp and 320 dp + 1.3× font, light/dark theme, scrolled screens) for continuous design review; every screen went through assisted visual inspection.

## [5.5.0] — 2026-11-30 — adversarial remediation R1–R7, background updater and CI maturity (versionCode 26)

### Security and applied cryptography
- **R1 & R7 — Complete isolation of `PackageInstaller` callbacks (`AppUpdater` / `UpdateStatusReceiver`):**
  - Removed `ACTION_UPDATE_STATUS` handling and the forwarding of `Intent.EXTRA_INTENT` from the exported `MainActivity`, eliminating any *confused deputy* / arbitrary `Intent` redirection surface.
  - Added a dedicated `UpdateStatusReceiver` with `android:exported="false"`, always built on `context.applicationContext` and an explicit class (`UpdateStatusReceiver::class.java`, fixing a fragility with `ContextWrapper`), authenticated by a random 128-bit token (`SecureRandom`) bound to the active `sessionId` with a 30 min TTL.
  - Added `sanitizeConfirmationIntent`: rejects any `EXTRA_INTENT` with `FLAG_GRANT_*_URI_PERMISSION` flags, `ClipData`, schemes other than `package`/`content`, or activities that do not belong to system packages (`PackageManager.MATCH_SYSTEM_ONLY` + `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP`).
- **R2 — HTTPS/RPC transport with pinning directly on the TLS socket (`HttpsRpcTransport` / `PinnedIpSslSocketFactory`):**
  - Eliminated the use of `HttpsURLConnection` (which performed an implicit second DNS resolution on Android before wrapping the TLS socket).
  - `validateResolvedHost` keeps all validated public IPs in order for resilient *failover*, blocks mixed responses containing private/reserved IPs and requires a strict IP intersection on DNS changes mid-session.
  - `PinnedIpSslSocketFactory` validates the approved IP set, the open/connected socket state, `endpointIdentificationAlgorithm = "HTTPS"`, `SNIHostName` and `HostnameVerifier` in every `SSLSocketFactory` overload.
- **R3 — Canonical semantic validation of Solana V1 instructions in the Rust bridge (`native/privacy-ring`):**
  - Replaced heuristic `.windows(8)` searches with the official SDK deserializers (`DepositIxData::deserialize`, `TransactIxData::deserialize`, `validate_interface_transfers`, `validate_input_tree_contexts`, `settlement_accounts` and `fetch_tag`).
  - Captures a pre-proof cryptographic witness (`ExpectedTransactWitness` from `SppProofInputs`) binding `private_tx_hash`, `tx_viewing_pk`, `salt`, `nullifiers`, `outputs` and `resolved_owner_tags` to the exact approved recipient and amount, revalidated in `verify_and_consume` immediately before the single signature.
- **R4 — Explicit classification in the analyzer (`TransactionAnalyzer`):** `Finding.blocking` becomes an explicit boolean property of each enum constant (23 blockers and 6 warnings), immune to reordering or future insertion of entries.
- **R5 — Send policies 100% independent of the device clock (`SendPolicy` / `ChainModel`):**
  - Removed every fallback to `System.currentTimeMillis()`. Spending confirmed while the dual network clock is unavailable is persisted in `sp.unanchored` (reducing the available limit immediately and surviving restarts) and anchored at the first validated `settle(networkNowMs)`; contacts added offline receive the `UNANCHORED_CONTACT_TIME` sentinel, reconciled before any 24 h cooldown is released.
- **R6 — Hardening of `UnlockedWallet.words()` (`LocalSecureProvider`):** explicitly validates `info.isMnemonic`, `AccountProfile`, the type byte in the authenticated header (`header[38] == KIND_BIP39`) and the canonical entropy size before converting to BIP-39 words, returning `BAD_ACCOUNT` or `CORRUPTED` without exposing sensitive material.

### Play Store-style update experience (`Settings → About`)
- One-tap update executed in an application-scoped background scope (`bgScope`), keeping the download active even when the modal sheet is closed.
- Animated Liquid Glass progress bar, real-time MB counter, `USER_ACTION_NOT_REQUIRED` session (Android 12+) and automatic resume in `onResume` after granting the install permission from the official source.

### SAST, verification scripts, tests and documentation
- Added `.gitleaks.toml` (scope restricted to public deterministic vectors), `tools/requirements-security.txt` (`defusedxml==0.7.1`) and an explicit JNI preservation rule in `custody/local/consumer-rules.pro`.
- Hardened `tools/verify_apk_manifest.py` (binary/APK validation and mandatory check that `UpdateStatusReceiver` is not exported), `tools/sbom.py`, `tools/verification/generate_report.py` (blocking `DOCTYPE`/`ENTITY`, size limits and path containment without symlinks) and `tools/oracle/generate_fixtures.py` (`TEST_ONLY_*`).
- Documented `CURVE_KEY = "ed25519 seed"` (public SLIP-0010 constant) in `Slip10Ed25519.kt` and replaced the fixed-seed test `SecureRandom` with a dedicated deterministic PRNG (`DeterministicTestRandom`).
- New adversarial tests covering R1–R7 in Kotlin/Robolectric and Rust (`AppUpdaterTest`, `ManifestAndWindowSecurityTest`, `NetworkTest`, `FindingClassificationTest`, `SendPolicyTest`, `SendPolicyPropertyTest`, `LocalSecureProviderTest` and `native/privacy-ring/src/lib.rs`).
- Documentation aligned with real metrics, a clear separation between AI-assisted reviews and an independent external audit, build provenance + automatic CycloneDX SBOM generation in CI, and an operational continuity plan.

## [5.4.0] — 2026-11-29 — internationalization in 10 languages, 100,000-sample campaign and hardening (versionCode 25)

- Full support for 10 languages (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`) with automatic detection via `LocaleList`, an instant selector and native RTL layout that keeps cryptographic data LTR.
- Deterministic campaign of 100,000 samples (fuzzing + properties) across 6 domains, with automatic generation of `final-report.json` and `verification-curve.svg`.
- Cross-validation of balance/accounts on two independent RPCs (`balanceVerified` / `accountVerified`), canonical 97-byte binding for `ShieldedAddress` (`SendPolicy.checkShielded`) and WCAG ≥ 7:1 contrast adjusted on Liquid Glass surfaces (`0xB00A0A0C`).
- Signed offline with the persistent RSA-4096 PKCS12 key (`1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`).

## [5.3.0] — 2026-11-29 — Lightning Send, fee isolation, in-app updater and persistent offline key (versionCode 24)

- **Lightning Send (quick transfer):** `2x`–`5x` priorities with a live comparison table, trusted-address registration protected by PIN + strong biometrics + mandatory 1 h interval in `lightning-policy.json` authenticated with HMAC-SHA256 (`LWLP1`) on a dual clock, and contextual biometric confirmation per transfer (or PIN with a `0.5 SOL` ceiling without biometrics).
- **Fee isolation:** traditional budget kept at `≤ 0.001 SOL` (`budgetFor`) and isolated Lightning Send budget at `≤ 0.005 SOL` (`lightningBudgetFor`).
- **Verified updater (`AppUpdater`) and persistent offline RSA-4096 key:** transition from the previous ephemeral-key model to the persistent offline RSA-4096 PKCS12 key (certificate SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`), enabling cryptographically verified *in-place* updates.
- **Liquid Glass visual fluidity:** *pull-to-refresh* and elastic spring physics on the home screen, organic reorganization of profile/settings and refined transparency.

## Lock Wallet — 2026-11-28 — security hardening and design evolution (versionCode 23)

### Security (review F-18 to F-25)
- **Confidential balance (V1 reconciliation):** expired, unconfirmed V1 transactions now reconcile correctly to `EXPIRED` with dual RPC evidence (`WireTransaction.splitV1` + `V1MessageFee.blockhash`), preventing the wallet from being permanently blocked (`BUSY`).
- **Confidential balance (spending protections):** `signPrivacyAndSubmit` now re-applies `enforcePrivacyPolicy` immediately before signing, using the immutable `prepared.publicCounterparty`.
- **Network clock and spending protections:** `NetworkManager.networkTimeMs()` fails closed when primary and secondary diverge by more than 1 h; `ChainModel` keeps a monotonic floor `lastNetworkTimeMs` to prevent backdated recording of spending/contacts by the local clock.
- **V1 fee and overflow-free arithmetic:** fixed the signed/unsigned overflow of `priorityFee >= 2^63` in `V1MessageFee` (immediate saturation at `Long.MAX_VALUE`), and rewrote the fee/rent comparisons in `ChainModel` without overflow-prone sums.
- **GIF and explorer URLs:** `GifSanitizer` restricts `NETSCAPE2.0`/`ANIMEXTS1.0` strictly to the canonical 3-byte loop sub-block; `RpcClient.getSignaturesForAddress` and `Cluster.explorerTx`/`explorerAddress` require strict Base58.
- **Security Center:** removed the residual default `"Devnet"` label.

### Interface and animations
- **Smoother motion:** recalibrated `Motion` curves (`smooth`, `digit`, `soft`, `bouncy`, `slide`, `sheet`) for more organic transitions between screens, tabs and cards, fully respecting the "Animations" option.
- **Evolved numeric odometer (`AnimatedNumber`):** digit scrolling with a globally consistent direction (value increased vs. decreased), tabular figures (`tnum`) against horizontal jitter and subtle depth (offset + fade + micro-scale), plus a smooth transition when switching units or hiding the balance.
- **Consolidated send screen (`SendSol` and `SendToken`):** integrated Liquid Glass cards for source, amount (with fluid sizing, animated real-time fiat equivalent, quick shortcuts `25%`, `50%`, `75%`, `Max` and immediate warning for ambiguous amounts or insufficient balance) and recipient (contact chips, instant validation, quick clear and 4-by-4 grouped verification with smooth expansion).

### Signing and documentation
- **Single-use, disposable key (*burn-after-signing*):** documentation (`README.md`, `SECURITY.md`, `docs/SECURITY-REVIEW.md`, `docs/RELEASE-CHECKLIST.md`) aligned with the actual ephemeral, non-repeatable signing model; README restructured into pt-BR and EN.

## Lock Wallet — 2026-11-26 — final version

### Confidential balance
- Gets its own tab, **Private**, in the bottom bar. The home screen no longer shows the feature card.
- Security review of the integration (ADR 0023):
  - the simulation now checks the change in the wallet's public balance. An operation that would withdraw more SOL than
    the reviewed amount plus the fee is refused;
  - the result prepared by the native bridge must match the request: same operation, same amount and same
    public destination;
  - the endpoint API key is masked; the UI shows only the host;
  - withdrawal back to this same wallet is now allowed ("This wallet" shortcut).

### Spending protections (optional, in Settings › Security)
- **Contacts:** up to 200 named addresses. Sending shows the contact name and offers shortcuts to them.
- **Contacts only:** SOL and token sends only to contacts or your own wallets. A new contact can only receive
  24 h after being added.
- **Daily SOL limit:** rolling 24 h window that adds up SOL sends, confidential transfers and withdrawals
  to third parties. Stake does not count. Time comes from the network (the lower of two servers), not the device clock;
  without a confirmed time, the send is refused.
- **Confirm new address:** for a never-used destination, type the last 4 characters before signing.
  On by default.
- Tightening a protection takes effect immediately. Loosening requires the PIN and takes effect only 24 h later; the pending change can be
  cancelled.
- The PIN remains mandatory for every signature.

### Security
- Touches received while another window is overlaid are discarded on the PIN, review, confidential balance and phrase screens.
- On Android 14 or newer, the window is marked as sensitive data for accessibility services that are not
  accessibility tools. Security Center lists active accessibility services that do not
  declare themselves accessibility tools.
- A copied address leaves the clipboard after 2 min, if it is still the same.
- Root detection also considers Magisk, KernelSU, APatch, `userdebug`/`eng` builds and Magisk mounts.
  It remains an informational signal.
- Dependencies no longer used were removed from Gradle hash verification.
- Fixes found by the new security tests (details in `docs/SECURITY-REVIEW.md`, F-11 to F-17):
  - blockhash validity computed with the correct block height even when a server returns the slot;
  - the daily limit can no longer be bypassed with many small sends;
  - spending protections tampered with in storage now fail closed;
  - the lookalike-address warning also detects 3+3 matching characters and case differences;
  - a tampered server response when requesting a blockhash becomes a handled network error;
  - restoring an old copy of the PIN attempt counter next to another erased one locks for 24 h;
  - multi-account reads go in batches of 10, accepted by the secondary server, and a rate-limited primary
    server gets up to three retries with increasing waits.
- Full review in `docs/SECURITY-REVIEW.md`.

### Interface
- Larger, centered balance. Tap to switch between currency and SOL; double tap to hide or show. The
  "Hide balance" option in Settings was replaced by this gesture.
- Cleaner home screen: Send, Receive, Stake and Scan QR actions in centered round buttons just below the
  balance; Security Center shortcut.
- Larger bottom bar with four tabs (Home, Stake, Private, Settings).
- Settings: the main screen is just the profile card and a short list of categories (icon, title and arrow):
  Security, Currency, Privacy, Wallets, Appearance and About. Each category opens its own screen, and each option
  appears in only one place:
  - **Security:** Security Center, PIN, biometrics, auto-lock, lock now, spending protections
    (contacts, contacts only, daily limit, confirm new address) and recovery phrase / backup;
  - **Currency:** display currency, large-number format (Compact or Full) and live quote;
  - **Privacy:** confidential balance and network server;
  - **Wallets:** wallets on the device, create and import;
  - **Appearance:** theme, animations and vibration;
  - **About:** help and app information.
  The profile shows only identity, address and accounts.
- Very large values: the balance shrinks its font to fit without clipping or wrapping and, from 1 million,
  uses compact notation (for example, R$ 1.25 bi or 1.25 mi SOL); the exact value is in the accessibility label and
  appears on a long press on the balance. On send review, the exact value is always shown below the compact value.
  The same applies to tokens, send and the Private tab. In Settings › Currency, "Full" turns off compact notation.
- Displayed values (home, tokens, Private, stake and activity) with at most two decimal places, without rounding
  up (for example, 10.41); a non-zero value below 0.01 is shown as "< 0.01". The amount typed in
  send, the review and the exact value from the long press keep all digits. Home screen balance slightly smaller.
- A single monochrome glass material ("Liquid Glass") for cards, sheets, dialogs and the bottom bar: real
  blur of the content behind (RenderEffect), specular reflection on the edge, inner border and slight depth. The contrast
  of text over glass is verified by tests (WCAG: primary text ≥ 7:1; secondary ≥ 4.5:1). For this, the
  secondary gray and the light theme's green for gains became slightly darker.
- Monochrome vector icons instead of text symbols.
- Leaner send screen, with the same checks.

### Signing
- Signed with the production key (certificate
  `3ce562ce3ac3bce9a87ab8745fb549ef8adfad692b280d13a22fdb7bd35d0b6b`). Updates in place installs signed
  with that certificate.

### Tests
- `ciCheck`: 5,590 JVM/Robolectric tests, 0 failures, 0 errors, 0 skipped; plus 4 Rust tests of the native bridge.
  Per module: app 2,767, custody/local 465, core/solana 833, core/crypto 215, data/rpc 1,302, data/price 8.
- New security and design groups (property tests and matrices): daily limit, 24 h wait, tampering
  of protections, lookalike addresses, PIN brute force and tampering, divergence in transaction decoding,
  Base58, amounts and QR, tampered backup, hostile RPC responses, batches on the secondary server, huge values,
  layout at 4 widths × 4 font scales × 2 themes, and glass contrast. Counts in `docs/SECURITY-REVIEW.md`.
- The real Mainnet test (simulation without signing or sending) is outside the hermetic suite and runs with
  `./gradlew :data:rpc:mainnetTest`.

## [5.0.13] — 2026-11-26 — (versionCode 21)

### Interface
- Monochrome glass look applied uniformly: soft specular reflection on glass surfaces,
  revised spacing and heights, and spring transitions.
- Home screen: the price change is labeled
  "SOL 24 h"; the secondary line does not repeat the amount when there is no quote ("Quote unavailable" or
  "Quote off"); a swap icon indicates the currency/SOL toggle.
- Settings reorganized into **Preferences, Wallets, Security, Privacy, Experience and Support**, with only options
  that work. New options: "Lock after inactivity" and "Animations".
- Developer text and technical jargon removed from the interface (internal notices, PIN digit count,
  internal component names). The version does not appear in the interface.
- Stake: validator initials come from the name; commission and performance on lines that do not clip; advanced mode with
  commission and staked amount in the title.
- Currencies with their own symbol (R$, $, €, ¥, £, 元, C$, A$, Fr, ₹); long labels wrap onto two lines instead of clipping.
- Simplified confidential balance sheet.
- The system Back button follows the screens' navigation.

### Profile photo
- Animated GIF accepted: up to 4 MB, 1024 px and 300 frames. Metadata and extra data are removed before saving.
- The animation pauses outside the foreground and when "Animations" is off. A single-frame GIF becomes a static image.
- No new permissions.

### Security
- Lock on inactivity (1, 2, 5 or 10 min; default 5). Never interrupts an operation in progress.
- Inspection variant with screenshots allowed only in a debug build with its own package and explicit options; the
  release always uses `FLAG_SECURE`, guaranteed by a test.
- Deleting the wallet also removes the photo.
- Workflows that generated keys and published Releases were removed; a CI without signing or publishing remains.
- Details in `docs/REVISAO-SEGURANCA-5.0.13.md`.

### Signing
- Signed with the production key (certificate
  `3ce562ce3ac3bce9a87ab8745fb549ef8adfad692b280d13a22fdb7bd35d0b6b`), the same as 5.0.0.
- Installations of 5.0.1 to 5.0.12 were signed with other keys and do not update in place: make and verify the backup,
  uninstall, and install 5.0.13.

### Tests
- New: `GifProfilePhotoTest` (6), `ReleaseScreenPolicyTest` (4), `FinalPassUiTest` (5).
- `ciCheck`: 377 JVM/Robolectric tests (1 skipped), plus 4 Rust tests of the native bridge.

## [5.0.12] — 2026-11-24 — phrase suggestions above the keyboard (versionCode 20)

- Suggestions from the official English BIP-39 list appear in a horizontal strip above the keyboard.
- A suggestion can be chosen without closing the keyboard.
- Generation and validation remain restricted to the official BIP-39 list.
- Signed with a temporary CI key (certificate `460c1341…1cadf`); does not update installations signed with other keys.

## [5.0.11] — 2026-11-23 — BIP-39 restore fix (versionCode 19)

- Confirmed and tested that generation uses exclusively the official English BIP-39 list, pinned by SHA-256 (2,048 words).
- Normalized typed phrase input: uppercase is lowercased and Unicode spaces are treated as separators, without altering invalid letters.
- Added local suggestions from the BIP-39 list starting at three letters; selecting one completes only the current word. The keyboard stays in password mode, without external suggestions.
- Added tests for the English list, prefixes, normalization, restore and the suggestion UI.

## [5.0.10] — 2026-11-23 — visual refinement and security hardening (versionCode 18)

- Removed the redundant "Session and authentication" panel from Settings; detailed explanations remain available in the help context.
- Simplified the confidential balance sheet: connection, endpoint status and visibility appear in short blocks, without long technical notes on the main screen.
- Reorganized the confidential balance with a responsive value, respect for the hide-balance option and a sync state that does not expose the internal note count.
- Operation addresses now occupy their own blocks so they wrap correctly, including in the review before authorization.
- Wallet profile adjusted for long names, local-storage indication and photo preview with actions aligned side by side.
- **Token-2022:** mint data reads used in the extension policy require identical responses from two independent RPCs; unavailability or divergence blocks the signing decision (fail-closed).
- **Default Ring:** the candidate session is registered before the asynchronous calls; locking or leaving the screen invalidates the opening in progress and prevents a confidential session from remaining active.
- **Profile images:** the input validates supported image formats before decoding and rejects malformed or excessive data.
- Kept the monochrome Glass visual identity and the existing wallet, privacy and authentication flows.
- **Verification:** Rust native bridge tests, Android module tests and app unit tests passed; the release build, signing and manifest were also verified on GitHub Actions.
- **Migration:** this version uses a new Android signing key and does not directly update an installation signed with the previous key (5.0.9). Export and verify the wallet recovery before uninstalling the previous version.

## [5.0.9] — 2026-11-23 — UX, session and local profile review (versionCode 17)

- Main balance toggle between the configured fiat currency and the mathematical equivalent in SOL, without changing the actual amount of SOL or tokens.
- Persisted balance-unit preference; conversion not shown when the quote is not usable.
- Balance hiding applied to the total, tokens, staking and amounts shown on detail and send-source screens.
- Session ended immediately on leaving the foreground; on return, the wallet requires new authentication by biometrics when the policy is valid or by PIN when the policy requires it.
- "Lock now" remains a distinct emergency lock: it writes the PIN-only policy until the next correct PIN, without confusing this action with normally leaving the app.
- Per-wallet photo through the Android image picker, with preview, replacement, removal and private local storage excluded from backup.
- Reorganized settings, refined lock screen and visual guidance for switching the balance between fiat currency and SOL.
- New tests for conversion, lifecycle and image processing; automated validation to be confirmed by this PR's workflow.


Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versioning: SemVer.

## [5.0.8] — 2026-11-23 — visual refinement and Default Ring entry on the home screen (versionCode 16)

- `versionName` remains `Final`. `versionCode` 16.
- **Tests:** 1 new test (`privacyEntryOnHomeOpensTheConfigSheet`) — the home screen card opens the configuration sheet when the endpoint is missing, and the old blocks are gone; versionCode test updated to 16; full app module suite green (110 tests).
- No changes to security, cryptography, key generation/storage/derivation, transactions, signing or Solana integration; no new dependencies; no flow removed.
- New signing certificate. Does not install over v5.0.7 or earlier versions. Make a verified backup before uninstalling.
- The private key and password are not included in the repository or the Release.

## [5.0.7] — 2026-11-23 — dedicated Default Ring endpoint and hardening (versionCode 15)

- `versionName` remains `Final`. `versionCode` 15.
- **Default Ring (dedicated Helius endpoint — fix):** confidential balance operations now use their own Helius endpoint, configured in Settings → Confidential balance — a new field, validated before saving (HTTPS, Helius host with api-key and the Mainnet Genesis Hash checked on the endpoint itself) and separate from the regular network server. Previously, the flow used the app's main RPC: with no dedicated field, the user was directed to turn the regular RPC into a Helius endpoint (mixing regular and private traffic under the same API key) or got a generic error without knowing where to configure it. Behavior is now fail-closed: without a configured endpoint, the Default Ring entry blocks with clear instructions; `/v1/spr` traffic (indexer and prover) never falls back to the regular public RPC; saving or removing the endpoint ends any active confidential session.
- **Default Ring (migration):** users who already used a Helius RPC as the main server have the URL migrated automatically (once) to the dedicated field on first read; nothing changes for the rest of the app.
- **Default Ring (native bridge messages):** Rust bridge errors now point to the configuration location ("Settings → Confidential balance") instead of mentioning the "main RPC".
- **UI:** the "Confidential balance" sheet in Settings, previously unreachable (never opened by the app), becomes the center of the feature again: endpoint status, configuration field with test and save, removal, flow explanation and direct entry to the Default Ring.
- **Tests:** 9 new tests (`SprEndpointTest`) cover endpoint validation, fail-closed blocking without an endpoint, removal, legacy migration and URL format; the full app module suite is green (versionCode test updated to 15).
- New signing certificate. Does not install over v5.0.6 or earlier versions. Make a verified backup before uninstalling.
- The private key and password are not included in the repository or the Release.

## [5.0.6] — 2026-11-23 — security fixes from the double audit (versionCode 14)

- `versionName` remains `Final`. `versionCode` 14, so Android accepts the update when the certificate is the same.
- **Restore (IME):** the screen for typing the recovery phrase, private key and Recovery Package password now warns when the active keyboard is not the device manufacturer's — a third-party keyboard receives every key typed, including secrets. The warning suggests switching to the original keyboard or using the Paste button; it does not block the flow.
- **Default Ring (local fee):** the fee shown and capped in the confidential operation now considers the ceiling computed from the bytes of the V1 message itself (base cost + priority declared in the header), never only the RPC response. An unreadable budget or one above the limit blocks preparation (`V1MessageFee`, fail-closed). A dishonest RPC cannot under-report the cost.
- **Default Ring (review):** the confidential transfer review shows the recipient's Shielded address exactly as typed, in addition to the derived public address — the only way for the user to check the destination against what they pasted.
- **Rust supply chain:** native builds (Gradle and CI) now require `--locked`, complementing the versioned `Cargo.lock` and the exact pins in Cargo.toml; the build never re-resolves dependencies.
- **CI:** fixed the push trigger of the Privacy Rings integration workflow (`branches: [main]` was corrupted as `ain]`, which prevented the native integration test on direct commits to main).
- **Evaluated and deliberately not changed in this version:** RPC TLS pinning (protects against the extremely rare scenario of a compromised system CA, but a badly pinned certificate rotation would leave the app without network for everyone — the current gate remains: verified genesis, local byte analysis and dual simulation) and automatic migration of legacy `PIN_ONLY` vaults (the risk of a buggy re-seal losing access to real funds outweighs the gain against an attacker who already has root; the persistent warning on home and in Security Center remains).
- New signing certificate. Does not install over v5.0.5 or earlier versions. Make a verified backup before uninstalling.
- The private key and password are not included in the repository or the Release.

## [5.0.5] — 2026-11-22 — release (versionCode 13)

- `versionName` remains `Final`. `versionCode` 13, so Android accepts the update when the certificate is the same.
- **Confidential balance (Default Ring, Solana Privacy Rings):** deposit from the public balance, confidential SOL transfer and withdrawal back to the public balance. The asset and amount of the private transfer are hidden. Source and destination addresses remain public — amount confidentiality, not address anonymity. Deposits and withdrawals are also public. SOL only, Mainnet and an HTTPS Helius endpoint with an API key. SPL and Token-2022 are not supported.
- **Security:** derivation of the viewing and nullifier keys stays in local custody and requires the PIN; the seed and private key do not cross the native bridge. The final signature remains in custody, with a second PIN, and sending goes through the coordinator (simulation, fee and blockhash). The journal does not record the amount, decimals or mint of this operation. Failure of the RPC, indexer, TEE proof or simulation blocks signing; there is no fallback to a public send.
- **Build:** the native bridge is now built from the crate directory; the Solana crates are pinned to the SDK `42de575` versions (the newer resolver broke the graph), and the prepared revision accepts the mutable context required by the session.
- New signing certificate. Does not install over v5.0.4 or earlier versions. Make a verified backup before uninstalling.
- The private key and password are not included in the repository or the Release.

## [5.0.4] — 2026-11-21 — release (versionCode 12)

- `versionName` remains `Final`. `versionCode` 12, so Android accepts the update when the certificate is the same.
- Build fix: the private setter of `UnlockedWallet.header` was moved out of the constructor parameter list (Kotlin does not accept `private set` there) into the class body. The setter remains private.
- New signing certificate. Does not install over v5.0.3 or versions 5.0.1/5.0.2. Make a verified backup before uninstalling.
- The private key and password are not included in the repository or the Release.

## [5.0.3] — 2026-11-21 — security hardening (versionCode 11)

- Includes the security fixes made on `main` after 5.0.2.
- New temporary certificate (`dcc94672…1507`); does not install over 5.0.1/5.0.2.

## [5.0.2] — 2026-11-20 — versioned release (versionCode 10)

- Preparation of the versioned release; same certificate as 5.0.1 (`ed4c0025…8c13`).

## [5.0.1] — 2026-11-20 — security fixes

- **Android Keystore:** treats `UnrecoverableKeyException` as unavailability, not as proof of a missing alias; avoids quarantining wallets because of an ambiguous failure.
- **Persistence:** requests a best-effort directory sync after an atomic rename.
- Includes a regression test for the observed-account limit.

- **Signing:** new certificate (`ed4c0025…8c13`). Does not update over 5.0.0; requires a verified backup and reinstall.

## [5.0.0] — 2026-11-19 — final version "Lock Wallet" (Mainnet — real funds; no external audit)

Final version. The app is named only **Lock Wallet** and **does not show a version number** on any screen (internally
versionName 5.0.0, versionCode 5). Updates 4.0.0 in place (same package, same signing key). Invariants
kept: no blind signing, analyzer + simulation, FLAG_SECURE, no logs/telemetry/backend, Token-2022
denied by default, native stake only, wrong PIN never wipes, Mainnet only.

### Stake: ordered by safety and return (ADR 0022, addendum)
- Ordered recommended block: **safest first**, then **highest estimated return** — effective on-chain commission
  (the larger of % and bps) and performance over the last 3 epochs = reward per staked SOL (the `epochCredits` field records
  lamports since Alpenglow) against the stake-weighted network median. MEV is not included (no on-chain data).
- Each row shows commission, performance (%), active stake and the return index; a new "?" sheet explains the order.
- Unsafe validators (down, superminority, commission raised) remain hidden/blocked — safety always wins.

### Balance including staked SOL
- The central balance sums **free SOL + all your stake accounts** (activating, active, deactivating, withdrawable).
- "Available / Staked" detail and, when the network answers consistently, the **last epoch reward**
  (`getInflationReward`). Accumulated rewards are not shown (cannot be computed reliably).
- Wallet change uses the total; **"Send max" uses only Available**.

### Biometrics against coercion (ADR 0021, addendum)
- Configurable time without PIN **1/4/24/72 h, default 24 h** (previously fixed at 72 h); increasing it requires the PIN.
- **"Lock now"** in Settings: locks and requires the PIN on the next unlock.

### Security (final round) — see `docs/SECURITY-REPORT.md`
- **Medium — missing boot counter** (some manufacturers): biometrics could come back after a reboot without the PIN. Now
  unknown counter ⇒ PIN.
- **Medium — sentinel row u64::MAX** in `epochCredits` (present in the real Mainnet response, for a delinquent validator)
  made the strict read reject the entire validator list. The sentinel row is now ignored.
- **Low — Alpenglow unit**: `epochCredits` started recording lamports (grows with stake); performance
  is now per staked SOL, and epochs ≤ 1064 are ignored.
- **Low — race when switching wallet/network**: a late response for the previous wallet was written to the current one. A
  generation counter discards stale responses.
- **Low — overflow with a huge amount** in the balance + fee check (the network would reject it; nothing was lost). Check by
  subtraction and a 10⁹ SOL ceiling.
- **Low — "1.000" read as 1 SOL**: an amount with a thousands dot is now rejected as ambiguous.
- New device-case tests: disk that fails to write when counting a PIN attempt, clock going backwards, 320 dp screen
  with 200% font, no version in the interface; strict reading of `epochCredits`/bps.
- Report renamed to `docs/SECURITY-REPORT.md`.

### Publication
- README in pt-BR and English, `SECURITY.md` updated, git history scanned (no secrets/keystore).

### Revisions published as 5.0.0 (versionCode 6 and 7)
- **Delete wallet** (Settings → wallet): confirmation by typing DELETE, "?" help, and mandatory PIN (never fingerprint alone). Removes only that wallet's encrypted key and data; the registry entry is removed first (atomic write) and the envelope is overwritten and deleted. If it was the active wallet, another is selected; if it was the last, the app returns to the start. PIN counters untouched.
- Threat model T-09 aligned with the actual behavior.

## [4.0.0] — 2026-11-19 (Mainnet — real funds; no external audit)

Updates 3.0.0 in place (same package `com.lockwallet.app`, same signing key, versionCode 4). Nothing changes in the
vault, PIN, biometrics or preferences. Security invariants kept unchanged.

### Stake: recommended validators (ADR 0022)
- "New stake" opens with a **block of 6 recommended validators** (Shinobi Systems, Solana Compass, Chainflow,
  Overclock, Stakeconomy, Nansen), chosen by objective criteria (history ≥ 2 years, no delinquency, commission
  ≤ 5%, outside the superminority, known operator, different datacenters) and checked on chain via `getVoteAccounts`.
- Commission, active stake and state **live** (re-read every 60 s and again on review, off the main thread):
  down/absent ⇒ removed from the block with a notice; commission raised ⇒ marked and blocked; in the superminority ⇒ "concentrated".
- **Advanced**: full list, search and paste of a vote address, with a strong warning; a choice outside the block gets a warning on
  review. Native stake only. Explanations in three new "?" sheets.

### Security (4.0 round)
- **Low — contradictory RPC response in the curated block:** the same vote account repeated (one delinquent, another
  healthy) could be read as healthy. Now duplicate/swapped identity/impossible commission ⇒ hidden.
- **Low — overflow in the concentration calculation** with absurd stakes from a hostile RPC: floating-point calculation.
- Security report in plain language: `docs/RELATORIO-SEGURANCA-v3.md` (now `docs/SECURITY-REPORT.md`).

### Design 4.0 ("real glass")
- Thinner, more transparent glass: panels 6% (previously 8%), sheets/menus ~78% (previously 92–94%) over **blurred**
  content (background blur 28 dp, previously 22 dp); sharper light edges to keep the outline; lighter veils;
  slightly stronger ambient glow so the glass has something to show. Without RenderEffect, sheets return to ~94%.
- Legibility locked by test (`GlassContrastTest`): text ≥ 15:1 on panels, ≥ 7:1 on sheets even with the opposite color
  behind; secondary text ≥ 4.5:1; everything in pure gray (monochrome identity). Light theme secondary gray
  darker (#636368).
- Motion: rows of the recommended block enter in a cascade (only in the drawing phase), selection with animated ring/background and
  a spring check, "online" dot breathing, "Advanced" opens/closes with a size spring + fade; no network or computation on the
  main thread.
- Validators' active stake with a thousands separator (previously leaked decimal places).

## [3.0.0] — 2026-11-19 (Mainnet — real funds; no external audit)

Updates 2.0.0 in place (same package `com.lockwallet.app`, same signing key, versionCode 3). Vault,
wallets, PIN and preferences are kept without format migration; biometrics arrives disabled.

### Security (aggressive review)
- **Medium — a biometric session could read the phrase/export (only the UI prevented it):** custody now refuses
  `words()`, `exportLwrp()`, `toPending()` and `pinVerification()` from a session opened by biometrics (`AUTH_REQUIRED`).
- **Medium — editable biometric policy state:** the state file (72 h window, boot) was checked only
  by an unkeyed hash; editing it and recomputing the hash would extend the window. Now HMAC-SHA256 with a Keystore key
  (non-exportable); forged file ⇒ biometrics disabled, PIN keeps working.
- **Low — broken RNG:** BIP-39 entropy generation refuses constant output (fails closed).
- **Low (UX with loss risk) — generated LWRP password cut off on screen:** the 8-word password was drawn on a
  single line and ran off the screen on common phones; the user could write down an incomplete password and lose the backup. Now
  an adaptive numbered grid (1 column at 320 dp / large font), text that shrinks to fit; layout tests
  at 320 dp × 1.3 and 2.0 font, and proof that the words shown are exactly the password used.
- Reviewed with no new findings: seed generation (SecureRandom, checksum, 12/24 words, SLIP-0010), PIN brute force,
  lock bypass, exported components/intents, hostile RPC/quotes, malformed transactions,
  clipboard, screenshots/overlays, backup/extraction, debugging/hooking, file tampering, rollback.

### New
- **Unlock with fingerprint** (ADR 0021): RSA key in the Keystore only with strong biometrics per use + CryptoObject;
  PIN after reboot, every 72 h, after a wrong PIN and if the device biometrics change; phrase/export/new
  accounts always with the PIN. Also confirms signatures.
- **10 currencies**: USD, EUR, JPY, GBP, CNY, BRL, CAD, AUD, CHF, INR (Coinbase `exchange-rates` in one call; Kraken
  as fallback for USD/EUR/GBP/CAD/AUD), per-currency plausibility validation, "stale/unavailable" states.

### Fixes
- **Balance change**: now the change of what you hold (value-weighted); zero balance ⇒ no change (previously showed the
  SOL price change even without SOL).
- Smaller, easier PIN keypad (54 dp keys, max width 280 dp), optional fingerprint key.
- Explanatory text moved off the screens: everything went into the "?" sheets.

### Branding and launch
- The app name is only **Lock Wallet** (the old label still said "(Devnet)"); a test ensures the exact label and no
  visible text with "devnet/testnet".
- New icon: monochrome padlock with a frosted glass body (vertical highlight, light edge, soft shadow, cut-out
  keyhole), adaptive icon (background + foreground + monochrome layer for Android 13+ themed icons), round
  version; tested with several masks and sizes.
- Launch: Android 12+ splash with the system background (light/dark) and the padlock, held for at least 450 ms (no
  "flicker") and a smooth exit (the padlock rises slightly and fades, the screen dissolves into the app).

### Design ("gourmet" pass)
- **Layered glass**: translucent fill + soft highlight at the top + frosted "wool" grain (96×96 texture generated
  once) + light edge (bright at the top, fading at the bottom); used on cards, rows, buttons, chips, drawer, bar and sheets.
- **Real blur** (RenderEffect) of the background under sheets and the drawer; without RenderEffect, a denser veil.
- **Equally polished black and white themes**, switched with a 420 ms fade (all colors interpolated).
- **Motion**: spring/easing tokens (Emphasized), screen transitions with parallax and slight scale, lock with a
  gentle zoom, sheets that rise with scale and can be dragged to close (with nested scrolling, a stretchy handle, haptic
  tick when passing the threshold), pill bar with an "elastic" indicator, icons that bounce, glass theme labels, shimmer with a soft band and pause, buttons with glow and highlight on touch, switch with a "squish".
- **Adaptive**: bar and menu fit at 320 dp; 16 dp margins on narrow screens; compact titles with large font;
  tab/shortcut/segment labels shrink instead of clipping; large balance adjusts to the width.
- **Haptics**: soft on opening a sheet, tick when arming the close, confirmation when turning a switch on.
- Animated numbers (spring odometer) on balance, change, lists and stake.

## [2.0.0] — 2026-11-19 (Mainnet — real funds; no external audit)

Installs as a **new app** (`com.lockwallet.app`, versionCode 2). 1.0.0 (test network only) is not migrated.

### Security (aggressive review; all fixed)
- **Medium/high — false expiry ⇒ double payment:** a hostile primary RPC could declare the transaction expired and the
  user would resend. EXPIRED now requires `isBlockhashValid=false` from the primary **and** confirmation from the secondary
  (unknown signature, height > lastValidBlockHeight, invalid blockhash); otherwise it stays "unknown".
- **Medium:** crash when the simulation returned extra accounts; no priority fee (transactions did not land);
  sending only to the primary (now to all); fallback ignored `RPC_ERROR`; no wait on rate limit (429);
  unexpected exception in an operation crashed the app (now a friendly message); navigation state could draw wallet
  screens while the app was locked (hard lock gate).
- **Medium/low:** a pasted phrase stayed on the clipboard (now cleared on paste).
- **Low:** JSON-RPC `id` not checked; RPC could underestimate the fee (now max(local, RPC)); faucet URL accepted
  in "open link" (only explorer.solana.com now).
- **Security design:** sheets/notices drawn in the app's own window (dialogs/popups are separate windows that do not
  inherit FLAG_SECURE or the overlay filter).

### Mainnet
- Mainnet only; Devnet/Testnet/faucet/airdrop removed (CI rule `TEST_CLUSTER`).
- Default RPC `api.mainnet-beta.solana.com` + secondary `solana-rpc.publicnode.com`; custom HTTPS RPC with
  verified genesis and "Restore default".
- Automatic compute budget (limit from simulation; p75 of `getRecentPrioritizationFees`, 20,000–2,000,000 µlamports/CU,
  ceiling 0.001 SOL) on SOL sends, tokens (with ATA creation) and stake.
- SOL 24 h change (Coinbase stats), quote refreshed every 6 s.

### Design 2.0
- Phantom-style home: animated central balance, green/red change, Send/Deposit, asset list, shimmer.
- Pill bar; side menu; shared transitions and springs.
- Uniswap-style onboarding (orbit, choice cards, paste phrase, biometrics with "Skip" and confirmation).
- Grouped settings; two monochrome themes (black glass / light); optional haptic vibration; hide balance.
- "?" icon at ~60 points of doubt with "What is it / What is it for / Example" and a help index; jargon-free text;
  amounts in Brazilian format (decimal comma).
- Token logos are not downloaded (tracking/phishing); monochrome initials.

### Known limits
- **No external audit; not tested on a physical device with real funds in this environment.** Start with small amounts.
- The RPC can lie about balance, rent and simulation; with a custom RPC without a secondary, expiry depends on it alone.
- Token-2022 ATA rent estimated; the keyboard may learn text (we use a password keyboard); phrase in a `TextField`.
- No notifications (would require a backend). No swap/buy.
- Other 1.0.0 limits (QR reads only the address, heuristic root signals) remain.

## [1.0.0] — 2026-11-19 (first release; Devnet/Testnet only, no audit)

### Added
- **Phases A–C:** modular structure (`:core`, `:custody`, `:data`, `:app`), sha256 dependency verification,
  wallet creation/restore (BIP-39), local vault Argon2id + AES-GCM + Android Keystore, PIN + biometrics,
  locking and attempt limiter (never wipes), verified LWRP export, Security Center,
  monochrome interface, public SOL price (Coinbase/Kraken), receive QR.
- **Phase D:** strict RPC client, network manager (Devnet/Testnet; mainnet locked), allowlist
  analyzer, transaction coordinator (simulation, fee, expiry, journal), SOL send, airdrop, activity.
- **Phase E:** SPL Token and Token-2022 (extensions denied by default), on-chain token list with metadata
  marked as unverified, send with ATA creation, closing of empty accounts.
- **Phase F:** native staking (create+delegate, deactivate, withdraw, split, merge, epochs and rewards).
- Debugger and hooking signals in Security Center.
- QR reading for the send address (CameraX + local ZXing, camera permission requested only on use).
- **Phase I:** fuzz/property tests on the parsers (message/transaction, token/stake accounts, LWRP, envelope,
  registry, limiter); review of R8 rules; dependency re-verification; CycloneDX SBOM; SECURITY.md,
  threat model, release checklist.

### Known limits
- QR reads only the address (Solana Pay amount, memo and transaction requests are ignored/refused).
- The Devnet RPC airdrop often fails (limit/410); use https://faucet.solana.com.
- Root/debugger/hooking signals are heuristic and informational only.
