package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.LocalEnvelopeV2
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H-02 regression (TDD — RED on 5.12.0, must turn GREEN with the fix): there is no API or flow to
 * change the PIN (would need a new `pinSalt` + re-seal of every envelope) nor to rotate the KEK
 * (new `aliasId`, re-wrap of every `dek_pin_blob`, bump `kek_gen`). A grep for
 * `changePin|rotateKek|rekey|rewrap` over `custody/local` + `app` finds zero functions, and any
 * `kek_gen != 0x01` is rejected by the LWLE v2 parser — so a leaked PIN or a compromised /
 * invalidated KEK is persistent and irrevocable except by deleting the vault and restoring by phrase.
 *
 * Assumed fix shape (see REPORT.md): `LocalSecureProvider` gains `changePin(session, oldPin, newPin)`
 * and `rotateKek(session)`, and the v2 parser accepts the next KEK generation (`0x02`).
 * The two reflective tests below try the documented contract; if the fix lands with a different
 * signature, adapt the invocation to the final contract — the assertions on the *effect* stay.
 */
class H02PinChangeKekRotationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private val pin = "483917"
    private val newPin = "739164"
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun provider(root: File = tmp.root) = LocalSecureProvider(root, kek, clock)
    private fun envFile(id: String, root: File = tmp.root) = File(root, "envelopes/$id.lwle")

    private fun create(p: LocalSecureProvider): WalletInfo =
        PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id); kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun unlockOk(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult.Success =
        unlock(p, id, pinText) as UnlockResult.Success

    private fun words(r: UnlockResult.Success): String =
        r.session.use { it.words().joinToString(" ") { String(c) } }

    /** (3a) There must be an API to change the PIN. */
    @Test fun changePinApiMustExist() {
        assertTrue(
            "H-02: LocalSecureProvider has no changePin API — a leaked/observed PIN can never be " +
                "changed (only delete the vault and restore by phrase)",
            LocalSecureProvider::class.java.declaredMethods.any { it.name == "changePin" },
        )
    }

    /** (3b) There must be an API to rotate the KEK. */
    @Test fun rotateKekApiMustExist() {
        assertTrue(
            "H-02: LocalSecureProvider has no rotateKek API — a compromised/invalidated KEK can " +
                "never be rotated (only delete the vault and restore by phrase)",
            LocalSecureProvider::class.java.declaredMethods.any { it.name == "rotateKek" },
        )
    }

    /**
     * (3c) The LWLE v2 parser must accept the next KEK generation: today any `kek_gen != 0x01`
     * fails with BAD_KEK_GENERATION, so the reserved rotation field is unusable.
     */
    @Test fun kekGenerationTwoMustBeParseable() {
        val p = provider(); val w = create(p)
        val bytes = envFile(w.id).readBytes()
        val rotated = bytes.copyOf(); rotated[132] = 0x02 // kek_gen byte in the v2 header
        val parsed = runCatching { EnvelopeCodec.parse(rotated) }.getOrNull()
        assertNotNull("H-02: a v2 envelope with kek_gen 0x02 must parse (rotation needs a new generation)", parsed)
        assertEquals(0x02, (parsed as LocalEnvelopeV2).kekGeneration)
        assertEquals(2, parsed.version)
    }

    /**
     * (3d) Tries to change the PIN and checks the effect: the old PIN must stop opening the vault,
     * the new PIN must open it, and the envelope must carry a fresh `pinSalt` (full re-seal).
     * Fails on 5.12.0: there is no changePin to call.
     */
    @Test fun changePinMustInvalidateTheOldPin() {
        val p = provider(); val w = create(p)
        val session = unlockOk(p, w.id).session
        val before = EnvelopeCodec.parse(envFile(w.id).readBytes())
        val method = LocalSecureProvider::class.java.declaredMethods.firstOrNull { it.name == "changePin" }
            ?: fail("H-02: no changePin API — the PIN cannot be changed")
        method.isAccessible = true
        try {
            method.invoke(p, session, pin.toCharArray(), newPin.toCharArray())
        } catch (e: Exception) {
            fail(
                "H-02: changePin exists but does not accept the documented contract " +
                    "(UnlockedWallet, CharArray oldPin, CharArray newPin): ${e.cause ?: e}. " +
                    "Adapt this invocation to the final signature.",
            )
        }
        assertTrue(
            "H-02: the old PIN must stop opening the vault after a PIN change",
            unlock(p, w.id, pin) is UnlockResult.Failed,
        )
        val opened = unlockOk(p, w.id, newPin)
        assertEquals(spec, words(opened))
        val after = EnvelopeCodec.parse(envFile(w.id).readBytes())
        assertFalse(
            "H-02: a PIN change must re-seal with a fresh pinSalt (not reuse the old one)",
            before.pinSalt().contentEquals(after.pinSalt()),
        )
        session.close()
    }

    /**
     * (3e) Tries to rotate the KEK and checks the effect: the envelope must advance to
     * `kek_gen 0x02` under a fresh alias, the old KEK alias must be deleted, and the wallet must
     * still open with the same PIN. Fails on 5.12.0: there is no rotateKek to call.
     */
    @Test fun rotateKekMustAdvanceTheGeneration() {
        val p = provider(); val w = create(p)
        val before = EnvelopeCodec.parse(envFile(w.id).readBytes()) as LocalEnvelopeV2
        assertEquals(0x01, before.kekGeneration)
        val session = unlockOk(p, w.id).session
        val method = LocalSecureProvider::class.java.declaredMethods.firstOrNull { it.name == "rotateKek" }
            ?: fail("H-02: no rotateKek API — the KEK cannot be rotated")
        method.isAccessible = true
        try {
            method.invoke(p, session)
        } catch (e: Exception) {
            fail(
                "H-02: rotateKek exists but does not accept the documented contract " +
                    "(UnlockedWallet): ${e.cause ?: e}. Adapt this invocation to the final signature.",
            )
        }
        val after = EnvelopeCodec.parse(envFile(w.id).readBytes()) as LocalEnvelopeV2
        assertEquals("H-02: rotation must advance kek_gen to 0x02", 0x02, after.kekGeneration)
        assertFalse(
            "H-02: rotation must use a fresh KEK alias (a Keystore key cannot change in place)",
            before.aliasId().contentEquals(after.aliasId()),
        )
        assertFalse("H-02: the old KEK alias must be deleted on rotation", kek.exists(before.aliasId()))
        assertEquals("H-02: the wallet must still open with the same PIN after rotation", spec, words(unlockOk(p, w.id)))
        session.close()
    }

    /**
     * Characterization (PASSES on 5.12.0 by design): documents the current H-02 reality — the vault
     * PIN is immutable through the public API, so a second wallet sealed from a PIN session still
     * opens with the original PIN only. This test must keep passing after the fix (sealing from a
     * PIN session is unchanged by adding a changePin flow).
     */
    @Test fun sealingAnotherWalletStillUsesTheOriginalPin() {
        val p = provider(); val first = create(p)
        val v = unlockOk(p, first.id).session.use { it.pinVerification() }
        val second = PendingMaterial.generate(12).use { m ->
            val t = p.beginSealExisting(); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Segunda", verification = v)
        }
        assertTrue(unlock(p, second.id, pin) is UnlockResult.Success)
        assertTrue(
            "no PIN change exists: a different PIN must not open a wallet sealed from this vault",
            unlock(p, second.id, newPin) is UnlockResult.Failed,
        )
    }
}
