package com.lockwallet.data.backup

/** Transport failures. None carries provider response bodies, tokens or file contents. */
enum class CloudBackupError(val retryable: Boolean) {
    /** 401: token missing/expired/revoked. The UI asks the user to sign in again; never retried silently. */
    UNAUTHORIZED(false),
    /** 403: scope not granted, app folder disabled, or account policy. */
    FORBIDDEN(false),
    /** Provider storage quota exhausted. */
    QUOTA_EXCEEDED(false),
    /** 404: the object no longer exists. */
    NOT_FOUND(false),
    /** 429 or provider rate-limit 403. */
    RATE_LIMITED(true),
    /** 5xx. */
    SERVER(true),
    /** Connection, DNS or TLS failure. */
    NETWORK(true),
    /** Body larger than [EncryptedBackupBlob.MAX_SIZE] or a listing larger than the bound. */
    TOO_LARGE(false),
    /** Not an LWRP v2 container of a valid size. */
    INVALID_PACKAGE(false),
    /** Local in-app rate limit reached. */
    LOCAL_RATE_LIMIT(false),
    /** Read-back differs from what was uploaded or failed cryptographic verification. */
    VERIFICATION_FAILED(false),
    CANCELLED(false),
    /** Any other unexpected HTTP status. */
    PROTOCOL(false),
}

class CloudBackupException(
    val error: CloudBackupError,
    val httpStatus: Int? = null,
    /** Server-provided Retry-After, already bounded by [RetryPolicy.MAX_RETRY_AFTER_MS]. */
    val retryAfterMs: Long? = null,
) : Exception("cloud backup: $error${httpStatus?.let { " ($it)" } ?: ""}")

object HttpStatusMapper {
    /**
     * Maps an HTTP status to an error. [rateLimitReason] / [quotaReason] let adapters flag provider-specific
     * 403 bodies (e.g. Drive `userRateLimitExceeded`, `storageQuotaExceeded`) without passing the body here.
     */
    fun map(status: Int, retryAfterSeconds: Long? = null, rateLimitReason: Boolean = false, quotaReason: Boolean = false): CloudBackupException {
        val retryAfter = retryAfterSeconds?.takeIf { it >= 0 }?.let { minOf(it * 1000, RetryPolicy.MAX_RETRY_AFTER_MS) }
        val error = when {
            status == 401 -> CloudBackupError.UNAUTHORIZED
            status == 403 && quotaReason -> CloudBackupError.QUOTA_EXCEEDED
            status == 403 && rateLimitReason -> CloudBackupError.RATE_LIMITED
            status == 403 -> CloudBackupError.FORBIDDEN
            status == 404 -> CloudBackupError.NOT_FOUND
            status == 413 -> CloudBackupError.TOO_LARGE
            status == 429 -> CloudBackupError.RATE_LIMITED
            status == 507 -> CloudBackupError.QUOTA_EXCEEDED
            status in 500..599 -> CloudBackupError.SERVER
            else -> CloudBackupError.PROTOCOL
        }
        return CloudBackupException(error, status, retryAfter)
    }
}
