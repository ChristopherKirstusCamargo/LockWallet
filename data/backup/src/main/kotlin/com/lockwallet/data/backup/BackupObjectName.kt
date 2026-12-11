package com.lockwallet.data.backup

import java.security.SecureRandom

/**
 * Remote object name: a fixed prefix plus 128 random bits. It never contains the wallet name, the address,
 * a date or a device identifier. Each backup is a new immutable object; nothing is ever overwritten in place.
 */
class BackupObjectName private constructor(val value: String) {
    override fun toString(): String = value
    override fun equals(other: Any?): Boolean = other is BackupObjectName && other.value == value
    override fun hashCode(): Int = value.hashCode()

    companion object {
        const val PREFIX = "lwb-"
        const val SUFFIX = ".bin"
        private const val RANDOM_BYTES = 16
        private val pattern = Regex("""^lwb-[0-9a-f]{32}\.bin$""")

        fun random(random: SecureRandom = SecureRandom()): BackupObjectName {
            val b = ByteArray(RANDOM_BYTES).also(random::nextBytes)
            return BackupObjectName(PREFIX + b.joinToString("") { "%02x".format(it.toInt() and 0xff) } + SUFFIX)
        }

        /** Parses a name listed by a provider; anything else is ignored by listings. */
        fun parse(value: String): BackupObjectName? = if (pattern.matches(value)) BackupObjectName(value) else null
    }
}
