package com.lockwallet.custody.local.envelope

import com.lockwallet.core.crypto.Argon2Params

/** The three authenticated layers of an envelope; each has its own AAD domain (ADR 0001, ADR 0024). */
enum class EnvelopePurpose { SEED, PIN, HW }

/**
 * What every on-disk vault envelope version exposes to the custody provider. Parsing is strict per version;
 * [EnvelopeCodec] picks the version from the header and never rewrites a file it cannot read.
 * Ciphertexts are not secret; [header] is the AAD source of all three layers.
 */
interface StoredEnvelope {
    /** Wire version: 1 = LWLE v1 (legacy, read-only), 2 = LWLE v2 (current write format). */
    val version: Int
    /** True when this is the format new writes use; anything else is upgraded after the next PIN unlock. */
    val isCurrent: Boolean
    val materialKind: Int
    val derivationProfile: Int
    val accountIndex: Int
    val authMode: Int
    val materialLength: Int
    /** Argon2id cost that derives the PIN master key for this envelope. */
    val kdfParams: Argon2Params

    fun vaultId(): ByteArray
    fun materialId(): ByteArray
    fun expectedPubkey(): ByteArray
    fun pinSalt(): ByteArray
    fun aliasId(): ByteArray
    fun seedNonce(): ByteArray
    fun seedCt(): ByteArray
    fun dekPinNonce(): ByteArray
    fun hwIv(): ByteArray
    fun hwCt(): ByteArray
    fun header(): ByteArray
    fun encode(): ByteArray
    fun aad(purpose: EnvelopePurpose): ByteArray
}

/** Version dispatch. A newer version than this build knows is refused as UNSUPPORTED_VERSION (no downgrade rewrite). */
object EnvelopeCodec {
    fun parse(b: ByteArray): StoredEnvelope {
        if (b.size < 6) throw EnvelopeFormatException(EnvelopeError.BAD_SIZE)
        for (i in 0 until 4) if (b[i] != LocalEnvelope.MAGIC[i]) throw EnvelopeFormatException(EnvelopeError.BAD_MAGIC)
        return when (b[4].toInt() and 0xff) {
            LocalEnvelope.VERSION -> LocalEnvelope.parse(b)
            LocalEnvelopeV2.VERSION -> LocalEnvelopeV2.parse(b)
            else -> throw EnvelopeFormatException(EnvelopeError.UNSUPPORTED_VERSION)
        }
    }
}
