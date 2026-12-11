package com.lockwallet.data.backup

import java.security.SecureRandom

/** Upload states; only VERIFIED counts as a usable cloud backup (same rule as the SAF export). */
enum class CloudUploadState { CREATED, UPLOADED, VERIFIED, FAILED }

class CloudUploadResult(val state: CloudUploadState, val backup: RemoteBackup?, val error: CloudBackupError?)

/**
 * Upload protocol (ADR 0026):
 *  1. create a NEW object with a random name (no overwrite, so the previous good backup survives any failure);
 *  2. download it again (bounded) and compare byte-for-byte;
 *  3. let custody decrypt the read-back with the password and compare the public key ([verify]);
 *  4. only after VERIFIED may older backups be pruned, and only when the caller asks.
 * A failed verification removes the new object best-effort and leaves the older ones untouched.
 */
class CloudBackupCoordinator(
    private val storage: CloudBackupStorage,
    private val retry: RetryPolicy = RetryPolicy(),
    private val limiter: LocalRateLimiter = LocalRateLimiter(),
    private val random: SecureRandom = SecureRandom(),
) {
    fun uploadAndVerify(token: AccessToken, blob: EncryptedBackupBlob, verify: (ByteArray) -> Boolean): CloudUploadResult {
        val name = BackupObjectName.random(random)
        val created = try {
            limiter.acquire()
            retry.run { storage.create(token, name, blob) }
        } catch (e: CloudBackupException) {
            return CloudUploadResult(CloudUploadState.FAILED, null, e.error)
        }
        val back = try {
            limiter.acquire()
            retry.run { storage.download(token, created) }
        } catch (e: CloudBackupException) {
            return CloudUploadResult(CloudUploadState.UPLOADED, created, e.error)
        }
        val ok = back.contentEquals(blob) && runCatching { verify(back.bytes()) }.getOrDefault(false)
        if (!ok) {
            runCatching { storage.delete(token, created) }
            return CloudUploadResult(CloudUploadState.FAILED, null, CloudBackupError.VERIFICATION_FAILED)
        }
        return CloudUploadResult(CloudUploadState.VERIFIED, created, null)
    }

    /** Deletes every listed backup except [keep]. Call only with a VERIFIED [keep]. Returns how many were removed. */
    fun pruneExcept(token: AccessToken, keep: RemoteBackup): Int {
        limiter.acquire()
        val others = retry.run { storage.list(token) }.filter { it.remoteId != keep.remoteId }
        require(others.size < CloudBackupStorage.MAX_LISTED)
        var removed = 0
        for (b in others) {
            try {
                limiter.acquire()
                retry.run { storage.delete(token, b) }
                removed++
            } catch (e: CloudBackupException) {
                if (e.error == CloudBackupError.NOT_FOUND) continue else throw e
            }
        }
        return removed
    }

    /** Bounded download for restore; custody performs every structural and cryptographic check afterwards. */
    fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob {
        limiter.acquire()
        return retry.run { storage.download(token, backup) }
    }
}
