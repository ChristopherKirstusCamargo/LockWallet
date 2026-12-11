package com.lockwallet.data.backup

/**
 * Opaque recovery-package bytes as handed to or received from a provider.
 *
 * This module cannot decrypt anything. The shape check below is a transport guard only (refuse to upload or
 * accept anything that is not an LWRP v2 container of a valid size, e.g. an LWLE vault file or plaintext);
 * the authoritative structural and cryptographic validation stays in :core:crypto and runs before any key
 * derivation. The constants are cross-checked against :core:crypto by a :custody:local test.
 */
class EncryptedBackupBlob private constructor(private val data: ByteArray) {
    val size: Int get() = data.size

    fun bytes(): ByteArray = data.copyOf()

    fun contentEquals(other: EncryptedBackupBlob): Boolean = java.security.MessageDigest.isEqual(data, other.data)

    override fun toString(): String = "EncryptedBackupBlob(${data.size} B)"

    companion object {
        /** "LWRP" magic and the only version accepted for cloud copies (LWRP v2 / STRONG_V2). */
        val MAGIC = byteArrayOf(0x4C, 0x57, 0x52, 0x50)
        const val VERSION_STRONG: Byte = 0x02
        /** Every valid LWRP file size: 46 + 48 + material + 16 for BIP-39 entropy 16..32 B or a 64 B keypair. */
        val VALID_SIZES: Set<Int> = setOf(126, 130, 134, 138, 142, 174)
        val MAX_SIZE: Int = VALID_SIZES.max()

        /** Returns a blob or throws [CloudBackupException] with [CloudBackupError.INVALID_PACKAGE]. */
        fun of(bytes: ByteArray): EncryptedBackupBlob {
            if (!looksLikeLwrpV2(bytes)) throw CloudBackupException(CloudBackupError.INVALID_PACKAGE)
            return EncryptedBackupBlob(bytes.copyOf())
        }

        fun looksLikeLwrpV2(bytes: ByteArray): Boolean =
            bytes.size in VALID_SIZES && (0 until 4).all { bytes[it] == MAGIC[it] } && bytes[4] == VERSION_STRONG
    }
}
