package com.lockwallet.data.backup

import java.security.SecureRandom

/** Monotonic clock and sleeper, injectable for tests. */
interface BackupClock {
    fun nowMs(): Long
    fun sleep(ms: Long)

    object System : BackupClock {
        override fun nowMs(): Long = java.lang.System.nanoTime() / 1_000_000
        override fun sleep(ms: Long) = Thread.sleep(ms)
    }
}

/**
 * Bounded exponential back-off with full jitter. Only [CloudBackupError.retryable] errors are retried;
 * 401/403/404 and verification failures are returned immediately. A Retry-After header is honoured up to
 * [MAX_RETRY_AFTER_MS]; anything longer ends the operation instead of blocking the user.
 */
class RetryPolicy(
    val maxAttempts: Int = 4,
    val baseDelayMs: Long = 500,
    val maxDelayMs: Long = 8_000,
    private val random: SecureRandom = SecureRandom(),
    private val clock: BackupClock = BackupClock.System,
) {
    init { require(maxAttempts in 1..6 && baseDelayMs > 0 && maxDelayMs >= baseDelayMs && maxDelayMs <= MAX_RETRY_AFTER_MS) }

    /** Delay before retry number [attempt] (1-based): uniform in [0, min(max, base·2^(attempt-1))]. */
    fun delayFor(attempt: Int, retryAfterMs: Long?): Long {
        val ceiling = minOf(maxDelayMs, baseDelayMs shl (attempt - 1).coerceIn(0, 20))
        val jittered = (random.nextLong() and Long.MAX_VALUE) % (ceiling + 1)
        return if (retryAfterMs != null) maxOf(jittered, retryAfterMs) else jittered
    }

    fun <T> run(block: () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: CloudBackupException) {
                if (!e.error.retryable || attempt >= maxAttempts) throw e
                if (e.retryAfterMs != null && e.retryAfterMs >= MAX_RETRY_AFTER_MS) throw e
                clock.sleep(delayFor(attempt, e.retryAfterMs))
                attempt++
            }
        }
    }

    companion object {
        const val MAX_RETRY_AFTER_MS = 30_000L
    }
}

/** In-app sliding-window limit so a UI bug or repeated taps cannot hammer a provider (shared free quota). */
class LocalRateLimiter(
    private val maxOperations: Int = 12,
    private val windowMs: Long = 60_000,
    private val clock: BackupClock = BackupClock.System,
) {
    private val stamps = ArrayDeque<Long>()

    @Synchronized
    fun acquire() {
        val now = clock.nowMs()
        while (stamps.isNotEmpty() && now - stamps.first() >= windowMs) stamps.removeFirst()
        if (stamps.size >= maxOperations) throw CloudBackupException(CloudBackupError.LOCAL_RATE_LIMIT)
        stamps.addLast(now)
    }
}
