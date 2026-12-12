package com.lockwallet.data.backup

import java.util.Base64

/**
 * GitHub secret Gist (scope `gist`). A secret gist is unlisted but NOT private: anyone holding its URL can
 * download the (encrypted) content. One gist per backup, one file `lwb-<hex>.b64` holding base64 of the LWRP v2
 * bytes, neutral empty description. Gists are created, read and deleted; never edited.
 */
class GitHubGistBackupStorage internal constructor(
    private val http: SecureHttp,
    private val apiBase: String,
) : CloudBackupStorage {
    constructor() : this(SecureHttp(OriginPolicy.https(setOf("api.github.com"))), "https://api.github.com")

    override val descriptor = CloudProviders.GITHUB_GIST

    private val headers = listOf(
        "Accept" to "application/vnd.github+json",
        "X-GitHub-Api-Version" to "2022-11-28",
        "User-Agent" to "LockWallet",
    )

    override fun account(token: AccessToken): CloudAccount {
        val r = http.execute("GET", "$apiBase/user", token, headers, maxBody = SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r, rateLimitReason = r.header("X-RateLimit-Remaining") == "0")
        val u = J.obj(r.body)
        val login = J.str(u, "login")
        return CloudAccount(descriptor.id, J.str(u, "name")?.takeIf { it.isNotBlank() }?.let { "$it (@$login)" } ?: login?.let { "@$it" }, J.str(u, "avatar_url"), null, login?.lowercase())
    }

    override fun list(token: AccessToken): List<RemoteBackup> {
        val r = http.execute("GET", "$apiBase/gists?per_page=${CloudBackupStorage.MAX_LISTED}", token, headers, maxBody = 4 * SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r, rateLimitReason = r.header("X-RateLimit-Remaining") == "0")
        val arr = try { MiniJson.parse(String(r.body, Charsets.UTF_8)) as? List<*> } catch (_: Exception) { null }
            ?: throw CloudBackupException(CloudBackupError.PROTOCOL)
        return arr.mapNotNull { it as? Map<*, *> }.mapNotNull { g ->
            if (g["public"] != false) return@mapNotNull null
            val files = g["files"] as? Map<*, *> ?: return@mapNotNull null
            if (files.size != 1) return@mapNotNull null
            val fileName = files.keys.single() as? String ?: return@mapNotNull null
            val name = nameOf(fileName) ?: return@mapNotNull null
            val size = (files[fileName] as? Map<*, *>)?.let { J.long(it, "size") }?.toInt() ?: return@mapNotNull null
            if (size > ENCODED_MAX) return@mapNotNull null
            RemoteBackup(descriptor.id, safeId(J.reqStr(g, "id")), name, size, J.time(J.str(g, "created_at")))
        }
    }

    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup {
        val content = Base64.getEncoder().encodeToString(blob.bytes())
        val json = "{\"description\":\"\",\"public\":false,\"files\":{${J.quote(fileOf(name))}:{\"content\":${J.quote(content)}}}}"
        val r = http.execute("POST", "$apiBase/gists", token, headers + ("Content-Type" to "application/json"), json.toByteArray(Charsets.UTF_8), 4 * SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r, rateLimitReason = r.header("X-RateLimit-Remaining") == "0")
        val g = J.obj(r.body)
        if (g["public"] != false) throw CloudBackupException(CloudBackupError.PROTOCOL)
        return RemoteBackup(descriptor.id, safeId(J.reqStr(g, "id")), name, content.length, J.time(J.str(g, "created_at")))
    }

    override fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob {
        val r = http.execute("GET", "$apiBase/gists/${safeId(backup.remoteId)}", token, headers, maxBody = 4 * SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r, rateLimitReason = r.header("X-RateLimit-Remaining") == "0")
        val g = J.obj(r.body)
        if (g["public"] != false) throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
        val file = (g["files"] as? Map<*, *>)?.get(fileOf(backup.name)) as? Map<*, *>
            ?: throw CloudBackupException(CloudBackupError.NOT_FOUND)
        if (file["truncated"] == true) throw CloudBackupException(CloudBackupError.TOO_LARGE)
        val content = J.str(file, "content") ?: throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
        return EncryptedBackupBlob.of(decodeStrict(content))
    }

    override fun delete(token: AccessToken, backup: RemoteBackup) {
        val r = http.execute("DELETE", "$apiBase/gists/${safeId(backup.remoteId)}", token, headers, maxBody = SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r, rateLimitReason = r.header("X-RateLimit-Remaining") == "0")
    }

    companion object {
        /** Base64 length of the largest valid package (174 B → 232 chars). */
        const val ENCODED_MAX = 232

        fun fileOf(name: BackupObjectName): String = name.value.removeSuffix(BackupObjectName.SUFFIX) + ".b64"

        fun nameOf(file: String): BackupObjectName? =
            if (file.endsWith(".b64")) BackupObjectName.parse(file.removeSuffix(".b64") + BackupObjectName.SUFFIX) else null

        /** Canonical padded base64 only (no whitespace, no URL alphabet), checked before decoding; ≤ 174 B decoded. */
        fun decodeStrict(s: String): ByteArray {
            if (s.length > ENCODED_MAX || s.isEmpty() || s.length % 4 != 0) throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
            if (!s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' }) {
                throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
            }
            val b = try { Base64.getDecoder().decode(s) } catch (_: IllegalArgumentException) {
                throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
            }
            if (b.size > EncryptedBackupBlob.MAX_SIZE || Base64.getEncoder().encodeToString(b) != s) {
                throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
            }
            return b
        }
    }
}
