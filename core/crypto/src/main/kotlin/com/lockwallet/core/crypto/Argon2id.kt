package com.lockwallet.core.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * Argon2id v=0x13 (RFC 9106) via the Bouncy Castle lightweight API, 32-byte output.
 * Only allowlisted parameter sets are used by production code (ADR 0002 / ADR 0004): [KdfProfile].
 */
enum class KdfProfile(val id: Int, val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    /** 0x01 — legacy compatibility profile already present in existing LWLE and LWRP v1 files. */
    OWASP_V1(0x01, 19456, 2, 1),
    /** 0x02 — current high-cost profile: 64 MiB, 3 passes, one lane. Only new writes use this profile. */
    STRONG_V2(0x02, 65536, 3, 1);

    companion object {
        fun ofId(id: Int): KdfProfile? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Explicit Argon2id cost parameters carried (and authenticated) inside LWLE v2 headers. The accepted window is
 * bounded on both sides: a floor so a parser never accepts a weakened file as "current", and a ceiling so a
 * hostile file cannot exhaust memory or time. The production write value is [STRONG].
 */
data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    init {
        require(memoryKiB in MIN_MEMORY_KIB..MAX_MEMORY_KIB && iterations in MIN_ITERATIONS..MAX_ITERATIONS &&
            parallelism in 1..MAX_PARALLELISM) { "Argon2 parameters out of range" }
    }

    companion object {
        const val MIN_MEMORY_KIB = 19456
        const val MAX_MEMORY_KIB = 131072
        const val MIN_ITERATIONS = 2
        const val MAX_ITERATIONS = 10
        const val MAX_PARALLELISM = 4

        /** 64 MiB, 3 passes, 1 lane: identical to [KdfProfile.STRONG_V2], so unlock time does not change. */
        val STRONG = Argon2Params(65536, 3, 1)

        fun isAcceptable(memoryKiB: Int, iterations: Int, parallelism: Int): Boolean =
            memoryKiB in MIN_MEMORY_KIB..MAX_MEMORY_KIB && iterations in MIN_ITERATIONS..MAX_ITERATIONS &&
                parallelism in 1..MAX_PARALLELISM
    }
}

object Argon2id {
    const val OUTPUT_LEN = 32

    /** Derives a 32-byte key from explicit, range-checked parameters (LWLE v2). */
    fun derive(password: ByteArray, salt: ByteArray, params: Argon2Params): SecretBytes {
        require(salt.size == 16) { "salt must be 16 bytes" }
        return deriveRaw(password, salt, params.iterations, params.memoryKiB, params.parallelism, OUTPUT_LEN, null, null)
    }

    /** Derives a 32-byte key. [password] is not modified; the caller wipes it. */
    fun derive(password: ByteArray, salt: ByteArray, profile: KdfProfile): SecretBytes {
        require(salt.size == 16) { "salt must be 16 bytes" }
        return deriveRaw(password, salt, profile.iterations, profile.memoryKiB, profile.parallelism, OUTPUT_LEN, null, null)
    }

    /** Full RFC 9106 surface, used for the official test vector (secret + associated data). */
    internal fun deriveRaw(
        password: ByteArray, salt: ByteArray, iterations: Int, memoryKiB: Int, parallelism: Int,
        outLen: Int, secret: ByteArray?, ad: ByteArray?,
    ): SecretBytes {
        val b = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(iterations).withMemoryAsKB(memoryKiB).withParallelism(parallelism)
            .withSalt(salt)
        if (secret != null) b.withSecret(secret)
        if (ad != null) b.withAdditional(ad)
        val gen = Argon2BytesGenerator()
        gen.init(b.build())
        val out = ByteArray(outLen)
        gen.generateBytes(password, out)
        return SecretBytes.adopt(out)
    }
}
