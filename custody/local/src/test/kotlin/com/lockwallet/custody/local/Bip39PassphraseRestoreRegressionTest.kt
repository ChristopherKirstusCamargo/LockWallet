package com.lockwallet.custody.local

import com.lockwallet.core.crypto.DerivationProfile
import com.lockwallet.core.crypto.Slip10Ed25519
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * M-30 regression tests at the production restore seam (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * The restore path is `AppController.submitRestore(PHRASE)` → `PendingMaterial.fromPhrase` →
 * `PendingMaterial.seed()` → `Bip39.mnemonicToSeed` (EMPTY passphrase, always). There is no
 * passphrase input anywhere in the restore UI; the only mitigation is the dismissible
 * `BIP39_PASSPHRASE_UNSUPPORTED` notice. The companion core test
 * (`Bip39PassphraseRegressionTest`) covers the same finding at the [Bip39] API level; this
 * file proves it end-to-end through the object the app actually seals.
 *
 * The RED test ([passphraseWalletRestoreMustReachPassphraseAddress]) asserts the strict
 * contract using the official Trezor vector mnemonic with passphrase "TREZOR": the restored
 * PRIMARY/0 address must be the passphrase-derived address. It fails on 5.12.0 because
 * restore derives with the empty passphrase. The fix is to thread a passphrase through
 * restore; if the remediation instead decides passphrase restores must be REFUSED loudly,
 * update this test to assert refusal instead of asserting the passphrase address.
 */
class Bip39PassphraseRestoreRegressionTest {

    /** Official Trezor vector #1: entropy 0x00…00, passphrase "TREZOR". */
    private val vector = Fixtures.json("bip39-trezor-vectors.json").getAsJsonArray("english")[0].asJsonArray
    private val mnemonic: String = vector[1].asString
    private val trezorSeed: ByteArray = vector[2].asString.hex()

    private fun jdkSeed(passphrase: String): ByteArray {
        val spec = PBEKeySpec(mnemonic.toCharArray(), ("mnemonic$passphrase").toByteArray(), 2048, 512)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512", "SunJCE").generateSecret(spec).encoded
    }

    private fun solanaPrimary0(seed: ByteArray): ByteArray =
        Slip10Ed25519.deriveSolanaKey(seed, DerivationProfile.PRIMARY, 0).use { it.publicKey() }

    /** RED on 5.12.0: restore silently opens the empty-passphrase address. */
    @Test
    fun passphraseWalletRestoreMustReachPassphraseAddress() {
        val expected = solanaPrimary0(trezorSeed)
        PendingMaterial.fromPhrase(mnemonic.toCharArray()).use { restored ->
            val address = restored.account(AccountProfile.PRIMARY, 0).address.toByteArray()
            assertArrayEquals(
                "M-30: restoring a mnemonic created with a passphrase must reach the " +
                    "passphrase-protected address, not silently open another (empty) address",
                expected,
                address,
            )
        }
    }

    /** Pins the diagnosis: the restored address is exactly the EMPTY-passphrase derivation. */
    @Test
    fun restoreAddressMatchesEmptyPassphraseDerivation() {
        val expected = solanaPrimary0(jdkSeed(""))
        PendingMaterial.fromPhrase(mnemonic.toCharArray()).use { restored ->
            assertArrayEquals(
                expected,
                restored.account(AccountProfile.PRIMARY, 0).address.toByteArray(),
            )
        }
    }

    /** The passphrase-derived address is genuinely different — the user would see an empty wallet. */
    @Test
    fun passphraseAddressDiffersFromRestoredAddress() {
        val withPassphrase = solanaPrimary0(trezorSeed)
        val empty = solanaPrimary0(jdkSeed(""))
        assertFalse(withPassphrase.contentEquals(empty))
        // Sanity: the fixture seed is the TREZOR-passphrase seed.
        assertArrayEquals(trezorSeed, jdkSeed("TREZOR"))
        assertEquals(24, Fixtures.json("bip39-trezor-vectors.json").getAsJsonArray("english").size())
    }
}
