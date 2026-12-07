package com.lockwallet.custody.local.envelope

import com.lockwallet.core.crypto.Argon2Params

/**
 * LWLE v2 — the current local envelope contract (ADR 0024). Pure codec: no keys, no I/O. Big-endian, no optional
 * fields; total size = material_length + 259, validated exactly.
 *
 * What changed against v1 (and why):
 *  - the Argon2id cost is written into the authenticated header (algorithm id + m/t/p, bounded on both sides), so a
 *    future cost increase is a data migration instead of a format break, and a hostile file cannot demand unbounded work;
 *  - a random 16-byte `wrap_salt` makes the PIN-layer key unique per envelope instance (HKDF-SHA-256 over the Argon2id
 *    master, see [EnvelopeCrypto]): every AES-256-GCM key in the file encrypts exactly one message;
 *  - `kek_gen` names the hardware-key generation, reserved so a KEK rotation never needs another format break;
 *    generations 0x01 (first KEK) and 0x02 (first rotation, H-02) are accepted; anything else is rejected.
 *  - AAD domains carry a `-v2` label, so a v1 ciphertext can never be replayed as a v2 layer or the other way round.
 * dek_pin itself is never stored: only its Keystore wrap (see LWLE v1, correction E-23).
 */
class LocalEnvelopeV2(
    vaultId: ByteArray,
    materialId: ByteArray,
    override val materialKind: Int,
    override val derivationProfile: Int,
    override val accountIndex: Int,
    expectedPubkey: ByteArray,
    override val kdfParams: Argon2Params,
    pinSalt: ByteArray,
    wrapSalt: ByteArray,
    aliasId: ByteArray,
    val kekGeneration: Int,
    override val authMode: Int,
    override val materialLength: Int,
    seedNonce: ByteArray,
    seedCt: ByteArray,
    dekPinNonce: ByteArray,
    hwIv: ByteArray,
    hwCt: ByteArray,
) : StoredEnvelope {
    private val vid = vaultId.copyOf(); private val mid = materialId.copyOf(); private val pub = expectedPubkey.copyOf()
    private val salt = pinSalt.copyOf(); private val wSalt = wrapSalt.copyOf(); private val alias = aliasId.copyOf()
    private val sN = seedNonce.copyOf(); private val sCt = seedCt.copyOf(); private val dN = dekPinNonce.copyOf()
    private val hIv = hwIv.copyOf(); private val hCt = hwCt.copyOf()

    init {
        require(vid.size == 16 && mid.size == 16 && pub.size == 32 && salt.size == 16 && wSalt.size == 16 && alias.size == 16)
        require(sN.size == 12 && dN.size == 12 && hIv.size == 12)
        require(sCt.size == materialLength + 16 && hCt.size == HW_CT_LEN)
        validateFields(materialKind, derivationProfile, accountIndex.toLong() and 0xffffffffL, kekGeneration, authMode, 0, materialLength)
    }

    override val version: Int get() = VERSION
    override val isCurrent: Boolean get() = true
    override fun vaultId() = vid.copyOf(); override fun materialId() = mid.copyOf(); override fun expectedPubkey() = pub.copyOf()
    override fun pinSalt() = salt.copyOf(); fun wrapSalt() = wSalt.copyOf(); override fun aliasId() = alias.copyOf()
    override fun seedNonce() = sN.copyOf(); override fun seedCt() = sCt.copyOf(); override fun dekPinNonce() = dN.copyOf()
    override fun hwIv() = hIv.copyOf(); override fun hwCt() = hCt.copyOf()

    override fun aad(purpose: EnvelopePurpose): ByteArray = aad(
        when (purpose) { EnvelopePurpose.SEED -> DOMAIN_SEED; EnvelopePurpose.PIN -> DOMAIN_PIN; EnvelopePurpose.HW -> DOMAIN_HW },
        header(),
    )

    /** H = bytes [0, 137) — bound into every AAD domain and into the HKDF context of the PIN layer. */
    override fun header(): ByteArray = headerOf(vid, mid, materialKind, derivationProfile, accountIndex, pub, kdfParams, salt, wSalt, alias, kekGeneration, authMode, materialLength)

    override fun encode(): ByteArray {
        val out = ByteArray(totalSize(materialLength))
        var o = 0
        fun put(b: ByteArray) { b.copyInto(out, o); o += b.size }
        put(header()); put(sN); put(u32(sCt.size.toLong())); put(sCt); put(dN); put(hIv); put(u16(hCt.size)); put(hCt)
        check(o == out.size)
        return out
    }

    companion object {
        const val VERSION = 0x02
        /** Suite 0x01 = Argon2id v1.3 → HKDF-SHA-256 → AES-256-GCM, hardware layer AES-256-GCM (Android Keystore). */
        const val SUITE = 0x01
        const val SCHEMA = 0x02
        const val KDF_ARGON2ID_V13 = 0x01
        /** Generation written for a vault's first KEK. A rotation writes the next generation (see below). */
        const val KEK_GENERATION = 0x01
        /** Lowest KEK generation this build reads (a vault that never rotated). */
        const val MIN_KEK_GENERATION = 0x01
        /**
         * Highest KEK generation this build reads. Deliberately bounded (strict-parser allowlist, like
         * VERSION/SUITE/SCHEMA): only one rotation per vault lifetime is supported until a future format
         * revision raises the cap. A rotation past the cap is refused, never silently accepted.
         */
        const val MAX_KEK_GENERATION = 0x02
        const val HEADER_LEN = 137
        const val HW_CT_LEN = 64
        val MIN_SIZE = totalSize(16)
        val MAX_SIZE = totalSize(64)

        val DOMAIN_SEED = "lock-local-seed-v2".toByteArray(Charsets.US_ASCII)
        val DOMAIN_PIN = "lock-local-pin-v2".toByteArray(Charsets.US_ASCII)
        val DOMAIN_HW = "lock-local-hw-v2".toByteArray(Charsets.US_ASCII)

        fun totalSize(materialLength: Int) = HEADER_LEN + 12 + 4 + (materialLength + 16) + 12 + 12 + 2 + HW_CT_LEN

        fun aad(domain: ByteArray, header: ByteArray): ByteArray = domain + byteArrayOf(0) + header

        fun headerOf(
            vaultId: ByteArray, materialId: ByteArray, kind: Int, profile: Int, account: Int, pubkey: ByteArray,
            kdf: Argon2Params, pinSalt: ByteArray, wrapSalt: ByteArray, aliasId: ByteArray, kekGen: Int, authMode: Int,
            materialLength: Int,
        ): ByteArray {
            val h = ByteArray(HEADER_LEN)
            LocalEnvelope.MAGIC.copyInto(h, 0); h[4] = VERSION.toByte(); h[5] = SUITE.toByte()
            vaultId.copyInto(h, 6); materialId.copyInto(h, 22)
            h[38] = kind.toByte(); h[39] = SCHEMA.toByte(); h[40] = profile.toByte()
            u32(account.toLong() and 0xffffffffL).copyInto(h, 41)
            pubkey.copyInto(h, 45)
            h[77] = KDF_ARGON2ID_V13.toByte(); u32(kdf.memoryKiB.toLong()).copyInto(h, 78)
            h[82] = kdf.iterations.toByte(); h[83] = kdf.parallelism.toByte()
            pinSalt.copyInto(h, 84); wrapSalt.copyInto(h, 100); aliasId.copyInto(h, 116)
            h[132] = kekGen.toByte(); h[133] = authMode.toByte(); h[134] = 0
            u16(materialLength).copyInto(h, 135)
            return h
        }

        private fun validateFields(kind: Int, profile: Int, account: Long, kekGen: Int, auth: Int, flags: Int, len: Int) {
            when (kind) {
                LocalEnvelope.KIND_BIP39 -> {
                    if (profile != 0x01 && profile != 0x02) fail(EnvelopeError.BAD_DERIVATION_PROFILE)
                    if (account > 0x7fffffffL) fail(EnvelopeError.BAD_ACCOUNT_INDEX)
                    if (len !in LocalEnvelope.BIP39_LENGTHS) fail(EnvelopeError.BAD_MATERIAL_LENGTH)
                }
                LocalEnvelope.KIND_KEYPAIR -> {
                    if (profile != 0) fail(EnvelopeError.BAD_DERIVATION_PROFILE)
                    if (account != 0L) fail(EnvelopeError.BAD_ACCOUNT_INDEX)
                    if (len != LocalEnvelope.KEYPAIR_LENGTH) fail(EnvelopeError.BAD_MATERIAL_LENGTH)
                }
                else -> fail(EnvelopeError.BAD_MATERIAL_KIND)
            }
            if (kekGen !in MIN_KEK_GENERATION..MAX_KEK_GENERATION) fail(EnvelopeError.BAD_KEK_GENERATION)
            if (auth != LocalEnvelope.AUTH_PIN_ONLY && auth != LocalEnvelope.AUTH_PIN_BIOMETRIC) fail(EnvelopeError.BAD_AUTH_MODE)
            if (flags != 0) fail(EnvelopeError.UNKNOWN_FLAGS)
        }

        private fun fail(e: EnvelopeError): Nothing = throw EnvelopeFormatException(e)

        /** Strict parse. Order: size window → magic → version → suite/schema → fields → exact size → inner lengths. */
        fun parse(b: ByteArray): LocalEnvelopeV2 {
            if (b.size < MIN_SIZE || b.size > MAX_SIZE) fail(EnvelopeError.BAD_SIZE)
            for (i in 0 until 4) if (b[i] != LocalEnvelope.MAGIC[i]) fail(EnvelopeError.BAD_MAGIC)
            if (b[4].toInt() and 0xff != VERSION) fail(EnvelopeError.UNSUPPORTED_VERSION)
            if (b[5].toInt() and 0xff != SUITE) fail(EnvelopeError.BAD_SUITE)
            if (b[39].toInt() and 0xff != SCHEMA) fail(EnvelopeError.BAD_SCHEMA)
            val kind = b[38].toInt() and 0xff
            val profile = b[40].toInt() and 0xff
            val account = getU32(b, 41)
            if (b[77].toInt() and 0xff != KDF_ARGON2ID_V13) fail(EnvelopeError.BAD_KDF_PROFILE)
            val mem = getU32(b, 78)
            val iter = b[82].toInt() and 0xff
            val lanes = b[83].toInt() and 0xff
            if (mem > Int.MAX_VALUE || !Argon2Params.isAcceptable(mem.toInt(), iter, lanes)) fail(EnvelopeError.BAD_KDF_PROFILE)
            val kekGen = b[132].toInt() and 0xff
            val auth = b[133].toInt() and 0xff
            val flags = b[134].toInt() and 0xff
            val len = getU16(b, 135)
            validateFields(kind, profile, account, kekGen, auth, flags, len)
            if (b.size != totalSize(len)) fail(EnvelopeError.LENGTH_MISMATCH)
            if (getU32(b, 149) != (len + 16).toLong()) fail(EnvelopeError.LENGTH_MISMATCH)
            var o = 153
            val seedCt = b.copyOfRange(o, o + len + 16); o += len + 16
            val dN = b.copyOfRange(o, o + 12); o += 12
            val hIv = b.copyOfRange(o, o + 12); o += 12
            if (getU16(b, o) != HW_CT_LEN) fail(EnvelopeError.LENGTH_MISMATCH); o += 2
            val hCt = b.copyOfRange(o, o + HW_CT_LEN); o += HW_CT_LEN
            check(o == b.size)
            return LocalEnvelopeV2(
                b.copyOfRange(6, 22), b.copyOfRange(22, 38), kind, profile, account.toInt(), b.copyOfRange(45, 77),
                Argon2Params(mem.toInt(), iter, lanes), b.copyOfRange(84, 100), b.copyOfRange(100, 116),
                b.copyOfRange(116, 132), kekGen, auth, len, b.copyOfRange(137, 149), seedCt, dN, hIv, hCt,
            )
        }

        private fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        private fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
        private fun getU32(b: ByteArray, o: Int): Long =
            ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)
        private fun getU16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
    }
}
