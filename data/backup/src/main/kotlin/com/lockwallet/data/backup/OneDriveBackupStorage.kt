package com.lockwallet.data.backup

/**
 * Microsoft Graph, app folder only (`/me/drive/special/approot`, scope `Files.ReadWrite.AppFolder`).
 * Uploads use `conflictBehavior=fail`, so an existing object is never replaced. Downloads follow at most one
 * redirect, only to an HTTPS OneDrive/SharePoint download host, and never send the token there.
 */
class OneDriveBackupStorage internal constructor(
    private val http: SecureHttp,
    private val downloadHttp: SecureHttp,
    private val apiBase: String,
) : CloudBackupStorage {
    constructor() : this(
        SecureHttp(OriginPolicy.https(setOf("graph.microsoft.com"))),
        SecureHttp(OriginPolicy.https(emptySet(), DOWNLOAD_HOST_SUFFIXES)),
        "https://graph.microsoft.com/v1.0",
    )

    override val descriptor = CloudProviders.MICROSOFT_ONEDRIVE

    override fun account(token: AccessToken): CloudAccount {
        val r = http.execute("GET", "$apiBase/me?\$select=displayName,userPrincipalName", token, maxBody = SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r)
        val me = J.obj(r.body)
        val photo = try {
            val p = http.execute("GET", "$apiBase/me/photo/\$value", token, maxBody = SecureHttp.AVATAR_MAX)
            if (p.status == 200 && p.body.isNotEmpty()) p.body else null
        } catch (_: CloudBackupException) {
            null // no photo, too large or unavailable: the UI falls back to the initial
        }
        return CloudAccount(descriptor.id, J.str(me, "displayName") ?: J.str(me, "userPrincipalName"), null, photo)
    }

    override fun list(token: AccessToken): List<RemoteBackup> {
        val url = "$apiBase/me/drive/special/approot/children?\$select=id,name,size,createdDateTime&\$top=${CloudBackupStorage.MAX_LISTED}"
        val r = http.execute("GET", url, token, maxBody = SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r)
        return J.list(J.obj(r.body), "value").mapNotNull { it as? Map<*, *> }.mapNotNull { f ->
            val name = BackupObjectName.parse(J.str(f, "name") ?: return@mapNotNull null) ?: return@mapNotNull null
            val size = J.long(f, "size")?.toInt() ?: return@mapNotNull null
            RemoteBackup(descriptor.id, safeId(J.reqStr(f, "id")), name, size, J.time(J.str(f, "createdDateTime")))
        }.sortedByDescending { it.createdAtMs ?: 0L }
    }

    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup {
        val url = "$apiBase/me/drive/special/approot:/${name.value}:/content?@microsoft.graph.conflictBehavior=fail"
        val r = http.execute("PUT", url, token, listOf("Content-Type" to "application/octet-stream"), blob.bytes(), SecureHttp.JSON_MAX)
        if (r.status == 409) throw CloudBackupException(CloudBackupError.PROTOCOL, 409)
        SecureHttp.requireSuccess(r)
        val f = J.obj(r.body)
        if (J.str(f, "name") != name.value) throw CloudBackupException(CloudBackupError.PROTOCOL)
        return RemoteBackup(descriptor.id, safeId(J.reqStr(f, "id")), name, blob.size, J.time(J.str(f, "createdDateTime")))
    }

    override fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob {
        val r = http.execute("GET", "$apiBase/me/drive/items/${safeId(backup.remoteId)}/content", token, maxBody = EncryptedBackupBlob.MAX_SIZE)
        val body = if (r.status == 302 || r.status == 303 || r.status == 307) {
            val location = r.header("Location") ?: throw CloudBackupException(CloudBackupError.PROTOCOL)
            val d = downloadHttp.execute("GET", location, token = null, maxBody = EncryptedBackupBlob.MAX_SIZE)
            SecureHttp.requireSuccess(d)
            d.body
        } else {
            SecureHttp.requireSuccess(r)
            r.body
        }
        return EncryptedBackupBlob.of(body)
    }

    override fun delete(token: AccessToken, backup: RemoteBackup) {
        val r = http.execute("DELETE", "$apiBase/me/drive/items/${safeId(backup.remoteId)}", token, maxBody = SecureHttp.JSON_MAX)
        SecureHttp.requireSuccess(r)
    }

    companion object {
        /** Pre-authenticated download hosts used by OneDrive personal and SharePoint/OneDrive for Business. */
        val DOWNLOAD_HOST_SUFFIXES = setOf(".files.1drv.com", ".sharepoint.com", ".onedrive.live.com", ".storage.live.com")
    }
}
