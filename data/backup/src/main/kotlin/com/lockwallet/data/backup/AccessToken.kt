package com.lockwallet.data.backup

/**
 * Short-lived OAuth access token, held only in memory for one backup/restore operation. Never persisted, never
 * logged ([toString] is redacted), wiped by [close]. There is no refresh token anywhere in this module.
 */
class AccessToken(value: CharArray, val expiresAtMs: Long) : AutoCloseable {
    private val chars: CharArray = value.copyOf()
    @Volatile private var closed = false

    init {
        require(chars.isNotEmpty() && chars.size <= MAX_LENGTH) { "invalid token length" }
        require(chars.all { it.code in 0x21..0x7e }) { "invalid token characters" }
    }

    fun isUsable(nowMs: Long): Boolean = !closed && nowMs + EXPIRY_MARGIN_MS < expiresAtMs

    /** Runs [block] with the raw characters; the array must not escape the block. */
    fun <R> withChars(block: (CharArray) -> R): R {
        check(!closed) { "token closed" }
        return block(chars)
    }

    override fun close() { closed = true; chars.fill('\u0000') }

    override fun toString(): String = "AccessToken(REDACTED)"

    companion object {
        const val MAX_LENGTH = 4096
        /** A token about to expire is treated as expired so a long upload never starts with it. */
        const val EXPIRY_MARGIN_MS = 60_000L
    }
}
