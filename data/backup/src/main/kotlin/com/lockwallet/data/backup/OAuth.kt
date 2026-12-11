package com.lockwallet.data.backup

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** OAuth 2.0 PKCE (RFC 7636, S256 only) plus an anti-CSRF `state`. Held in memory for one sign-in attempt. */
class PkceSession private constructor(val verifier: String, val challenge: String, val state: String) {
    override fun toString() = "PkceSession(REDACTED)"

    /** Constant-time comparison of the returned state. */
    fun stateMatches(returned: String?): Boolean =
        returned != null && MessageDigest.isEqual(returned.toByteArray(Charsets.US_ASCII), state.toByteArray(Charsets.US_ASCII))

    companion object {
        private val b64 = Base64.getUrlEncoder().withoutPadding()

        fun create(random: SecureRandom = SecureRandom()): PkceSession {
            val v = b64.encodeToString(ByteArray(32).also(random::nextBytes)) // 43 chars
            val c = b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(v.toByteArray(Charsets.US_ASCII)))
            val s = b64.encodeToString(ByteArray(16).also(random::nextBytes))
            return PkceSession(v, c, s)
        }
    }
}

/** Why a sign-in did not produce a token. Provider error descriptions are never surfaced or kept. */
enum class OAuthError { NOT_CONFIGURED, CANCELLED, STATE_MISMATCH, DENIED, EXPIRED, NETWORK, PROTOCOL }

class OAuthException(val error: OAuthError) : Exception("oauth: $error")

private val clientIdPattern = Regex("""^[A-Za-z0-9._-]{8,100}$""")

/** Client ids are public identifiers (no secrets). Blank means the external registration is still pending. */
fun isConfiguredClientId(id: String?): Boolean = id != null && clientIdPattern.matches(id)

/**
 * Microsoft identity platform, authorization code + PKCE, public client (no secret). The authorize URL is
 * opened in the external browser; the redirect returns to the app.
 */
class MicrosoftOAuth internal constructor(
    private val clientId: String,
    private val redirectUri: String,
    private val http: SecureHttp,
    private val authority: String,
) {
    constructor(clientId: String, redirectUri: String) :
        this(clientId, redirectUri, SecureHttp(OriginPolicy.https(setOf("login.microsoftonline.com"))), "https://login.microsoftonline.com/common")

    init { if (!isConfiguredClientId(clientId)) throw OAuthException(OAuthError.NOT_CONFIGURED) }

    private val scope = CloudProviders.MICROSOFT_ONEDRIVE.scopes.joinToString(" ")

    fun authorizeUrl(p: PkceSession): String = "$authority/oauth2/v2.0/authorize?" + listOf(
        "client_id" to clientId, "response_type" to "code", "redirect_uri" to redirectUri, "response_mode" to "query",
        "scope" to scope, "code_challenge" to p.challenge, "code_challenge_method" to "S256", "state" to p.state,
        "prompt" to "select_account",
    ).joinToString("&") { (k, v) -> J.enc(k) + "=" + J.enc(v) }

    /** Validates the redirect (exact redirect URI prefix, state) and returns the authorization code. */
    fun codeFromRedirect(redirect: String, p: PkceSession): String {
        val u = try { URI(redirect) } catch (_: Exception) { throw OAuthException(OAuthError.PROTOCOL) }
        val base = try { URI(redirectUri) } catch (_: Exception) { throw OAuthException(OAuthError.PROTOCOL) }
        if (u.scheme != base.scheme || u.host != base.host || (u.path ?: "") != (base.path ?: "")) throw OAuthException(OAuthError.PROTOCOL)
        val q = query(u.rawQuery)
        if (!p.stateMatches(q["state"])) throw OAuthException(OAuthError.STATE_MISMATCH)
        q["error"]?.let { throw OAuthException(if (it == "access_denied") OAuthError.DENIED else OAuthError.PROTOCOL) }
        return q["code"]?.takeIf { it.isNotEmpty() && it.length < 4096 } ?: throw OAuthException(OAuthError.PROTOCOL)
    }

    fun exchange(code: String, p: PkceSession, nowMs: Long = System.currentTimeMillis()): AccessToken {
        val r = try {
            http.execute(
                "POST", "$authority/oauth2/v2.0/token",
                headers = listOf("Content-Type" to "application/x-www-form-urlencoded"),
                body = J.form("client_id" to clientId, "grant_type" to "authorization_code", "code" to code,
                    "redirect_uri" to redirectUri, "code_verifier" to p.verifier, "scope" to scope),
                maxBody = SecureHttp.JSON_MAX,
            )
        } catch (_: CloudBackupException) { throw OAuthException(OAuthError.NETWORK) }
        if (r.status !in 200..299) throw OAuthException(if (r.status in 400..499) OAuthError.DENIED else OAuthError.NETWORK)
        val m = try { J.obj(r.body) } catch (_: CloudBackupException) { throw OAuthException(OAuthError.PROTOCOL) }
        val token = J.str(m, "access_token") ?: throw OAuthException(OAuthError.PROTOCOL)
        val expires = (J.long(m, "expires_in") ?: 3600L).coerceIn(60L, 7200L)
        return AccessToken(token.toCharArray(), nowMs + expires * 1000)
    }
}

internal fun query(raw: String?): Map<String, String> {
    if (raw.isNullOrEmpty()) return emptyMap()
    val out = HashMap<String, String>()
    for (part in raw.split('&')) {
        val i = part.indexOf('=')
        if (i <= 0) continue
        val k = java.net.URLDecoder.decode(part.substring(0, i), "UTF-8")
        if (k in out) throw OAuthException(OAuthError.PROTOCOL) // duplicated parameters are refused
        out[k] = java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
    }
    return out
}
