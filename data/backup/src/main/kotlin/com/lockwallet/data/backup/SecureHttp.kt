package com.lockwallet.data.backup

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Which URLs a client may contact. Production policies are HTTPS-only on an explicit host allowlist. */
class OriginPolicy private constructor(
    private val hosts: Set<String>,
    private val hostSuffixes: Set<String>,
    private val loopbackPortForTests: Int?,
) {
    /** Throws [CloudBackupException] (PROTOCOL) unless [url] is allowed. Never contacts anything. */
    fun check(url: String): URI {
        val u = try { URI(url) } catch (_: Exception) { throw CloudBackupException(CloudBackupError.PROTOCOL) }
        val host = u.host?.lowercase() ?: throw CloudBackupException(CloudBackupError.PROTOCOL)
        if (u.rawUserInfo != null || u.rawFragment != null) throw CloudBackupException(CloudBackupError.PROTOCOL)
        if (loopbackPortForTests != null) {
            if (u.scheme == "http" && host == "127.0.0.1" && u.port == loopbackPortForTests) return u
            throw CloudBackupException(CloudBackupError.PROTOCOL)
        }
        if (u.scheme != "https" || (u.port != -1 && u.port != 443)) throw CloudBackupException(CloudBackupError.PROTOCOL)
        if (host !in hosts && hostSuffixes.none { host.endsWith(it) && host.length > it.length }) {
            throw CloudBackupException(CloudBackupError.PROTOCOL)
        }
        return u
    }

    companion object {
        fun https(hosts: Set<String>, suffixes: Set<String> = emptySet()): OriginPolicy {
            require(hosts.isNotEmpty() || suffixes.isNotEmpty())
            require(suffixes.all { it.startsWith(".") && it.count { c -> c == '.' } >= 2 })
            return OriginPolicy(hosts.map { it.lowercase() }.toSet(), suffixes.map { it.lowercase() }.toSet(), null)
        }

        /** Test-only: plain HTTP to 127.0.0.1:[port] and nothing else. */
        internal fun loopbackForTests(port: Int) = OriginPolicy(emptySet(), emptySet(), port)
    }
}

class HttpResponse(val status: Int, private val headerMap: Map<String, String>, val body: ByteArray) {
    fun header(name: String): String? = headerMap[name.lowercase()]
}

/**
 * Minimal HTTPS client over [HttpURLConnection] (no third-party dependency). Redirects are never followed
 * automatically, caches are off, bodies are bounded, and exceptions never contain URLs, headers, bodies or tokens.
 * Note: `HttpURLConnection` requires the bearer token as a String header value for the duration of the call
 * (ADR 0012 residual risk); it is never stored.
 */
class SecureHttp(
    private val policy: OriginPolicy,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) {
    fun execute(
        method: String,
        url: String,
        token: AccessToken? = null,
        headers: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        maxBody: Int,
    ): HttpResponse {
        require(method in setOf("GET", "POST", "PUT", "DELETE", "PATCH"))
        val uri = policy.check(url)
        if (token != null && !token.isUsable(System.currentTimeMillis())) {
            throw CloudBackupException(CloudBackupError.UNAUTHORIZED)
        }
        val c = try { uri.toURL().openConnection() as HttpURLConnection } catch (_: Exception) {
            throw CloudBackupException(CloudBackupError.NETWORK)
        }
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.requestMethod = method
            c.setRequestProperty("Accept-Encoding", "identity")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            token?.withChars { c.setRequestProperty("Authorization", "Bearer " + String(it)) }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            } else if (method == "POST" || method == "PUT" || method == "PATCH") {
                c.doOutput = true
                c.setFixedLengthStreamingMode(0)
                c.outputStream.close()
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val limit = if (status >= 400) ERROR_BODY_MAX else maxBody
            val declared = c.getHeaderField("Content-Length")?.toLongOrNull()
            if (status < 400 && declared != null && declared > maxBody) throw CloudBackupException(CloudBackupError.TOO_LARGE, status)
            val bytes = stream?.use {
                try { BoundedRead.read(it, limit) } catch (e: CloudBackupException) {
                    if (status >= 400) ByteArray(0) else throw e
                }
            } ?: ByteArray(0)
            val h = HashMap<String, String>()
            c.headerFields.forEach { (k, v) -> if (k != null && v.isNotEmpty()) h[k.lowercase()] = v.first() }
            return HttpResponse(status, h, bytes)
        } catch (e: CloudBackupException) {
            throw e
        } catch (_: IOException) {
            throw CloudBackupException(CloudBackupError.NETWORK)
        } catch (_: Exception) {
            throw CloudBackupException(CloudBackupError.PROTOCOL)
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val ERROR_BODY_MAX = 16 * 1024
        const val JSON_MAX = 64 * 1024
        const val AVATAR_MAX = 256 * 1024

        fun retryAfterSeconds(r: HttpResponse): Long? = r.header("Retry-After")?.trim()?.toLongOrNull()

        /** Throws the mapped error for any non-2xx status. Body content never reaches the exception. */
        fun requireSuccess(r: HttpResponse, rateLimitReason: Boolean = false, quotaReason: Boolean = false) {
            if (r.status in 200..299) return
            throw HttpStatusMapper.map(r.status, retryAfterSeconds(r), rateLimitReason, quotaReason)
        }
    }
}

internal object J {
    fun obj(bytes: ByteArray): Map<String, Any?> = try {
        @Suppress("UNCHECKED_CAST")
        (MiniJson.parse(String(bytes, Charsets.UTF_8)) as? Map<String, Any?>) ?: throw CloudBackupException(CloudBackupError.PROTOCOL)
    } catch (e: CloudBackupException) { throw e } catch (_: Exception) { throw CloudBackupException(CloudBackupError.PROTOCOL) }

    fun str(m: Map<*, *>, k: String): String? = m[k] as? String
    fun reqStr(m: Map<*, *>, k: String): String = str(m, k) ?: throw CloudBackupException(CloudBackupError.PROTOCOL)
    fun long(m: Map<*, *>, k: String): Long? = when (val v = m[k]) {
        is MiniJson.Num -> v.text.toLongOrNull()
        is String -> v.toLongOrNull()
        else -> null
    }
    fun list(m: Map<*, *>, k: String): List<*> = m[k] as? List<*> ?: throw CloudBackupException(CloudBackupError.PROTOCOL)

    fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> b.append("\\\""); c == '\\' -> b.append("\\\\")
            c < ' ' -> b.append("\\u%04x".format(c.code))
            else -> b.append(c)
        }
        return b.append('"').toString()
    }

    fun form(vararg kv: Pair<String, String>): ByteArray =
        kv.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray(Charsets.US_ASCII)

    fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** RFC 3339 → epoch ms, or null. Informational only. */
    fun time(s: String?): Long? = s?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
}
