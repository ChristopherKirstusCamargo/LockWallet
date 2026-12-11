# Optional cloud backup: free OAuth setup for maintainers

This guide is for anyone building their own Lock Wallet APK who wants the optional encrypted cloud backup ([ADR 0026](adr/0026-backup-em-nuvem-opcional.md)) to work. Every registration below is free (R$ 0,00 / US$ 0.00). None of them needs a server, and none of them produces a secret that goes into the APK.

If you skip this guide, nothing breaks: an APK built without client IDs shows each provider as "not available in this version yet" and never starts a sign-in. Backups to a local file keep working exactly as before.

Client IDs are public identifiers, not secrets. The build accepts only `[A-Za-z0-9._-]{0,100}` and fails on anything else.

## Microsoft OneDrive (recommended)

1. Sign in to the [Microsoft Entra admin center](https://entra.microsoft.com/) with any Microsoft account and open **App registrations → New registration**. This is free and needs no Azure subscription.
2. **Supported account types:** *Accounts in any organizational directory and personal Microsoft accounts*. The app uses the `common` authority.
3. **Redirect URI:** platform *Public client/native (mobile & desktop)*, value `lockwallet://oauth/onedrive`.
4. Do **not** create a client secret or a certificate. The app uses Authorization Code with PKCE S256 and `state`, in the external browser.
5. Under **API permissions**, add the delegated Microsoft Graph permissions `Files.ReadWrite.AppFolder` and `User.Read`.
   - `Files.ReadWrite.AppFolder` limits access to the app's own folder.
   - `User.Read` is used only for the account name and photo.
   - `offline_access` is **not** requested on purpose. No refresh token is issued, and the short-lived access token stays in memory only.
6. Copy the **Application (client) ID** and build with:
   ```bash
   ./gradlew :app:assembleRelease -Plockwallet.onedriveClientId=<application-client-id>
   ```

## GitHub secret Gist (not recommended)

1. Go to **GitHub → Settings → Developer settings → OAuth Apps → New OAuth App**. This is free.
2. Use any homepage URL (for example, the repository URL). The callback URL is required by the form but is not used by Device Flow.
3. Enable **Device Flow** in the app settings. Do **not** generate a client secret; the app never uses one.
4. The app requests only the `gist` scope. That scope covers all of the user's gists, because GitHub offers nothing narrower. A secret Gist is also unlisted, not private: anyone with its URL can read it. This is why the app shows a warning before any GitHub sign-in.
5. Build with:
   ```bash
   ./gradlew :app:assembleRelease -Plockwallet.githubClientId=<client-id>
   ```

## Google Drive (recommended)

Google Drive uses the native Android authorization from Google Play services (`AuthorizationClient`): the system account picker and consent sheet open over the app, with no browser and no embedded web view. The app requests the single scope `https://www.googleapis.com/auth/drive.appdata` (`appDataFolder`, a hidden folder only this app can see). It never requests offline access, an ID token or a server auth code, and the short-lived access token stays in memory only.

`play-services-auth` also merges an exported `RevocationBoundService` for the legacy Google Sign-In API, which the app does not use. The app manifest removes it with a reviewed `tools:node="remove"` override, so the release manifest check still sees the launcher activity as the only exported component and no extra permissions. Every Play services artifact is pinned by SHA-256 in `gradle/verification-metadata.xml`.

Free setup:

1. Create a project in the [Google Cloud console](https://console.cloud.google.com/) and stay on the free **Standard Tier**. **Never link a Cloud Billing account to this project.** Without billing, nothing can be charged.
2. Enable the **Google Drive API**.
3. Configure the OAuth consent screen (**External**) with the single scope `https://www.googleapis.com/auth/drive.appdata`. While the app is in testing mode, add your own Google account under **Test users**.
4. Create an **Android** OAuth client with the package name `com.lockwallet.app` and the **SHA-1** fingerprint of the certificate that signs your APK (release and debug keys are different clients). You can read it with `apksigner verify --print-certs LockWallet.apk`.
5. Build with:
   ```bash
   ./gradlew :app:assembleRelease -Plockwallet.googleClientId=<android-client-id>
   ```
   Google identifies the app by package name + signing certificate, so the client ID is not sent by the app. The build property only marks a build whose Android client was registered: without it, Google Drive is shown as not available instead of offering a sign-in that cannot succeed. The same `[A-Za-z0-9._-]{0,100}` validation applies.
6. Quotas: under Google's Workspace API changes announced for the Standard Tier, projects keep the default free quota and cannot request more. Per the announcement, requests for additional quota closed on 2026-11-24 and the limits are enforced from **2027-04-01**. A personal wallet backup uses a handful of requests per backup, far below those limits. Check the current Google documentation before relying on any specific number.

## Continue with a cloud account (first screen)

Below **Create a wallet** and **Add an existing wallet**, the first screen shows one pill with the Google and GitHub marks. After signing in, the account decides the path:

- **A Lock Wallet backup exists in the account:** the restore opens directly. The backup password decrypts the package on the device, the recovered address is shown for confirmation, then the wallet is named and protected with the device PIN and biometrics.
- **No backup in the account:** a new 12-word wallet is generated on the device. The user chooses the backup password (8 generated words by default, or an own password that passes the same strength policy), names the wallet and creates the PIN. Only after the wallet is sealed in the local vault is the encrypted package uploaded, read back and checked byte for byte. The recovery phrase stays available in **Settings → Security**.

Locking the app or leaving it at any step drops the access token, the pending package and the unsealed wallet. Providers without a client ID in the build are explained with a short message instead of starting a sign-in.

## Apple iCloud: excluded

iCloud is out of scope (ADR 0026). Registering for it requires the paid Apple Developer Program (US$ 99/year), and there is no free, native iCloud storage API for Android apps. Both conflict with the zero-cost, no-backend requirement.

## Checklist after building

- Install the APK, open **Settings → Security → Encrypted backup → Cloud** and confirm that the configured providers are selectable and the others say "not available".
- Run a backup and a restore on a test wallet with a small balance before trusting it with real funds.
- Keep the recovery phrase on paper anyway. The cloud copy is an extra, not a replacement.
