package com.lockwallet.data.backup

/** Public profile of the connected account, shown so the user knows where the backup goes. Never persisted. */
class CloudAccount(
    val provider: CloudProviderId,
    /** Display name or login as returned by the provider. */
    val displayName: String?,
    /**
     * HTTPS URL of the avatar, or null. It is fetched (if at all) only while the backup screen is open, kept in
     * memory, and never written to disk or to logs.
     */
    val avatarUrl: String?,
    /** Avatar bytes when the provider serves the photo only with the token (OneDrive), bounded to 256 KiB. */
    avatarBytes: ByteArray? = null,
    /** Stable, non-secret account identifier used only to keep a wallet's backup on one account (null = unknown). */
    val accountKey: String? = null,
) {
    private val avatar = avatarBytes?.copyOf()
    fun avatarBytes(): ByteArray? = avatar?.copyOf()
}

/** Minimal metadata of one remote backup. Provider timestamps are informational and not trusted for ordering safety. */
class RemoteBackup(
    val provider: CloudProviderId,
    /** Provider object id (Drive file id, OneDrive item id, Gist id). */
    val remoteId: String,
    val name: BackupObjectName,
    val sizeBytes: Int,
    val createdAtMs: Long?,
)

/**
 * The only contract between the app and a cloud provider. Implementations (Phase 3) must:
 *  - accept and return only [EncryptedBackupBlob] (opaque, already-encrypted LWRP v2 bytes);
 *  - create a new object per upload and never overwrite or patch an existing one;
 *  - bound every download to [EncryptedBackupBlob.MAX_SIZE] bytes and every listing to [MAX_LISTED];
 *  - use HTTPS to [CloudProviderDescriptor.apiHosts] only and map statuses with [HttpStatusMapper];
 *  - keep the [AccessToken] in memory only and never log requests, responses or headers.
 * All calls are blocking; callers run them off the main thread.
 */
interface CloudBackupStorage {
    val descriptor: CloudProviderDescriptor

    fun account(token: AccessToken): CloudAccount

    /** Backups whose names parse as [BackupObjectName], newest first when the provider reports dates. */
    fun list(token: AccessToken): List<RemoteBackup>

    /** Creates [name] with [blob]. Fails if an object with this name already exists. */
    fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup

    /** Downloads at most [EncryptedBackupBlob.MAX_SIZE] bytes; larger bodies fail with [CloudBackupError.TOO_LARGE]. */
    fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob

    fun delete(token: AccessToken, backup: RemoteBackup)

    companion object {
        const val MAX_LISTED = 100
    }
}
