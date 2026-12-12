# ADR 0026 — Optional encrypted cloud backup (Secure Cloud Recovery)

- Status: accepted and shipped (opt-in; Google Drive and GitHub). Proposed in 5.XV; the checks that are still
  outstanding are listed under "Remaining validation".
- Date: 2026-12-11
- Baseline: `daa9c795dfad87ff2312568aeb694942f10b0015` (5.XIV)
- Related: ADR 0004 (LWRP), 0007 (no backend/telemetry), 0012 (memory), 0013 (supply chain),
  0014 (platform), 0024 (LWLE v2), 0025 (sealed data)

## Context
Today the only way to recover a wallet on another device is the recovery phrase or a Recovery Package (LWRP)
saved manually through the Storage Access Framework. Losing both the device and the manual copy means losing the funds.
The goal is to offer an **optional** copy of the same encrypted package in the user's own cloud account, without
creating a parallel custody system, without a backend of our own and with an operating cost of zero.

Actual state found in the code (Phase 0):
- Export: `UnlockedWallet.exportLwrp(password)` (only in a PIN-opened session) builds `LwrpPayload` (BIP-39 entropy
  + profile + index + pubkey, or a 64-byte keypair) and calls `LwrpCipher.seal`, which verifies the pubkey before encrypting,
  writes LWRP v2 (`STRONG_V2`: Argon2id v0x13, 65,536 KiB, t=3, p=1, 256-bit key, 128-bit salt, 96-bit
  nonce, AES-256-GCM with a 128-bit tag, AAD = the 46 header bytes) and wipes the plaintext in `finally`.
- Import: `LocalSecureProvider.openRecoveryPackage` → `LwrpCipher.open` validates the exact size, magic, version,
  KDF id and the version/profile pair **before** Argon2id, decrypts, parses strictly and re-derives the pubkey. The
  result is a `PendingMaterial` in memory; nothing is persisted until the normal name + PIN + `seal` flow, which
  refuses a duplicate wallet (`DUPLICATE_WALLET`).
- Post-export verification: `RecoveryDocumentIo.exportAndVerify` writes, reads back (bounded to 174 B), compares and reopens.
- Metadata leak through size: the file is exactly 126/130/134/138/142 B (12/15/18/21/24-word
  phrase) or 174 B (imported key). Anyone who sees the file knows the material type and the phrase length. This already applied
  to the manual copy and now also applies to the provider.

## Decision

### 1. Same format: LWRP v2, nothing new
- The cloud receives **only** LWRP v2 bytes produced by `:custody:local` (`exportCloudBackup`). There is no new format,
  no hand-rolled cryptography and no different KDF. The local LWLE v2 envelope is **never** uploaded.
- Restoring from the cloud accepts only LWRP v2 (`openCloudRecovery`): a v1 file in a cloud folder indicates a downgrade or tampering
  and is refused before any KDF. There is no silent KDF downgrade.
- The package password is independent of the PIN, the cloud account password, the device credential, biometrics and the
  Keystore. It is never stored; the derived key exists only inside `LwrpCipher`.

### 2. Password policy for cloud copies
A package in the cloud can be downloaded by whoever controls the account (or by the provider itself). The only barrier is the password
under Argon2id. Therefore, for cloud copies only:
- Recommended default: the existing 8-word generator (88 bits), recognized as `GENERATED` only in its exact format.
- A custom password passes only if the conservative estimate (`BackupPasswordPolicy`, 100% local, over a `CharArray`) reaches
  80 bits. Refused: digits only (PIN format, any length), fewer than 8 distinct characters, a repeated
  block and predictable combinations (sequences, keyboard patterns, dates, common words, dictionary words).
- The estimate is heuristic (an approximate lower bound), not a proof of entropy. Manual SAF export keeps the current rule
  (20–256 bytes) to avoid regressions.

### 3. Isolation: the `:data:backup` module
- Pure JVM, **with no project dependencies at all**. It handles only opaque bytes (`EncryptedBackupBlob`, which refuses anything
  that does not have the shape of a validly sized LWRP v2, including LWLE and text), random names (`lwb-<128 bits>.bin`,
  without wallet name, address or date), minimal metadata, a token kept only in memory (`AccessToken`: redacted
  `toString`, wiped on `close`, no refresh token), downloads bounded to 174 B, bounded listing, a local rate
  limiter, bounded exponential back-off with jitter and modeling of 401/403/404/429/5xx.
- `verifyModuleBoundaries`: `:data:backup` may not depend on `:custody:local`, `:core:crypto`, `:core:solana`,
  `:data:rpc`, `:data:price` or `:app` **in any configuration** (not even tests); `:app` still has no `:core:crypto`.
- `verifyForbiddenApis` in `data/backup`: no log/print, no Android, no `Float/Double`, no import of
  `com.lockwallet.custody`/`com.lockwallet.core`, no `WebView`, no `"http:` literal.

### 4. Upload protocol (immutable per operation)
1. create a **new** object (never overwrite; the last good backup survives any failure);
2. download it back (bounded) and compare byte for byte;
3. `:custody:local` decrypts the re-read copy with the password and compares the pubkey (`verifyCloudBackup`);
4. only with `VERIFIED` may the app, at the user's request, remove older copies. A verification failure removes the new copy
   (best effort) and keeps the old ones.

### 5. Providers (all zero-cost, no backend)
| Provider | Scope | Where it lives | Sign-in | Notes |
|---|---|---|---|---|
| Google Drive (recommended) | `https://www.googleapis.com/auth/drive.appdata` (non-sensitive) | `appDataFolder`, hidden from the user and other apps | system account picker + `AuthorizationClient` | access token ≠ ID token; photo from the account profile |
| Microsoft OneDrive (not shipped) | `Files.ReadWrite.AppFolder`, `User.Read` (no `offline_access`) | `approot` (app folder) | external browser / Custom Tabs, code + PKCE S256, public client without a secret | photo via Graph `/me/photo` |
| GitHub (not recommended) | `gist` | **secret** Gist | Device Flow in the external browser (no client secret) | mandatory notice before sign-in |

- There is **never** a provider username/password field in the app and **never** a WebView. The return to the app happens through a verified
  redirect (Google/Microsoft) or through Device Flow polling (GitHub).
- **GitHub — trade-offs.** GitHub's web flow requires a `client_secret` at the token endpoint even with PKCE; in a
  distributed app that secret is not confidential, so the Device Flow, which needs no secret, was chosen. The `repo` scope
  would grant read/write on **every** private repository and was rejected. The `gist` scope grants read/write on
  all of the user's gists (there is no narrower OAuth scope). A secret Gist is not listed, but it is **not
  private**: anyone with the URL can download the encrypted file. A GitHub App with `Contents` permission on a single private
  repository would be narrower, but it requires creating the repository and installing the app; it remains a future alternative. For that reason
  GitHub requires a simple notice before sign-in and is never recommended.
- **Apple — excluded.** Sign in with Apple on Android requires the Apple Developer Program (US$ 99/year), and iCloud Drive has no
  public storage API for Android. It violates the zero-cost requirement.

### 6. Zero cost and quotas
- Google: a project on the Standard Tier, which **never** generates charges. Since 2026-11-24 it is not possible to request more quota without the
  Scaled Tier; from 2027-04-01 the default quotas apply to every project and the Scaled Tier starts
  charging. Decision: **never** link a billing account or join the Scaled Tier. If the project's shared quota
  runs out, calls return 429/403 limit errors and the app shows “try again later”; manual export keeps
  working. Each backup costs only a few requests (create, download, list).
- Microsoft: app registration and Graph at no cost for this use. **Pending verification:** the current requirements to
  register an app from a personal account (tenant/subscription) without a card.
- GitHub: OAuth App and Gists API at no cost, subject to per-user request limits.
- No Firebase, Cloud Functions/Run, remote database, analytics or intermediary service.

### 7. Profile photo
Shown only in the backup area so the user can recognize the account. The URL and image stay in memory while the screen is
open; they are never written to disk, logs or package metadata.

## Rejected alternatives
Automatic/scheduled backup; uploading the LWLE; a new format; a package password derived from the PIN or the account; a WebView for
sign-in; the `drive` or `drive.file` scopes; `repo` on GitHub; a token-exchange backend; Firebase; Apple.

## Consequences
- The package now exists outside the device, under third-party control, and the safety of the funds depends on the strength of the
  password. The documentation no longer says that no material leaves the device; it now says that seeds and keys never leave
  in plaintext and that the user may voluntarily export an encrypted package.
- New network surface (Phase 3) and a possible dependency on Google Play services for Google Drive only (to be evaluated under
  ADR 0013; the app remains functional without it).

## Residual risks (stated)
- A weak password chosen despite the policy: an offline attack remains possible.
- The file size reveals the material type (12/15/18/21/24 words or an imported key).
- Rollback: whoever controls the account can delete the newest backup or put back an older valid one; the app cannot
  prove which one is the most recent (provider timestamps are not trustworthy). An old package still opens with the old password.
- Availability: a deleted account, a de-authorized app (on Google, removing the app deletes the `appDataFolder`), an exhausted quota
  or a provider outage make the copy inaccessible. The phrase and manual export remain the primary path.
- A secret Gist is accessible by URL; the `gist` scope is broad.
- Provider-side metadata: the time, IP address and existence of an app file are visible to the provider.

## Shipped scope
The released app offers opt-in, client-side encrypted backup to Google Drive (`appDataFolder`) and GitHub (secret Gist).
Microsoft OneDrive is not part of the shipped provider set: its adapter remains in the code, is offered only when a
OneDrive client ID is configured at build time, and is not shown on the welcome screen. Nothing is uploaded unless the
user connects a provider.

## Remaining validation
Automated suites (unit, Robolectric and deterministic fuzz/property campaigns) cover the format, password policy,
provider responses and OAuth return parsing. Restoring on a second physical device across providers and an independent
third-party security review are still outstanding; until then the residual risks above apply in full and the recovery
phrase or a manual LWRP export remains the primary recovery path.

## Verification (Phases 0–2)
`BackupPasswordPolicyTest` (core:crypto), `CloudBackupTransportTest` (data:backup), `CloudRecoveryTest`
(custody:local, including the check of the size constants between `:data:backup` and `:core:crypto`) and the
`verifyModuleBoundaries`/`verifyForbiddenApis` guards, also tested with deliberate violations.
