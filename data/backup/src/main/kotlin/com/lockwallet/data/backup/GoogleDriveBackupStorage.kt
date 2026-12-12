package com.lockwallet.data.backup

import java.security.SecureRandom

/**
 * Google Drive v3, `appDataFolder` only (scope `drive.appdata`). The file name is the random [BackupObjectName];
 * the metadata sent is exactly `{"name", "parents":["appDataFolder"]}`. No wallet name, address or balance.
 */
class GoogleDriveBackupStorage internal constructor(
    private val http: SecureHttp,
    private val apiBase: String,
) : CloudBackupStorage {
    constructor() : this(SecureHttp(OriginPolicy.https(CloudProviders.GOOGLE_DRIVE.apiHosts)), "https://www.googleapis.com")

    override val descriptor = CloudProviders.GOOGLE_DRIVE

    private fun check(r: HttpResponse) {
        if (r.status == 403 || r.status == 429) {
            val reason = runCatching { String(r.body, Charsets.UTF_8) }.getOrDefault("")
            SecureHttp.requireSuccess(
                r,
                rateLimitReason = reason.contains("\"rateLimitExceeded\"") || reason.contains("\"userRateLimitExceeded\""),
                quotaReason = reason.contains("\"storageQuotaExceeded\""),
            )
        }
        SecureHttp.requireSuccess(r)
    }

    override fun account(token: AccessToken): CloudAccount {
        val r = http.execute("GET", "$apiBase/drive/v3/about?fields=user(displayName,photoLink,permissionId,emailAddress)", token, maxBody = SecureHttp.JSON_MAX)
        check(r)
        val user = J.obj(r.body)["user"] as? Map<*, *>
        val key = user?.let { J.str(it, "permissionId") ?: J.str(it, "emailAddress")?.lowercase() }
        return CloudAccount(descriptor.id, user?.let { J.str(it, "displayName") }, user?.let { J.str(it, "photoLink") }, null, key)
    }

    override fun list(token: AccessToken): List<RemoteBackup> {
        val url = "$apiBase/drive/v3/files?spaces=appDataFolder&pageSize=${CloudBackupStorage.MAX_LISTED}" +
            "&fields=${J.enc("files(id,name,size,createdTime)")}&orderBy=${J.enc("createdTime desc")}"
        val r = http.execute("GET", url, token, maxBody = SecureHttp.JSON_MAX)
        check(r)
        return J.list(J.obj(r.body), "files").mapNotNull { it as? Map<*, *> }.mapNotNull { f ->
            val name = BackupObjectName.parse(J.str(f, "name") ?: return@mapNotNull null) ?: return@mapNotNull null
            val size = J.long(f, "size")?.toInt() ?: return@mapNotNull null
            RemoteBackup(descriptor.id, safeId(J.reqStr(f, "id")), name, size, J.time(J.str(f, "createdTime")))
        }
    }

    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup {
        val boundary = "lw" + ByteArray(12).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val meta = "{\"name\":${J.quote(name.value)},\"parents\":[\"appDataFolder\"]}"
        val body = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8) +
            blob.bytes() + "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        val r = http.execute(
            "POST", "$apiBase/upload/drive/v3/files?uploadType=multipart&fields=${J.enc("id,name,size,createdTime")}", token,
            headers = listOf("Content-Type" to "multipart/related; boundary=$boundary"), body = body, maxBody = SecureHttp.JSON_MAX,
        )
        check(r)
        val f = J.obj(r.body)
        if (J.str(f, "name") != name.value) throw CloudBackupException(CloudBackupError.PROTOCOL)
        return RemoteBackup(descriptor.id, safeId(J.reqStr(f, "id")), name, blob.size, J.time(J.str(f, "createdTime")))
    }

    override fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob {
        val r = http.execute("GET", "$apiBase/drive/v3/files/${safeId(backup.remoteId)}?alt=media", token, maxBody = EncryptedBackupBlob.MAX_SIZE)
        check(r)
        return EncryptedBackupBlob.of(r.body)
    }

    override fun delete(token: AccessToken, backup: RemoteBackup) {
        val r = http.execute("DELETE", "$apiBase/drive/v3/files/${safeId(backup.remoteId)}", token, maxBody = SecureHttp.JSON_MAX)
        check(r)
    }
}

/** Provider ids are interpolated into paths: only URL-safe ids are accepted. */
internal fun safeId(id: String): String {
    if (id.isEmpty() || id.length > 200 || !id.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' || it == '!' }) {
        throw CloudBackupException(CloudBackupError.PROTOCOL)
    }
    return id
}
