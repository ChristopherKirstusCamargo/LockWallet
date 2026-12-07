package com.lockwallet.custody.local.envelope

import com.lockwallet.core.crypto.Argon2Params
import com.lockwallet.core.crypto.Argon2id
import com.lockwallet.core.crypto.Hkdf
import com.lockwallet.core.crypto.DerivationProfile
import com.lockwallet.core.crypto.KdfProfile
import com.lockwallet.core.crypto.SecretBytes
import com.lockwallet.core.crypto.aead.AeadAuthenticationException
import com.lockwallet.core.crypto.aead.AesGcm
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import com.lockwallet.core.crypto.wipe
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KekOperation
import java.security.MessageDigest

/** Wrong PIN, tampered ciphertext and wrong vault are indistinguishable by design (ADR 0002). */
class EnvelopeAuthException : Exception("envelope could not be opened")

/** Inputs that are random in production and fixed in regression vectors. */
class SealRandomness(val dek: ByteArray, val seedNonce: ByteArray, val dekPinNonce: ByteArray) {
    init { require(dek.size == 32 && seedNonce.size == 12 && dekPinNonce.size == 12) }
    fun wipe() { dek.wipe() }
}

/** Same, for LWLE v2: adds the per-envelope HKDF salt that makes the PIN-layer key unique to this file instance. */
class SealRandomnessV2(val dek: ByteArray, val seedNonce: ByteArray, val dekPinNonce: ByteArray, val wrapSalt: ByteArray) {
    init { require(dek.size == 32 && seedNonce.size == 12 && dekPinNonce.size == 12 && wrapSalt.size == 16) }
    fun wipe() { dek.wipe() }
}

/**
 * ADR 0001 / ADR 0024 hierarchy: material --AES-GCM(DEK)--> seed_ct; DEK --AES-GCM(wrap_key)--> dek_pin;
 * dek_pin --Keystore AES-GCM(KEK)--> dek_pin_blob. Distinct AAD domains, all bound to header H.
 *  v1: wrap_key = Argon2id(PIN) used directly (legacy, read-only except for the upgrade path).
 *  v2: wrap_key = HKDF-SHA-256(ikm = Argon2id(PIN), salt = wrap_salt, info = label ‖ SHA-256(H)).
 */
object EnvelopeCrypto {
    private val WRITE_KDF = KdfProfile.STRONG_V2
    private val WRAP_INFO = "LockWallet/LWLE/v2/pin-wrap\u0000".toByteArray(Charsets.US_ASCII)

    /** v1 derivation (profile id from the legacy header). Kept for legacy files and the independent oracle vectors. */
    fun derivePinKey(pinAscii: SecretBytes, salt: ByteArray, kdfProfileId: Int = LocalEnvelope.KDF_STRONG_V2): SecretBytes {
        val profile = when (kdfProfileId) {
            LocalEnvelope.KDF_OWASP_V1 -> KdfProfile.OWASP_V1
            LocalEnvelope.KDF_STRONG_V2 -> WRITE_KDF
            else -> throw IllegalArgumentException("unsupported KDF profile")
        }
        return pinAscii.withBytes { Argon2id.derive(it, salt, profile) }
    }

    /** Argon2id master key for [params]; the session keeps this and derives one wrap key per envelope from it. */
    fun derivePinMaster(pinAscii: SecretBytes, salt: ByteArray, params: Argon2Params = Argon2Params.STRONG): SecretBytes =
        pinAscii.withBytes { Argon2id.derive(it, salt, params) }

    /** Master key as the envelope's own format needs it: derives from the header's cost (v2) or legacy profile (v1). */
    fun deriveMasterFor(env: StoredEnvelope, pinAscii: SecretBytes): SecretBytes =
        pinAscii.withBytes { Argon2id.derive(it, env.pinSalt(), env.kdfParams) }

    /** The key that actually wraps this envelope's DEK. v1: the master itself. v2: HKDF with per-file context. */
    fun wrapKey(env: StoredEnvelope, master: SecretBytes): SecretBytes =
        if (env is LocalEnvelopeV2) wrapKeyV2(master, env.wrapSalt(), env.header()) else master.copy()

    private fun wrapKeyV2(master: SecretBytes, wrapSalt: ByteArray, header: ByteArray): SecretBytes {
        val info = WRAP_INFO + MessageDigest.getInstance("SHA-256").digest(header)
        return Hkdf.sha256(master, wrapSalt, info, 32)
    }

    /** LWLE v1 seal. Production no longer writes v1; kept so legacy files can be produced for tests and vectors. */
    fun seal(
        vaultId: ByteArray, materialId: ByteArray, kind: Int, profile: Int, accountIndex: Int, expectedPubkey: ByteArray,
        pinSalt: ByteArray, aliasId: ByteArray, authMode: Int, material: SecretBytes, pinKey: SecretBytes,
        rnd: SealRandomness, kek: KekOperation, kdfProfileId: Int = LocalEnvelope.KDF_STRONG_V2,
    ): LocalEnvelope {
        val len = material.size
        val kdfProfile = when (kdfProfileId) {
            LocalEnvelope.KDF_OWASP_V1, LocalEnvelope.KDF_STRONG_V2 -> kdfProfileId
            else -> throw IllegalArgumentException("unsupported KDF profile")
        }
        val h = LocalEnvelope.headerOf(vaultId, materialId, kind, profile, accountIndex, expectedPubkey,
            kdfProfile, pinSalt, aliasId, authMode, len)
        SecretBytes.copyOf(rnd.dek).use { dek ->
            val seedCt = material.withBytes { AesGcm.encrypt(dek, rnd.seedNonce, LocalEnvelope.aad(LocalEnvelope.DOMAIN_SEED, h), it) }
            val dekPin = dek.withBytes { AesGcm.encrypt(pinKey, rnd.dekPinNonce, LocalEnvelope.aad(LocalEnvelope.DOMAIN_PIN, h), it) }
            val blob = kek.finish(LocalEnvelope.aad(LocalEnvelope.DOMAIN_HW, h), dekPin)
            val iv = kek.iv()
            // dek_pin is only ever persisted inside the KEK wrap (ADR 0001, E-23): offline PIN guessing needs the KEK.
            dekPin.wipe()
            return LocalEnvelope(vaultId, materialId, kind, profile, accountIndex, expectedPubkey, kdfProfile,
                pinSalt, aliasId, authMode, len, rnd.seedNonce, seedCt, rnd.dekPinNonce, iv, blob)
        }
    }

    /**
     * LWLE v2 seal (the only production write path). [master] is the Argon2id output for [params] and [pinSalt];
     * the PIN layer is keyed by HKDF over it, bound to this file's header and random wrap salt.
     * [kekGen] is the hardware-key generation the envelope belongs to: [LocalEnvelopeV2.KEK_GENERATION] for a
     * vault's first KEK, the next generation after a KEK rotation (H-02). Anything outside the parser's
     * accepted range is refused here too, so a seal can never write a file this build cannot read back.
     */
    fun sealV2(
        vaultId: ByteArray, materialId: ByteArray, kind: Int, profile: Int, accountIndex: Int, expectedPubkey: ByteArray,
        params: Argon2Params, pinSalt: ByteArray, aliasId: ByteArray, authMode: Int, material: SecretBytes,
        master: SecretBytes, rnd: SealRandomnessV2, kek: KekOperation,
        kekGen: Int = LocalEnvelopeV2.KEK_GENERATION,
    ): LocalEnvelopeV2 {
        require(kekGen in LocalEnvelopeV2.MIN_KEK_GENERATION..LocalEnvelopeV2.MAX_KEK_GENERATION) { "unsupported KEK generation" }
        val len = material.size
        val h = LocalEnvelopeV2.headerOf(vaultId, materialId, kind, profile, accountIndex, expectedPubkey, params, pinSalt,
            rnd.wrapSalt, aliasId, kekGen, authMode, len)
        SecretBytes.copyOf(rnd.dek).use { dek ->
            wrapKeyV2(master, rnd.wrapSalt, h).use { wrap ->
                val seedCt = material.withBytes { AesGcm.encrypt(dek, rnd.seedNonce, LocalEnvelopeV2.aad(LocalEnvelopeV2.DOMAIN_SEED, h), it) }
                val dekPin = dek.withBytes { AesGcm.encrypt(wrap, rnd.dekPinNonce, LocalEnvelopeV2.aad(LocalEnvelopeV2.DOMAIN_PIN, h), it) }
                try {
                    val blob = kek.finish(LocalEnvelopeV2.aad(LocalEnvelopeV2.DOMAIN_HW, h), dekPin)
                    val env = LocalEnvelopeV2(vaultId, materialId, kind, profile, accountIndex, expectedPubkey, params, pinSalt,
                        rnd.wrapSalt, aliasId, kekGen, authMode, len, rnd.seedNonce, seedCt,
                        rnd.dekPinNonce, kek.iv(), blob)
                    verifyEnvelope(env, dek, material, master, dekPin)
                    return env
                } finally {
                    dekPin.wipe()
                }
            }
        }
    }

    /** Opens the PIN-wrapped DEK so a verified legacy envelope can be re-encrypted in the current format. */
    fun unwrapDek(env: StoredEnvelope, dekPin: ByteArray, master: SecretBytes): SecretBytes {
        try {
            wrapKey(env, master).use { wrap ->
                val dek = AesGcm.decrypt(wrap, env.dekPinNonce(), env.aad(EnvelopePurpose.PIN), dekPin)
                if (dek.size != 32) { dek.close(); throw EnvelopeAuthException() }
                return dek
            }
        } catch (_: AeadAuthenticationException) {
            throw EnvelopeAuthException()
        }
    }

    /**
     * Builds a complete LWLE v2 envelope from a verified legacy one. Fresh DEK, fresh nonces and a fresh wrap salt
     * (nothing from the old ciphertext is reused); same material, wallet ids, KEK alias and PIN salt. The caller
     * supplies a fresh KEK encrypt operation and performs the file replacement only after this function has
     * generated and software-verified the whole envelope.
     */
    fun upgradeToV2(
        old: StoredEnvelope, material: SecretBytes, master: SecretBytes, kek: KekOperation, random: java.security.SecureRandom,
        params: Argon2Params = Argon2Params.STRONG,
    ): LocalEnvelopeV2 {
        val rnd = SealRandomnessV2(
            ByteArray(32).also(random::nextBytes), ByteArray(12).also(random::nextBytes),
            ByteArray(12).also(random::nextBytes), ByteArray(16).also(random::nextBytes),
        )
        try {
            return sealV2(old.vaultId(), old.materialId(), old.materialKind, old.derivationProfile, old.accountIndex,
                old.expectedPubkey(), params, old.pinSalt(), old.aliasId(), old.authMode, material, master, rnd, kek)
        } finally {
            rnd.wipe()
        }
    }

    /**
     * Re-seals a verified LWLE v2 envelope under a *different* KEK (H-01: legacy `PIN_ONLY` vaults migrate to
     * per-use `PIN_AND_BIOMETRIC`). Same vault, material, PIN salt and PIN master; fresh DEK, nonces and wrap
     * salt. The header changes (new `aliasId`, new `authMode`), so every layer is re-encrypted — the header
     * is the AAD of all three layers and the HKDF context of the PIN layer, so a bare re-wrap of `dek_pin`
     * would not be enough. `kekGen` is passed through from the caller (integration of H-01/H-02): the
     * migration preserves the vault's current generation instead of resetting it to `0x01`, so a gen-2
     * vault does not lose its one-rotation cap; the parser accepts `0x01..0x02`.
     * The caller must have opened [old] with [master] first (proving the PIN for this envelope) and supplies
     * one authorised encryptor for the new KEK; [sealV2] software-verifies the whole new envelope.
     * [master] must be the Argon2id output at the STRONG cost (the unlock session master), never the
     * envelope's own cost when that differs.
     */
    fun migrateKek(
        old: LocalEnvelopeV2, material: SecretBytes, master: SecretBytes, kek: KekOperation,
        newAliasId: ByteArray, random: java.security.SecureRandom, kekGen: Int = LocalEnvelopeV2.KEK_GENERATION,
    ): LocalEnvelopeV2 {
        require(newAliasId.size == 16) { "alias id" }
        require(!newAliasId.contentEquals(old.aliasId())) { "new KEK alias must differ" }
        val rnd = SealRandomnessV2(
            ByteArray(32).also(random::nextBytes), ByteArray(12).also(random::nextBytes),
            ByteArray(12).also(random::nextBytes), ByteArray(16).also(random::nextBytes),
        )
        try {
            return sealV2(old.vaultId(), old.materialId(), old.materialKind, old.derivationProfile, old.accountIndex,
                old.expectedPubkey(), Argon2Params.STRONG, old.pinSalt(), newAliasId,
                LocalEnvelope.AUTH_PIN_BIOMETRIC, material, master, rnd, kek, kekGen = kekGen)
        } finally {
            rnd.wipe()
        }
    }

    /** Full inner-layer read-back verification (PIN layer + seed layer + public key), independent of the file parser. */
    fun verifyEnvelope(env: StoredEnvelope, dek: SecretBytes, expectedMaterial: SecretBytes, master: SecretBytes, dekPin: ByteArray) {
        wrapKey(env, master).use { wrap ->
            AesGcm.decrypt(wrap, env.dekPinNonce(), env.aad(EnvelopePurpose.PIN), dekPin).use { recoveredDek ->
                val sameDek = recoveredDek.withBytes { got -> dek.withBytes { expected -> MessageDigest.isEqual(got, expected) } }
                if (recoveredDek.size != 32 || !sameDek) throw EnvelopeAuthException()
            }
        }
        val material = AesGcm.decrypt(dek, env.seedNonce(), env.aad(EnvelopePurpose.SEED), env.seedCt())
        material.use { recovered ->
            val matches = recovered.withBytes { got -> expectedMaterial.withBytes { want -> MessageDigest.isEqual(got, want) } }
            if (!matches || !pubkeyMatches(env, recovered)) throw EnvelopeAuthException()
        }
    }

    /** Step 1 (hardware): KEK-unwrap dek_pin_blob. Throws [KekException] (BAD_TAG ⇒ tampered). */
    fun unwrapHardware(env: StoredEnvelope, kek: KekOperation): ByteArray =
        kek.finish(env.aad(EnvelopePurpose.HW), env.hwCt())

    /** Step 2 (PIN): dek_pin → DEK → material, then pubkey re-derivation. Throws [EnvelopeAuthException]. */
    fun openWithPinKey(env: StoredEnvelope, dekPin: ByteArray, master: SecretBytes): SecretBytes {
        try {
            wrapKey(env, master).use { wrap ->
                AesGcm.decrypt(wrap, env.dekPinNonce(), env.aad(EnvelopePurpose.PIN), dekPin).use { dek ->
                    if (dek.size != 32) throw EnvelopeAuthException()
                    val material = AesGcm.decrypt(dek, env.seedNonce(), env.aad(EnvelopePurpose.SEED), env.seedCt())
                    if (material.size != env.materialLength || !pubkeyMatches(env, material)) {
                        material.close(); throw EnvelopeAuthException()
                    }
                    return material
                }
            }
        } catch (_: AeadAuthenticationException) {
            throw EnvelopeAuthException()
        }
    }

    /** Re-derives the public key from the material (BIP-39 checksum + SLIP-0010, or RFC 8032 keypair consistency). */
    fun pubkeyMatches(env: StoredEnvelope, material: SecretBytes): Boolean = try {
        val payload = material.withBytes { m ->
            if (env.materialKind == LocalEnvelope.KIND_BIP39) {
                LwrpPayload.bip39(m, DerivationProfile.ofId(env.derivationProfile)!!, env.accountIndex, env.expectedPubkey())
            } else {
                LwrpPayload.keypair(m, env.expectedPubkey())
            }
        }
        payload.use { it.verifyPublicKey() }
        true
    } catch (_: Exception) {
        false
    }
}
