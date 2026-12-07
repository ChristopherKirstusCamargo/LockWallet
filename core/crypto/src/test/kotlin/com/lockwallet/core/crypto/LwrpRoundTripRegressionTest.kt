package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpHeader
import com.lockwallet.core.crypto.lwrp.LwrpKdfProfile
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import com.lockwallet.core.crypto.lwrp.MaterialKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * LWRP format round-trip tests (item 7 of the TST4 brief: export → restore preserves the phrase).
 *
 * These are COMPATIBILITY GUARDS, not RED tests: they are GREEN on 5.12.0 and must stay green
 * through the v5.13.0 remediation. Their job is to prove that the fixes for M-30/M-32/L-47/L-57
 * do not break the backup format — a sealed package still opens to the same material and the
 * same public key, for every supported entropy size, for imported keypairs, with a generated
 * password, and across the v1 → v2 migration path.
 */
class LwrpRoundTripRegressionTest {

    private val strongPassword = "a sufficiently strong backup password".toCharArray()

    private fun pubkeyFor(entropy: ByteArray, profile: DerivationProfile, index: Int): ByteArray {
        val words = Bip39.entropyToMnemonic(entropy)
        try {
            return Bip39.mnemonicToSeed(words).use { seed ->
                seed.withBytes { s ->
                    Slip10Ed25519.deriveSolanaKey(s, profile, index).use { it.publicKey() }
                }
            }
        } finally {
            words.wipe()
        }
    }

    /** Every supported BIP-39 entropy size (12/15/18/21/24 words) round-trips byte-identically. */
    @Test
    fun allEntropySizesRoundTrip() {
        for (size in listOf(16, 20, 24, 28, 32)) {
            val entropy = ByteArray(size) { ((it * 7 + 3) and 0xff).toByte() }
            val pubkey = pubkeyFor(entropy, DerivationProfile.PRIMARY, 0)
            LwrpPayload.bip39(entropy, DerivationProfile.PRIMARY, 0, pubkey).use { payload ->
                val file = LwrpCipher.seal(payload, strongPassword)
                assertEquals(LwrpHeader.VERSION_STRONG, file[4])
                assertEquals(LwrpKdfProfile.STRONG_V2, LwrpHeader.parseFile(file).kdf)
                LwrpCipher.open(file, strongPassword).use { opened ->
                    assertEquals(MaterialKind.BIP39_ENTROPY, opened.kind)
                    assertArrayEquals(entropy, opened.material.withBytes { it.copyOf() })
                    assertArrayEquals(pubkey, opened.expectedPubkey())
                    assertEquals(0, opened.accountIndex)
                    // The restored material re-derives the same words (the phrase is preserved).
                    val words = Bip39.entropyToMnemonic(opened.material.withBytes { it.copyOf() })
                    try {
                        assertEquals(entropy.size * 3 / 4, String(words).split(' ').size)
                    } finally {
                        words.wipe()
                    }
                }
            }
        }
    }

    /** An imported Ed25519 keypair (64 B) round-trips, including its public key. */
    @Test
    fun importedKeypairRoundTrips() {
        val secret = ByteArray(32) { ((it * 11 + 5) and 0xff).toByte() }
        val pubkey = Slip10Ed25519.publicKeyOf(secret)
        val material = secret + pubkey
        LwrpPayload.keypair(material, pubkey).use { payload ->
            val file = LwrpCipher.seal(payload, strongPassword)
            LwrpCipher.open(file, strongPassword).use { opened ->
                assertEquals(MaterialKind.IMPORTED_ED25519_KEYPAIR, opened.kind)
                assertArrayEquals(material, opened.material.withBytes { it.copyOf() })
                assertArrayEquals(pubkey, opened.expectedPubkey())
            }
        }
    }

    /** The generated 8-word password (88 bits) seals and opens a 24-word wallet. */
    @Test
    fun generatedPasswordRoundTrips() {
        val entropy = ByteArray(32) { ((it * 13 + 1) and 0xff).toByte() }
        val pubkey = pubkeyFor(entropy, DerivationProfile.PRIMARY, 0)
        val pw = LwrpCipher.generatePassword()
        try {
            LwrpPayload.bip39(entropy, DerivationProfile.PRIMARY, 0, pubkey).use { payload ->
                val file = LwrpCipher.seal(payload, pw)
                assertEquals(110 + 32, file.size)
                LwrpCipher.open(file, pw).use { opened ->
                    assertArrayEquals(entropy, opened.material.withBytes { it.copyOf() })
                    assertArrayEquals(pubkey, opened.expectedPubkey())
                }
            }
        } finally {
            pw.fill('\u0000')
        }
    }

    /** A legacy v1 fixture opens, re-seals as v2, and re-opens with identical material (L-47 migration path). */
    @Test
    fun legacyV1FixtureMigratesToV2AndRoundTrips() {
        val o = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases")[0].asJsonObject
        val file = o["file_hex"].asString.hex()
        val pw = o["password"].asString.toCharArray()
        assertEquals(LwrpHeader.VERSION, file[4])
        LwrpCipher.open(file, pw).use { opened ->
            val resealed = LwrpCipher.seal(opened, strongPassword)
            assertEquals(LwrpHeader.VERSION_STRONG, resealed[4])
            LwrpCipher.open(resealed, strongPassword).use { reopened ->
                assertArrayEquals(
                    o["material_hex"].asString.hex(),
                    reopened.material.withBytes { it.copyOf() },
                )
                assertArrayEquals(o["pubkey_hex"].asString.hex(), reopened.expectedPubkey())
            }
        }
    }

    /** The three oracle fixtures (12W, 24W, keypair) open with the exact recorded material. */
    @Test
    fun oracleFixturesOpenWithExactMaterial() {
        val cases = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases")
        assertEquals(3, cases.size())
        for (o in cases.map { it.asJsonObject }) {
            val file = o["file_hex"].asString.hex()
            LwrpCipher.open(file, o["password"].asString.toCharArray()).use { p ->
                assertArrayEquals(o["material_hex"].asString.hex(), p.material.withBytes { it.copyOf() })
                assertArrayEquals(o["pubkey_hex"].asString.hex(), p.expectedPubkey())
                assertEquals(o["account_index"].asInt, p.accountIndex)
            }
        }
    }
}
