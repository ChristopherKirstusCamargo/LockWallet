package com.lockwallet.data.backup

/** Code the user types on github.com/login/device. Not a secret on its own (useless without the device code). */
class DeviceCode internal constructor(
    internal val deviceCode: String,
    val userCode: String,
    val expiresAtMs: Long,
    val intervalMs: Long,
) {
    /** Always GitHub's own page; a server-supplied URL is never opened. */
    val verificationUrl: String get() = GitHubDeviceFlow.VERIFICATION_URL
    override fun toString() = "DeviceCode(REDACTED)"
}

sealed class DevicePoll {
    object Pending : DevicePoll()
    class SlowDown(val intervalMs: Long) : DevicePoll()
    class Authorized(val token: AccessToken) : DevicePoll()
}

/**
 * OAuth 2.0 Device Authorization Grant on GitHub: no client secret, no redirect, no embedded browser view. The app shows the
 * user code and opens [VERIFICATION_URL] in the external browser; it then polls at the server interval until the
 * code expires (bounded by [MAX_LIFETIME_MS]).
 */
class GitHubDeviceFlow internal constructor(
    private val clientId: String,
    private val http: SecureHttp,
    private val base: String,
) {
    constructor(clientId: String) : this(clientId, SecureHttp(OriginPolicy.https(setOf("github.com"))), "https://github.com")

    init { if (!isConfiguredClientId(clientId)) throw OAuthException(OAuthError.NOT_CONFIGURED) }

    private val headers = listOf("Accept" to "application/json", "Content-Type" to "application/x-www-form-urlencoded", "User-Agent" to "LockWallet")

    private fun post(path: String, body: ByteArray): Map<String, Any?> {
        val r = try { http.execute("POST", "$base$path", headers = headers, body = body, maxBody = SecureHttp.JSON_MAX) }
        catch (_: CloudBackupException) { throw OAuthException(OAuthError.NETWORK) }
        if (r.status !in 200..299) throw OAuthException(if (r.status in 400..499) OAuthError.DENIED else OAuthError.NETWORK)
        return try { J.obj(r.body) } catch (_: CloudBackupException) { throw OAuthException(OAuthError.PROTOCOL) }
    }

    fun start(nowMs: Long = System.currentTimeMillis()): DeviceCode {
        val m = post("/login/device/code", J.form("client_id" to clientId, "scope" to CloudProviders.GITHUB_GIST.scopes.joinToString(" ")))
        val device = J.str(m, "device_code") ?: throw OAuthException(OAuthError.PROTOCOL)
        val user = J.str(m, "user_code")?.takeIf { USER_CODE.matches(it) } ?: throw OAuthException(OAuthError.PROTOCOL)
        val expires = ((J.long(m, "expires_in") ?: 900L) * 1000).coerceIn(60_000L, MAX_LIFETIME_MS)
        val interval = ((J.long(m, "interval") ?: 5L) * 1000).coerceIn(5_000L, 60_000L)
        return DeviceCode(device, user, nowMs + expires, interval)
    }

    fun poll(code: DeviceCode, nowMs: Long = System.currentTimeMillis()): DevicePoll {
        if (nowMs >= code.expiresAtMs) throw OAuthException(OAuthError.EXPIRED)
        val m = post("/login/oauth/access_token", J.form(
            "client_id" to clientId, "device_code" to code.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
        ))
        J.str(m, "access_token")?.let { t ->
            val scopes = J.str(m, "scope")?.split(',', ' ')?.filter { it.isNotBlank() }.orEmpty()
            if (scopes.any { it != "gist" }) throw OAuthException(OAuthError.PROTOCOL) // never accept a wider grant
            // GitHub OAuth tokens do not expire by themselves; the app keeps it in memory for at most one hour.
            return DevicePoll.Authorized(AccessToken(t.toCharArray(), nowMs + IN_APP_TOKEN_LIFETIME_MS))
        }
        return when (J.str(m, "error")) {
            "authorization_pending" -> DevicePoll.Pending
            "slow_down" -> DevicePoll.SlowDown(((J.long(m, "interval") ?: 10L) * 1000).coerceIn(5_000L, 60_000L))
            "expired_token" -> throw OAuthException(OAuthError.EXPIRED)
            "access_denied" -> throw OAuthException(OAuthError.DENIED)
            else -> throw OAuthException(OAuthError.PROTOCOL)
        }
    }

    companion object {
        const val VERIFICATION_URL = "https://github.com/login/device"
        const val MAX_LIFETIME_MS = 15 * 60_000L
        const val IN_APP_TOKEN_LIFETIME_MS = 60 * 60_000L
        private val USER_CODE = Regex("""^[A-Z0-9]{4}-[A-Z0-9]{4}$""")
    }
}

/** Fetches a public avatar over HTTPS from known avatar hosts only, bounded to 256 KiB, never cached. */
class AvatarFetcher internal constructor(private val http: SecureHttp) {
    constructor() : this(SecureHttp(OriginPolicy.https(setOf("avatars.githubusercontent.com"), setOf(".googleusercontent.com"))))

    /** Returns the bytes, or null on any failure (offline, too large, wrong host). */
    fun fetch(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        return try {
            val r = http.execute("GET", url, maxBody = SecureHttp.AVATAR_MAX)
            if (r.status == 200 && r.body.isNotEmpty()) r.body else null
        } catch (_: CloudBackupException) {
            null
        }
    }
}
