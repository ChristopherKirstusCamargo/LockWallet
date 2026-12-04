package com.lockwallet.core.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/**
 * HKDF-SHA-256 (RFC 5869) through the Bouncy Castle lightweight API. Used only to separate keys by purpose and by
 * envelope: the input keying material is already uniformly random (Argon2id output), so no extra stretching is claimed.
 */
object Hkdf {
    const val MAX_OUTPUT = 255 * 32

    /** Extract-then-expand. [salt] and [info] are public context; the caller keeps ownership of [ikm]. */
    fun sha256(ikm: SecretBytes, salt: ByteArray, info: ByteArray, length: Int): SecretBytes {
        require(length in 1..MAX_OUTPUT) { "bad HKDF length" }
        val gen = HKDFBytesGenerator(SHA256Digest())
        ikm.withBytes { gen.init(HKDFParameters(it, salt, info)) }
        val out = ByteArray(length)
        gen.generateBytes(out, 0, length)
        return SecretBytes.adopt(out)
    }
}
