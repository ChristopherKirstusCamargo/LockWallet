package com.lockwallet.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lockwallet.app.ui.CS
import com.lockwallet.custody.local.UnlockedWallet
import com.lockwallet.custody.local.exportCloudBackup
import com.lockwallet.custody.local.openCloudRecovery
import com.lockwallet.custody.local.verifyCloudBackup
import com.lockwallet.data.backup.AccessToken
import com.lockwallet.data.backup.AvatarFetcher
import com.lockwallet.data.backup.CloudAccount
import com.lockwallet.data.backup.CloudBackupCoordinator
import com.lockwallet.data.backup.CloudBackupError
import com.lockwallet.data.backup.CloudBackupException
import com.lockwallet.data.backup.CloudBackupStorage
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.backup.CloudUploadState
import com.lockwallet.data.backup.DeviceCode
import com.lockwallet.data.backup.DevicePoll
import com.lockwallet.data.backup.EncryptedBackupBlob
import com.lockwallet.data.backup.GitHubDeviceFlow
import com.lockwallet.data.backup.GitHubGistBackupStorage
import com.lockwallet.data.backup.GoogleDriveBackupStorage
import com.lockwallet.data.backup.MicrosoftOAuth
import com.lockwallet.data.backup.OAuthError
import com.lockwallet.data.backup.OAuthException
import com.lockwallet.data.backup.OneDriveBackupStorage
import com.lockwallet.data.backup.PkceSession
import com.lockwallet.data.backup.RemoteBackup
import com.lockwallet.data.backup.isConfiguredClientId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** UI states of the optional cloud backup (ADR 0026). */
enum class CloudState { DISCONNECTED, AUTHORIZING, CONNECTED, WORKING, VERIFIED, FAILED }

/**
 * Outcome of the native Google authorization (Play services AuthorizationClient), installed by MainActivity.
 * [Token] carries the short-lived access token characters; the receiver takes ownership and wipes them.
 */
sealed interface GoogleAuthResult {
    class Token(val chars: CharArray) : GoogleAuthResult { override fun toString() = "Token(REDACTED)" }
    /** The user closed the account picker or the consent screen. */
    data object Cancelled : GoogleAuthResult
    /** Google Play services is missing, outdated or disabled on this device. */
    data object Unavailable : GoogleAuthResult
    data object Failed : GoogleAuthResult
}

/**
 * Session-only cloud backup state. The access token, the PKCE session and the account/photo live in memory and
 * are dropped on [disconnect], on lock and when the app process dies. Nothing here is persisted.
 */
/**
 * Where a wallet's cloud backup lives: one provider and (when the provider reports one) one account. Stored per
 * wallet in local preferences; [keyHash] is a SHA-256 of the provider's account id, never the id, a token or a password.
 */
data class CloudBinding(val provider: CloudProviderId, val keyHash: String?, val label: String?) {
    fun encode(): String = listOf(provider.name, keyHash.orEmpty(), label.orEmpty().replace("\n", " ").take(64)).joinToString("\n")

    /** True if [account] (provider + id) is the bound one. An unknown id on either side falls back to the provider. */
    fun matches(provider: CloudProviderId, accountKey: String?): Boolean {
        if (provider != this.provider) return false
        val bound = keyHash ?: return true
        val k = accountKey ?: return false
        return hashKey(k) == bound
    }

    companion object {
        fun of(account: CloudAccount): CloudBinding = CloudBinding(account.provider, account.accountKey?.let { hashKey(it) }, account.displayName)
        fun hashKey(k: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(k.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        fun decode(raw: String?): CloudBinding? {
            val parts = raw?.split("\n") ?: return null
            if (parts.size != 3) return null
            val p = CloudProviderId.entries.firstOrNull { it.name == parts[0] } ?: return null
            return CloudBinding(p, parts[1].takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }, parts[2].ifEmpty { null })
        }
    }
}

class CloudBackupFlow(
    private val c: AppController,
    internal var onedriveClientId: String,
    internal var githubClientId: String,
    internal var googleClientId: String = "",
) {
    var provider by mutableStateOf<CloudProviderId?>(null); private set
    var state by mutableStateOf(CloudState.DISCONNECTED); private set
    var account by mutableStateOf<CloudAccount?>(null); private set
    var avatar by mutableStateOf<ByteArray?>(null); private set
    var backups by mutableStateOf<List<RemoteBackup>>(emptyList()); private set
    var deviceCode by mutableStateOf<DeviceCode?>(null); private set
    var message by mutableStateOf<String?>(null)
    /** Pending GitHub confirmation (the risk sheet must be accepted before any GitHub sign-in starts). */
    var githubWarning by mutableStateOf(false)

    /**
     * Set by the welcome screen's cloud pill: once signed in, the account's backups decide the path (restore when one
     * exists, otherwise create a new wallet with an automatic encrypted backup). Cleared by [disconnect].
     */
    var autoDetect by mutableStateOf(false); private set
    /** Package sealed during cloud onboarding, uploaded once the new wallet is in the local vault. */
    private var pendingUpload: com.lockwallet.custody.local.CloudBackupPackage? = null
    /** Test seam: the transport per provider. Production always uses the real HTTPS adapters. */
    internal var storageFactory: (CloudProviderId) -> CloudBackupStorage = { p ->
        when (p) {
            CloudProviderId.GOOGLE_DRIVE -> GoogleDriveBackupStorage()
            CloudProviderId.MICROSOFT_ONEDRIVE -> OneDriveBackupStorage()
            CloudProviderId.GITHUB_GIST -> GitHubGistBackupStorage()
        }
    }

    private var token: AccessToken? = null
    private var pkce: PkceSession? = null
    private var poller: Job? = null
    /**
     * Bumped by [disconnect] (and so by every new [connect], lock and going home). A sign-in result that arrives
     * for an older epoch is wiped instead of adopted: a token must never outlive a lock nor reach another provider.
     */
    internal var epoch = 0L
        private set

    /** Set by the settings backup screen: the link of the wallet being backed up (null = not linked yet). */
    var binding by mutableStateOf<CloudBinding?>(null)

    /** Providers ever offered in the app. OneDrive is not offered anywhere. */
    fun userProviders(): List<CloudProviderId> = USER_PROVIDERS.filter { p -> binding?.let { it.provider == p } ?: true }

    fun available(p: CloudProviderId): Boolean = when (p) {
        // Native Play services authorization; Google matches the app by package + signing certificate, the client id
        // only marks a build whose Android OAuth client was registered (blank = not offered).
        CloudProviderId.GOOGLE_DRIVE -> isConfiguredClientId(googleClientId)
        CloudProviderId.MICROSOFT_ONEDRIVE -> isConfiguredClientId(onedriveClientId)
        CloudProviderId.GITHUB_GIST -> isConfiguredClientId(githubClientId)
    }

    private fun storage(): CloudBackupStorage = storageFactory(provider ?: throw CloudBackupException(CloudBackupError.UNAUTHORIZED))

    /** Starts sign-in. GitHub requires [githubWarning] to have been accepted by the caller first. */
    fun connect(p: CloudProviderId, githubAccepted: Boolean = false, auto: Boolean = false) {
        if (!available(p)) { message = CS.NOT_CONFIGURED; return }
        if (p == CloudProviderId.GITHUB_GIST && !githubAccepted) { githubWarning = true; return }
        disconnect()
        provider = p; state = CloudState.AUTHORIZING; message = null; autoDetect = auto
        when (p) {
            CloudProviderId.MICROSOFT_ONEDRIVE -> {
                val s = PkceSession.create().also { pkce = it }
                c.openCloudSignIn(MicrosoftOAuth(onedriveClientId, REDIRECT_ONEDRIVE).authorizeUrl(s))
            }
            CloudProviderId.GITHUB_GIST -> { githubWarning = false; startGitHub() }
            CloudProviderId.GOOGLE_DRIVE -> startGoogle()
        }
    }

    /** Native account picker / consent sheet from Google Play services; the result stays in memory only. */
    private fun startGoogle() {
        val run = c.googleAuthorizer ?: run { fail(CS.NOT_CONFIGURED); return }
        poller?.cancel()
        val e = epoch
        poller = c.scope.launch {
            when (val r = run()) {
                is GoogleAuthResult.Token -> {
                    val t = try {
                        AccessToken(r.chars, System.currentTimeMillis() + GOOGLE_TOKEN_LIFETIME_MS)
                    } catch (_: IllegalArgumentException) {
                        null
                    } finally {
                        r.chars.fill('\u0000')
                    }
                    if (t == null) { if (e == epoch) fail(CS.ERR_AUTH) } else onToken(t, e)
                }
                GoogleAuthResult.Cancelled -> if (e == epoch) disconnect()
                GoogleAuthResult.Unavailable -> if (e == epoch) fail(CS.GOOGLE_UNAVAILABLE)
                GoogleAuthResult.Failed -> if (e == epoch) fail(CS.ERR_AUTH)
            }
        }
    }

    private fun startGitHub() {
        poller?.cancel()
        val e = epoch
        poller = c.scope.launch {
            try {
                val flow = GitHubDeviceFlow(githubClientId)
                val code = c.io { flow.start() }
                deviceCode = code
                c.openCloudSignIn(code.verificationUrl)
                var interval = code.intervalMs
                while (true) {
                    delay(interval)
                    when (val r = c.io { flow.poll(code) }) {
                        DevicePoll.Pending -> Unit
                        is DevicePoll.SlowDown -> interval = r.intervalMs
                        is DevicePoll.Authorized -> { deviceCode = null; onToken(r.token, e); return@launch }
                    }
                }
            } catch (e: OAuthException) {
                deviceCode = null; fail(oauthMessage(e.error))
            }
        }
    }

    /** Handles `lockwallet://oauth/onedrive?...`. Ignored unless a sign-in with a matching state is pending. */
    fun onRedirect(uri: String) {
        val s = pkce ?: return
        if (provider != CloudProviderId.MICROSOFT_ONEDRIVE || state != CloudState.AUTHORIZING) return
        pkce = null
        val e = epoch
        c.scope.launch {
            try {
                val ms = MicrosoftOAuth(onedriveClientId, REDIRECT_ONEDRIVE)
                val code = ms.codeFromRedirect(uri, s)
                onToken(c.io { ms.exchange(code, s) }, e)
            } catch (e: OAuthException) {
                fail(oauthMessage(e.error))
            }
        }
    }

    /** Adopts [t] only if the sign-in that produced it ([started]) is still the current one; otherwise wipes it. */
    internal suspend fun onToken(t: AccessToken, started: Long) {
        if (started != epoch || state != CloudState.AUTHORIZING) { t.close(); return }
        token?.close(); token = t
        try {
            val st = storage()
            val acct = c.io { st.account(t) }
            if (started != epoch) return // disconnected meanwhile: disconnect() already wiped the token
            val bound = binding
            if (bound != null && !bound.matches(acct.provider, acct.accountKey)) {
                disconnect(); message = CS.BOUND_MISMATCH; return
            }
            account = acct
            val photo = acct.avatarBytes() ?: c.io { AvatarFetcher().fetch(acct.avatarUrl) }
            if (started != epoch) return
            avatar = photo
            val listed = c.io { st.list(t) }
            if (started != epoch) return
            backups = listed
            state = CloudState.CONNECTED
            if (autoDetect) c.onCloudAutoDetected(listed)
        } catch (e: CloudBackupException) {
            if (started == epoch) fail(errorMessage(e.error))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (started == epoch) fail(CS.FAILED)
        }
    }

    fun cancelAuthorization() {
        poller?.cancel()
        poller = null
        deviceCode = null
        pkce = null
        if (state == CloudState.AUTHORIZING) disconnect()
    }

    /** Seals [session] with [password] (ownership taken and wiped), uploads a new object and verifies it. */
    fun backup(session: UnlockedWallet, password: CharArray) {
        val t = token ?: run { password.fill('\u0000'); fail(CS.ERR_AUTH); return }
        val acct = account
        val bound = c.prefs.cloudBinding(session.info.id)
        if (acct == null || (bound != null && !bound.matches(acct.provider, acct.accountKey))) { password.fill('\u0000'); fail(CS.BOUND_MISMATCH); return }
        state = CloudState.WORKING; message = null
        c.scope.launch {
            try {
                val pkg = c.io { session.exportCloudBackup(password) }
                val coordinator = CloudBackupCoordinator(storage())
                val r = c.io {
                    coordinator.uploadAndVerify(t, EncryptedBackupBlob.of(pkg.bytes())) { back ->
                        c.provider.verifyCloudBackup(back, password, pkg.address)
                    }
                }
                if (r.state == CloudUploadState.VERIFIED) {
                    if (bound == null) c.prefs.setCloudBinding(session.info.id, CloudBinding.of(acct)).also { binding = CloudBinding.of(acct) }
                    state = CloudState.VERIFIED; message = CS.VERIFIED
                    backups = runCatching { c.io { storage().list(t) } }.getOrDefault(backups)
                } else fail(r.error?.let { errorMessage(it) } ?: CS.FAILED)
            } catch (e: com.lockwallet.custody.local.CloudBackupPasswordException) {
                state = CloudState.CONNECTED; message = CS.PW_WEAK
            } catch (e: CloudBackupException) {
                fail(errorMessage(e.error))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(CS.FAILED)
            } finally {
                password.fill('\u0000')
            }
        }
    }

    /** Downloads [b] (bounded), opens it in custody and hands the in-memory result to the restore draft. */
    fun restore(b: RemoteBackup, password: CharArray) = c.launchOp {
        val t = token ?: run { password.fill('\u0000'); message = CS.ERR_AUTH; return@launchOp }
        val draftAtStart = c.draft
        try {
            val blob = try { c.io { CloudBackupCoordinator(storage()).download(t, b) } } catch (e: CloudBackupException) {
                message = errorMessage(e.error); return@launchOp
            }
            c.acceptCloudRecovery(c.io { c.provider.openCloudRecovery(blob.bytes(), password) }, draftAtStart)
        } finally {
            password.fill('\u0000')
        }
    }

    /** Downloads [b] again and checks it opens with [password] and belongs to [expected]. Wipes the password. */
    fun verify(b: RemoteBackup, password: CharArray, expected: com.lockwallet.core.solana.SolanaPublicKey) {
        val t = token ?: run { password.fill('\u0000'); return }
        state = CloudState.WORKING; message = null
        c.scope.launch {
            try {
                val blob = c.io { CloudBackupCoordinator(storage()).download(t, b) }
                val ok = c.io { c.provider.verifyCloudBackup(blob.bytes(), password, expected) }
                state = if (ok) CloudState.VERIFIED else CloudState.FAILED
                val acct = account
                if (ok && acct != null) c.wallets.firstOrNull { it.address == expected }?.let { w ->
                    if (c.prefs.cloudBinding(w.id) == null) c.prefs.setCloudBinding(w.id, CloudBinding.of(acct))
                }
                message = if (ok) CS.VERIFY_OK else CS.VERIFY_BAD
            } catch (e: CloudBackupException) {
                fail(errorMessage(e.error))
            } finally {
                password.fill('\u0000')
            }
        }
    }

    /** True while a cloud-onboarding package waits for (or retries) its upload. */
    val hasPendingUpload: Boolean get() = pendingUpload != null

    /** Keeps the package sealed during cloud onboarding until the new wallet is in the vault. */
    internal fun holdForUpload(pkg: com.lockwallet.custody.local.CloudBackupPackage) { pendingUpload = pkg }

    /**
     * Uploads the package sealed during cloud onboarding and verifies the copy read back is byte-identical to it.
     * The package itself was opened with the password in custody before the password was wiped, so byte equality
     * proves the cloud copy opens too. A result arriving after a lock or disconnect is dropped.
     */
    fun uploadPending(walletId: String? = null) {
        val pkg = pendingUpload ?: return
        val acct = account
        val t = token ?: run { fail(CS.ERR_AUTH); return }
        val e = epoch
        state = CloudState.WORKING; message = null
        c.scope.launch {
            try {
                val expected = pkg.bytes()
                val r = c.io {
                    CloudBackupCoordinator(storage()).uploadAndVerify(t, EncryptedBackupBlob.of(pkg.bytes())) { back ->
                        java.security.MessageDigest.isEqual(back, expected)
                    }
                }
                expected.fill(0)
                if (e != epoch) return@launch
                if (r.state == CloudUploadState.VERIFIED) {
                    pendingUpload = null
                    if (walletId != null && acct != null) c.prefs.setCloudBinding(walletId, CloudBinding.of(acct))
                    state = CloudState.VERIFIED; message = CS.VERIFIED
                } else fail(r.error?.let { errorMessage(it) } ?: CS.FAILED)
            } catch (ex: CloudBackupException) {
                if (e == epoch) fail(errorMessage(ex.error))
            } catch (ex: kotlinx.coroutines.CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (e == epoch) fail(CS.FAILED)
            }
        }
    }

    fun delete(b: RemoteBackup) {
        val t = token ?: return
        c.scope.launch {
            try {
                c.io { storage().delete(t, b) }
                backups = backups.filter { it.remoteId != b.remoteId }
            } catch (e: CloudBackupException) {
                message = errorMessage(e.error)
            }
        }
    }

    fun refresh() {
        val t = token ?: return
        c.scope.launch { try { backups = c.io { storage().list(t) } } catch (e: CloudBackupException) { message = errorMessage(e.error) } }
    }

    /** Drops the token, account, photo and any pending sign-in (memory only; nothing to erase on disk). */
    fun disconnect() {
        epoch++
        poller?.cancel(); poller = null
        token?.close(); token = null
        pkce = null; deviceCode = null
        account = null; avatar = null; backups = emptyList()
        autoDetect = false; pendingUpload = null; githubWarning = false
        provider = null; state = CloudState.DISCONNECTED
    }

    private fun fail(msg: String) {
        state = CloudState.FAILED
        message = msg
    }

    companion object {
        const val REDIRECT_ONEDRIVE = "lockwallet://oauth/onedrive"
        /** The only providers shown to the user (backup, restore and the welcome pill). */
        val USER_PROVIDERS = listOf(CloudProviderId.GOOGLE_DRIVE, CloudProviderId.GITHUB_GIST)
        /** Google access tokens last about an hour; the in-app copy is treated as expired well before that. */
        const val GOOGLE_TOKEN_LIFETIME_MS = 50L * 60_000L

        fun errorMessage(e: CloudBackupError): String = when (e) {
            CloudBackupError.UNAUTHORIZED, CloudBackupError.FORBIDDEN -> CS.ERR_AUTH
            CloudBackupError.RATE_LIMITED, CloudBackupError.SERVER, CloudBackupError.LOCAL_RATE_LIMIT -> CS.ERR_BUSY
            CloudBackupError.NETWORK -> CS.ERR_NET
            CloudBackupError.QUOTA_EXCEEDED -> CS.ERR_QUOTA
            CloudBackupError.NOT_FOUND, CloudBackupError.TOO_LARGE, CloudBackupError.INVALID_PACKAGE -> CS.ERR_FILE
            CloudBackupError.VERIFICATION_FAILED, CloudBackupError.CANCELLED, CloudBackupError.PROTOCOL -> CS.FAILED
        }

        fun oauthMessage(e: OAuthError): String = when (e) {
            OAuthError.NOT_CONFIGURED -> CS.NOT_CONFIGURED
            OAuthError.NETWORK -> CS.ERR_NET
            else -> CS.ERR_AUTH
        }
    }
}
