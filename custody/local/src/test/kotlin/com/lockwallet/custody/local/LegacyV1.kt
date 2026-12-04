package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.envelope.LocalEnvelope
import com.lockwallet.custody.local.envelope.SealRandomness
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.Pin
import java.io.File

/**
 * Test helper that rewrites a freshly sealed wallet as a genuine 5.x LWLE v1 envelope (same ids, same KEK
 * alias, same material) so the upgrade path is exercised against the legacy writer kept for this purpose.
 */
internal object LegacyV1 {
    fun downgrade(
        root: File,
        kek: FakeKekStore,
        walletId: String,
        pin: String,
        phrase: String,
        profile: Int = LocalEnvelope.KDF_OWASP_V1,
    ): File {
        kek.biometricsPresented = 1
        val file = File(root, "envelopes/$walletId.lwle")
        val original = EnvelopeCodec.parse(file.readBytes())
        PendingMaterial.fromPhrase(phrase.toCharArray()).use { material ->
            val pinKey = Pin.encode(pin.toCharArray()).use { EnvelopeCrypto.derivePinKey(it, original.pinSalt(), profile) }
            material.copySecret().use { secret ->
                val legacy = EnvelopeCrypto.seal(
                    original.vaultId(), original.materialId(), original.materialKind, original.derivationProfile,
                    original.accountIndex, original.expectedPubkey(), original.pinSalt(), original.aliasId(),
                    original.authMode, secret, pinKey,
                    SealRandomness(ByteArray(32) { 0x31 }, ByteArray(12) { 0x41 }, ByteArray(12) { 0x51 }),
                    kek.encryptor(original.aliasId()),
                    profile,
                )
                file.writeBytes(legacy.encode())
            }
            pinKey.close()
        }
        return file
    }
}
