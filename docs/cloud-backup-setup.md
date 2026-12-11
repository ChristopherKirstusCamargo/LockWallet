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

## Google Drive (transport ready, sign-in pending)

The `:data:backup` Google Drive adapter (`appDataFolder`, a hidden folder only this app can see) is implemented and tested against a local HTTP server. The native Android sign-in through Google Play services is **not wired in this version**. That library adds an exported `RevocationBoundService` to the merged manifest, which the release manifest check rejects. Adding it cleanly needs a reviewed `tools:node="remove"` override and pinned checksums in `gradle/verification-metadata.xml`. Until that is done, Google Drive appears in the app as not yet available.

When it is wired, the free setup will be:

1. Create a project in the [Google Cloud console](https://console.cloud.google.com/) and stay on the free **Standard Tier**. **Never link a Cloud Billing account to this project.** Without billing, nothing can be charged.
2. Enable the **Google Drive API**.
3. Configure the OAuth consent screen with the single scope `https://www.googleapis.com/auth/drive.appdata`.
4. Create an **Android** OAuth client with the package name `com.lockwallet.app` and the SHA-256 fingerprint of the certificate that signs your APK (release and debug keys are different clients).
5. Quotas: under Google's Workspace API changes announced for the Standard Tier, projects keep the default free quota and cannot request more. Per the announcement, requests for additional quota closed on 2026-11-24 and the limits are enforced from **2027-04-01**. A personal wallet backup uses a handful of requests per backup, far below those limits. Check the current Google documentation before relying on any specific number.

## Apple iCloud: excluded

iCloud is out of scope (ADR 0026). Registering for it requires the paid Apple Developer Program (US$ 99/year), and there is no free, native iCloud storage API for Android apps. Both conflict with the zero-cost, no-backend requirement.

## Checklist after building

- Install the APK, open **Settings → Security → Encrypted backup → Cloud** and confirm that the configured providers are selectable and the others say "not available".
- Run a backup and a restore on a test wallet with a small balance before trusting it with real funds.
- Keep the recovery phrase on paper anyway. The cloud copy is an extra, not a replacement.
