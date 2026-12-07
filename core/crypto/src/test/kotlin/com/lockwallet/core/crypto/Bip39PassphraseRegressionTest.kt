package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpError
import com.lockwallet.core.crypto.lwrp.LwrpFormatException
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * M-30 regression tests (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * Finding: the production restore path derives the seed with an EMPTY BIP-39 passphrase
 * ([Bip39.mnemonicToSeed] → `seed(mnemonic, CharArray(0))`; `PendingMaterial.seed()` uses the
 * same call), while [Bip39.mnemonicToSeedWithPassphrase] is `internal` and exercised only by
 * test vectors. A mnemonic created in another wallet WITH a passphrase therefore restores
 * silently to a different, empty address. The only mitigation today is a dismissible on-screen
 * notice (`BIP39_PASSPHRASE_UNSUPPORTED`); nothing blocks or confirms the flow.
 *
 * The RED test below ([passphraseWalletRestoreMustDerivePassphraseAddress]) asserts the strict
 * contract: restoring the official vector mnemonic with passphrase "TREZOR" must reach the
 * passphrase-derived Solana address. It fails on 5.12.0 because the only public seed API
 * ignores the passphrase. The fix is to thread a passphrase through restore
 * (`submitRestore` → `PendingMaterial.fromPhrase` → a public passphrase-aware seed API) and
 * update this test's call site to the new API. If the remediation instead decides that
 * passphrase restores must be REFUSED loudly (never silently opened), update this test to
 * assert refusal instead of asserting the passphrase address.
 *
 * The other tests pin the diagnosis so the fix cannot silently change it, and guard the LWRP
 * side: a payload whose expected pubkey is the passphrase-derived key must never be sealed
 * as if it matched the empty-passphrase derivation ([lwrpRefusesPassphraseDerivedPubkey]).
 */
class Bip39PassphraseRegressionTest {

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

    /** RED on 5.12.0: the public restore derivation ignores the passphrase. */
    @Test
    fun passphraseWalletRestoreMustDerivePassphraseAddress() {
        val expected = solanaPrimary0(trezorSeed)
        // The passphrase-aware derivation is the reference: it matches the official vector.
        Bip39.mnemonicToSeedWithPassphrase(mnemonic.toCharArray(), "TREZOR".toCharArray()).use { s ->
            s.withBytes { assertArrayEquals("official vector seed (passphrase TREZOR)", trezorSeed, it) }
        }
        // The only public seed API is what restore uses today. After the M-30 fix, the restore
        // path must be passphrase-aware, so this must equal the passphrase-derived address.
        Bip39.mnemonicToSeed(mnemonic.toCharArray()).use { s ->
            val restored = s.withBytes { solanaPrimary0(it) }
            assertArrayEquals(
                "M-30: restore of a passphrase-protected mnemonic must reach the passphrase address, " +
                    "not silently open the empty-passphrase address",
                expected,
                restored,
            )
        }
    }

    /** Pins the diagnosis: the public seed API is exactly the EMPTY-passphrase derivation. */
    @Test
    fun publicSeedApiIsEmptyPassphraseDerivation() {
        Bip39.mnemonicToSeed(mnemonic.toCharArray()).use { s ->
            s.withBytes { assertArrayEquals("mnemonicToSeed == PBKDF2(mnemonic, \"mnemonic\")", jdkSeed(""), it) }
        }
    }

    /** The two derivations diverge: same mnemonic, different wallet. This is the silent error. */
    @Test
    fun passphraseAndEmptyPassphraseDerivationsDiffer() {
        val empty = Bip39.mnemonicToSeed(mnemonic.toCharArray()).use { s -> s.withBytes { solanaPrimary0(it) } }
        val withPassphrase = Bip39.mnemonicToSeedWithPassphrase(mnemonic.toCharArray(), "TREZOR".toCharArray())
            .use { s -> s.withBytes { solanaPrimary0(it) } }
        assertFalse("empty- and TREZOR-passphrase derivations must differ", empty.contentEquals(withPassphrase))
        assertFalse("seeds must differ", jdkSeed("").contentEquals(trezorSeed))
    }

    /**
     * Guard (GREEN on 5.12.0, must stay green): LWRP payload verification re-derives with the
     * empty passphrase, so a payload whose expected pubkey is the passphrase-derived key is
     * REFUSED at seal time ([LwrpError.PUBKEY_MISMATCH]) instead of being sealed into a backup
     * that would open to the wrong address. The M-30 fix must keep this fail-closed: LWRP must
     * never silently seal a payload whose pubkey does not match the derivation it will use on open.
     */
    @Test
    fun lwrpRefusesPassphraseDerivedPubkeyInsteadOfSilentlySealingWrongOne() {
        val entropy = vector[0].asString.hex()
        val passphrasePubkey = solanaPrimary0(trezorSeed)
        LwrpPayload.bip39(entropy, DerivationProfile.PRIMARY, 0, passphrasePubkey).use { payload ->
            val err = runCatching {
                LwrpCipher.seal(payload, "a sufficiently strong backup password".toCharArray())
            }.exceptionOrNull()
            assertTrue("seal must refuse the mismatched pubkey, got: $err", err is LwrpFormatException)
            assertEquals(LwrpError.PUBKEY_MISMATCH, (err as LwrpFormatException).error)
        }
    }
}
