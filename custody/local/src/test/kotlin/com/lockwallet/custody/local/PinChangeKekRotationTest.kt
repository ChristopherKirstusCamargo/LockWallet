package com.lockwallet.custody.local

import com.lockwallet.core.crypto.SecretBytes
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.envelope.EnvelopeError
import com.lockwallet.custody.local.envelope.EnvelopeFormatException
import com.lockwallet.custody.local.envelope.LocalEnvelopeV2
import com.lockwallet.custody.local.envelope.SealRandomnessV2
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.PinAttemptLimiter.Companion.HOUR
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H-02: PIN change (new pinSalt + re-seal of every envelope, current PIN required) and KEK rotation
 * (new alias, re-wrap of every dek_pin_blob, kek_gen 0x01 → 0x02). Covers both auth modes, cancel/rollback,
 * crash recovery at startup, the limiter-state carry-over, and the parser's new generation range.
 */
class PinChangeKekRotationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val bioKeys = FakeBioKeyStore()
    private val clock = FakeClock()
    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)
    private fun providerWithBio() = LocalSecureProvider(tmp.root, kek, clock, bioKeys = bioKeys)
    private val pin = "483917"
    private val newPin = "7294105" // 7 digits, non-trivial: also proves the registry pinLength moves
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun reason(block: () -> Unit) = (runCatching(block).exceptionOrNull() as CustodyException).reason

    private fun create(p: LocalSecureProvider, mode: AuthMode, phrase: String = spec) =
        PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            val t = p.beginNewVault(mode)
            kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }

    private fun createSecond(p: LocalSecureProvider, firstId: String, pinText: String = pin) =
        PendingMaterial.generate(24).use { other ->
            val verification = (unlock(p, firstId, pinText) as UnlockResult.Success).session.use { it.pinVerification() }
            val t = p.beginSealExisting()
            kek.biometricsPresented = 1
            p.seal(t, other, other.discover(1)[0], "Reserva", verification = verification)
        }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun words(r: UnlockResult): String = (r as UnlockResult.Success).session.use { s -> s.words().joinToString(" ") { String(it) } }

    private fun env(id: String): LocalEnvelopeV2 =
        EnvelopeCodec.parse(File(tmp.root, "envelopes/$id.lwle").readBytes()) as LocalEnvelopeV2

    private fun envBytes(id: String) = File(tmp.root, "envelopes/$id.lwle").readBytes()
    private fun prevFile(id: String) = File(tmp.root, "envelopes/$id.lwle.prev")
    private fun pendingFile() = File(tmp.root, "envelopes/kek-rotation.pending")

    /** Full PIN change for every wallet of the vault, driving the ticket flow as the UI would. */
    private fun changePin(p: LocalSecureProvider, session: UnlockedWallet, newPinText: String, walletIds: List<String>): Boolean {
        val plan = p.beginPinChange(session, newPinText.toCharArray())
        try {
            for (id in walletIds) {
                val wt = p.beginPinChangeWallet(plan, id)
                kek.biometricsPresented = 2
                if (!p.completePinChangeWallet(wt, session)) return false
            }
            return p.finishPinChange(plan)
        } catch (_: Exception) {
            return false
        } finally {
            plan.close() // idempotent: finish already closes it on the success path
        }
    }

    /** Full KEK rotation for every wallet of the vault. */
    private fun rotateKek(p: LocalSecureProvider, session: UnlockedWallet, walletIds: List<String>): Boolean {
        val plan = p.beginKekRotation(session)
        try {
            for (id in walletIds) {
                val wt = p.beginKekRotationWallet(plan, id)
                kek.biometricsPresented = 2
                if (!p.completeKekRotationWallet(wt, session)) return false
            }
            return p.finishKekRotation(plan)
        } catch (_: Exception) {
            return false
        } finally {
            plan.close() // idempotent: finish already closes it on the success path
        }
    }

    // ------------------------------------------------------------------ PIN change

    @Test fun pinOnlyChangeResealsWithNewSaltAndOldPinStopsWorking() {
        val p = provider()
        val first = create(p, AuthMode.PIN_ONLY)
        val second = createSecond(p, first.id)
        val oldSalt = env(first.id).pinSalt()
        val oldAlias = env(first.id).aliasId()
        val staleVerification = (unlock(p, first.id) as UnlockResult.Success).session.use { it.pinVerification() }

        val session = (unlock(p, first.id) as UnlockResult.Success).session
        assertTrue(changePin(p, session, newPin, listOf(first.id, second.id)))
        session.close()

        assertEquals(7, p.pinLength())
        assertNotEquals(oldSalt.hex(), env(first.id).pinSalt().hex())
        assertNotEquals(oldSalt.hex(), env(second.id).pinSalt().hex())
        assertArrayEquals("KEK and generation untouched by a PIN change", oldAlias, env(first.id).aliasId())
        assertEquals(1, env(first.id).kekGeneration)
        assertEquals(first.address.toBase58(), com.lockwallet.core.solana.SolanaPublicKey.of(env(first.id).expectedPubkey()).toBase58())
        assertFalse(prevFile(first.id).exists())
        assertFalse(prevFile(second.id).exists())
        assertEquals(spec, words(unlock(p, first.id, newPin)))
        assertEquals(24, (unlock(p, second.id, newPin) as UnlockResult.Success).session.use { it.words().size })
        assertTrue(unlock(p, first.id, pin) is UnlockResult.Failed)
        assertTrue(unlock(p, second.id, pin) is UnlockResult.Failed)

        // A PIN proof taken before the change is stale: sealing with it is refused.
        PendingMaterial.generate(24).use { other ->
            val t = p.beginSealExisting()
            assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.seal(t, other, other.discover(1)[0], "Terceira", verification = staleVerification) })
        }
        // The new PIN opens the vault from disk on a fresh instance (backwards-compatible read path).
        assertEquals(spec, words(unlock(provider(), first.id, newPin)))
    }

    @Test fun pinChangeRejectsSameWeakAndMalformedPins() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        (unlock(p, w.id) as UnlockResult.Success).session.use { s ->
            assertEquals(CustodyException.Reason.SAME_PIN, reason { p.beginPinChange(s, pin.toCharArray()) })
            assertEquals(CustodyException.Reason.WEAK_PIN, reason { p.beginPinChange(s, "123456".toCharArray()) })
            assertEquals(CustodyException.Reason.WEAK_PIN, reason { p.beginPinChange(s, "111111".toCharArray()) })
            assertEquals(CustodyException.Reason.BAD_PIN_FORMAT, reason { p.beginPinChange(s, "12345".toCharArray()) })
            assertEquals(CustodyException.Reason.BAD_PIN_FORMAT, reason { p.beginPinChange(s, "12345a".toCharArray()) })
        }
    }

    @Test fun pinChangeRequiresAPinSession() {
        val p = providerWithBio()
        val w = create(p, AuthMode.PIN_AND_BIOMETRIC)
        (unlock(p, w.id) as UnlockResult.Success).session.use { p.enableBiometricUnlock(it) }
        val bio = p.beginBiometricUnlock(w.id).let { bioKeys.biometrics = 1; p.completeBiometricUnlock(it) }
        bio.use { s ->
            assertFalse(s.viaPin)
            assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.beginPinChange(s, newPin.toCharArray()) })
            assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.beginKekRotation(s) })
        }
    }

    @Test fun biometricPinChangeNeedsTwoPromptsPerWallet() {
        val p = provider()
        val w = create(p, AuthMode.PIN_AND_BIOMETRIC)
        val original = envBytes(w.id)
        val session = (unlock(p, w.id) as UnlockResult.Success).session
        val plan = p.beginPinChange(session, newPin.toCharArray())
        // No biometric presented: the re-seal fails closed and the envelope is untouched.
        val wt = p.beginPinChangeWallet(plan, w.id)
        kek.biometricsPresented = 0
        assertFalse(p.completePinChangeWallet(wt, session))
        assertArrayEquals(original, envBytes(w.id))
        assertFalse(p.finishPinChange(plan))
        // Retry with a fresh wallet ticket and both prompts presented: it commits.
        val session2 = (unlock(p, w.id) as UnlockResult.Success).session
        assertTrue(changePin(p, session2, newPin, listOf(w.id)))
        session2.close()
        session.close()
        // The previous copy is kept until the next full unlock proves the new hardware layer.
        assertTrue(prevFile(w.id).exists())
        assertEquals(spec, words(unlock(p, w.id, newPin)))
        assertFalse(prevFile(w.id).exists())
    }

    @Test fun pinChangeCancelRestoresOldPin() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        val oldSalt = env(w.id).pinSalt()
        val session = (unlock(p, w.id) as UnlockResult.Success).session
        val plan = p.beginPinChange(session, newPin.toCharArray())
        val wt = p.beginPinChangeWallet(plan, w.id)
        assertTrue(p.completePinChangeWallet(wt, session))
        session.close()
        assertTrue(p.cancelPinChange(plan))
        assertArrayEquals(oldSalt, env(w.id).pinSalt())
        assertEquals(spec, words(unlock(p, w.id)))
        assertTrue(unlock(p, w.id, newPin) is UnlockResult.Failed)
    }

    @Test fun pinChangeInterruptedHalfwayResumesFromAnOldPinWallet() {
        val p = provider()
        val first = create(p, AuthMode.PIN_ONLY)
        val second = createSecond(p, first.id)
        // First attempt: only the first wallet is re-sealed, then the ticket is abandoned (crash).
        (unlock(p, first.id) as UnlockResult.Success).session.use { s ->
            val plan = p.beginPinChange(s, newPin.toCharArray())
            val wt = p.beginPinChangeWallet(plan, first.id)
            assertTrue(p.completePinChangeWallet(wt, s))
            plan.close() // no finish: the vault is mixed (first on the new PIN, second on the old one)
        }
        assertTrue(unlock(p, first.id, newPin) is UnlockResult.Success)
        assertTrue(unlock(p, second.id, pin) is UnlockResult.Success)
        // Resume from a wallet still on the old PIN: the finished wallet is skipped, the rest completes.
        (unlock(p, second.id) as UnlockResult.Success).session.use { s ->
            assertTrue(changePin(p, s, newPin, listOf(first.id, second.id)))
        }
        assertEquals(spec, words(unlock(p, first.id, newPin)))
        assertEquals(24, (unlock(p, second.id, newPin) as UnlockResult.Success).session.use { it.words().size })
        assertTrue(unlock(p, first.id, pin) is UnlockResult.Failed)
        assertTrue(unlock(p, second.id, pin) is UnlockResult.Failed)
    }

    @Test fun pinChangeRefusesLegacyV1Envelope() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        LegacyV1.downgrade(tmp.root, kek, w.id, pin, spec)
        assertEquals(1, EnvelopeCodec.parse(envBytes(w.id)).version)
        val unlocked = unlock(p, w.id) as UnlockResult.Success
        unlocked.session.use { s ->
            assertEquals(CustodyException.Reason.RESEAL_NOT_POSSIBLE, reason { p.beginPinChange(s, newPin.toCharArray()) })
        }
        unlocked.migration?.close()
    }

    // ------------------------------------------------------------------ KEK rotation

    @Test fun kekRotationMovesAliasAndGenerationAndDeletesOldKek() {
        val p = provider()
        val first = create(p, AuthMode.PIN_ONLY)
        val second = createSecond(p, first.id)
        val oldAlias = env(first.id).aliasId()
        val oldSalt = env(first.id).pinSalt()

        val session = (unlock(p, first.id) as UnlockResult.Success).session
        assertTrue(rotateKek(p, session, listOf(first.id, second.id)))
        session.close()

        assertFalse(pendingFile().exists())
        assertArrayEquals(oldSalt, env(first.id).pinSalt()) // the PIN did not change
        assertEquals(2, env(first.id).kekGeneration)
        assertEquals(2, env(second.id).kekGeneration)
        assertFalse(env(first.id).aliasId().contentEquals(oldAlias))
        assertArrayEquals(env(first.id).aliasId(), env(second.id).aliasId())
        assertFalse("old KEK deleted", kek.exists(oldAlias))
        assertTrue("new KEK exists", kek.exists(env(first.id).aliasId()))
        val macErr = runCatching { kek.attemptMac(oldAlias, byteArrayOf(1)) }.exceptionOrNull()
        assertTrue("old attempt-MAC key deleted", macErr is KekException)
        assertEquals(KekException.Kind.NOT_FOUND, (macErr as KekException).kind)
        assertEquals(6, p.pinLength())
        assertEquals(spec, words(unlock(p, first.id)))
        assertEquals(24, (unlock(p, second.id) as UnlockResult.Success).session.use { it.words().size })
        // A fresh instance (cold start) opens the rotated vault: generation 2 is a readable format.
        assertEquals(spec, words(unlock(provider(), first.id)))
    }

    @Test fun kekRotationRefusesASecondRotation() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        (unlock(p, w.id) as UnlockResult.Success).session.use { s ->
            assertTrue(rotateKek(p, s, listOf(w.id)))
        }
        (unlock(p, w.id) as UnlockResult.Success).session.use { s ->
            assertEquals(CustodyException.Reason.RESEAL_NOT_POSSIBLE, reason { p.beginKekRotation(s) })
        }
        assertEquals(2, env(w.id).kekGeneration)
    }

    @Test fun kekRotationPreservesLimiterFailures() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        repeat(2) { assertTrue(unlock(p, w.id, "000001") is UnlockResult.Failed) }
        (unlock(p, w.id) as UnlockResult.Success).session.use { s ->
            assertTrue(rotateKek(p, s, listOf(w.id)))
        }
        // The two pre-rotation failures still count: only three guesses remain before the 1 h lockout.
        assertEquals(2, (unlock(p, w.id, "000001") as UnlockResult.Failed).attemptsBeforeLockout)
        assertEquals(1, (unlock(p, w.id, "000001") as UnlockResult.Failed).attemptsBeforeLockout)
        val fifth = unlock(p, w.id, "000001") as UnlockResult.Failed
        assertEquals(0, fifth.attemptsBeforeLockout)
        assertEquals(HOUR, fifth.lockoutMs)
        assertTrue(unlock(p, w.id) is UnlockResult.LockedOut)
    }

    @Test fun kekRotationRefusesLegacyV1Envelope() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        LegacyV1.downgrade(tmp.root, kek, w.id, pin, spec)
        val unlocked = unlock(p, w.id) as UnlockResult.Success
        unlocked.session.use { s ->
            assertEquals(CustodyException.Reason.RESEAL_NOT_POSSIBLE, reason { p.beginKekRotation(s) })
        }
        unlocked.migration?.close()
    }

    @Test fun kekRotationCancelRestoresOldKek() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        val oldAlias = env(w.id).aliasId()
        val session = (unlock(p, w.id) as UnlockResult.Success).session
        val plan = p.beginKekRotation(session)
        val newAlias = plan.newAlias.copyOf()
        val wt = p.beginKekRotationWallet(plan, w.id)
        assertTrue(p.completeKekRotationWallet(wt, session))
        session.close()
        assertTrue(p.cancelKekRotation(plan))
        assertFalse(pendingFile().exists())
        assertArrayEquals(oldAlias, env(w.id).aliasId())
        assertEquals(1, env(w.id).kekGeneration)
        assertFalse("abandoned new KEK deleted", kek.exists(newAlias))
        assertTrue(kek.exists(oldAlias))
        assertEquals(spec, words(unlock(p, w.id)))
    }

    @Test fun kekRotationCrashBeforeFinishRollsBackOnRestart() {
        val p = provider()
        val first = create(p, AuthMode.PIN_ONLY)
        val second = createSecond(p, first.id)
        val oldAlias = env(first.id).aliasId()
        (unlock(p, first.id) as UnlockResult.Success).session.use { s ->
            val plan = p.beginKekRotation(s)
            val newAlias = plan.newAlias.copyOf()
            val wt = p.beginKekRotationWallet(plan, first.id)
            assertTrue(p.completeKekRotationWallet(wt, s))
            plan.close() // crash: no finish, no cancel — the pending intent is left on disk
            assertTrue(pendingFile().exists())
            assertTrue(kek.exists(newAlias))
        }
        // A fresh instance runs startup recovery: the half-rotated wallet rolls back.
        val restarted = provider()
        assertFalse(pendingFile().exists())
        assertArrayEquals(oldAlias, env(first.id).aliasId())
        assertArrayEquals(oldAlias, env(second.id).aliasId())
        assertEquals(1, env(first.id).kekGeneration)
        assertEquals(spec, words(unlock(restarted, first.id)))
        assertEquals(24, (unlock(restarted, second.id) as UnlockResult.Success).session.use { it.words().size })
    }

    @Test fun kekRotationCrashAfterAllWalletsCompletesOnRestart() {
        val p = provider()
        val first = create(p, AuthMode.PIN_ONLY)
        val second = createSecond(p, first.id)
        val oldAlias = env(first.id).aliasId()
        (unlock(p, first.id) as UnlockResult.Success).session.use { s ->
            val plan = p.beginKekRotation(s)
            for (id in listOf(first.id, second.id)) {
                val wt = p.beginKekRotationWallet(plan, id)
                assertTrue(p.completeKekRotationWallet(wt, s))
            }
            plan.close() // crash after every envelope moved, before the registry commit
        }
        assertTrue(pendingFile().exists())
        val restarted = provider()
        assertFalse(pendingFile().exists())
        assertFalse("old KEK deleted by recovery", kek.exists(oldAlias))
        assertEquals(2, env(first.id).kekGeneration)
        assertEquals(2, env(second.id).kekGeneration)
        assertEquals(spec, words(unlock(restarted, first.id)))
        assertEquals(24, (unlock(restarted, second.id) as UnlockResult.Success).session.use { it.words().size })
    }

    @Test fun kekRotationCrashWithNothingPromotedDropsTheIntent() {
        val p = provider()
        val w = create(p, AuthMode.PIN_ONLY)
        val oldAlias = env(w.id).aliasId()
        (unlock(p, w.id) as UnlockResult.Success).session.use { s ->
            val plan = p.beginKekRotation(s)
            val newAlias = plan.newAlias.copyOf()
            plan.close() // crash before any wallet moved
            assertTrue(pendingFile().exists())
            assertTrue(kek.exists(newAlias))
        }
        provider() // startup recovery
        assertFalse(pendingFile().exists())
        assertArrayEquals(oldAlias, env(w.id).aliasId())
        assertEquals(spec, words(unlock(provider(), w.id)))
    }

    // ------------------------------------------------------------------ parser / seal generation range

    /** Expected public key for a 32-byte keypair seed, derived the same way the envelope verifier does. */
    private fun keypairPubkey(material: SecretBytes): ByteArray =
        PendingMaterial.fromEnvelope(PendingMaterial.KIND_KEYPAIR, material.copy()).use {
            it.publicKeyFor(AccountProfile.NONE, 0).toByteArray()
        }

    @Test fun sealV2WritesGenerationTwoAndItOpens() {
        val store = FakeKekStore().apply { biometricsPresented = 100 }
        val alias = ByteArray(16) { 0x11 }
        val vault = ByteArray(16) { 0x22 }
        store.put(alias, ByteArray(32) { 0x33 }, AuthMode.PIN_ONLY)
        val material = SecretBytes.copyOf(ByteArray(32) { it.toByte() })
        val master = SecretBytes.copyOf(ByteArray(32) { (it + 1).toByte() })
        val rnd = SealRandomnessV2(ByteArray(32) { 0x44 }, ByteArray(12) { 0x55 }, ByteArray(12) { 0x66 }, ByteArray(16) { 0x77 })
        val env = EnvelopeCrypto.sealV2(
            vault, ByteArray(16) { 0x01 }, com.lockwallet.custody.local.envelope.LocalEnvelope.KIND_KEYPAIR, 0, 0,
            keypairPubkey(material), com.lockwallet.core.crypto.Argon2Params.STRONG, ByteArray(16) { 0x08 },
            alias, AuthMode.PIN_ONLY.id, material, master, rnd, store.encryptor(alias), kekGen = 2,
        )
        assertEquals(2, env.kekGeneration)
        val parsed = EnvelopeCodec.parse(env.encode()) as LocalEnvelopeV2
        assertEquals(2, parsed.kekGeneration)
        assertArrayEquals(env.encode(), parsed.encode())
        val dekPin = EnvelopeCrypto.unwrapHardware(parsed, store.decryptor(parsed.aliasId(), parsed.hwIv()))
        EnvelopeCrypto.openWithPinKey(parsed, dekPin, master).use { opened ->
            opened.withBytes { got -> material.withBytes { want -> assertArrayEquals(want, got) } }
        }
        material.close(); master.close()
    }

    @Test fun sealV2RefusesGenerationThree() {
        val store = FakeKekStore().apply { biometricsPresented = 100 }
        val alias = ByteArray(16) { 0x11 }
        store.put(alias, ByteArray(32) { 0x33 }, AuthMode.PIN_ONLY)
        val material = SecretBytes.copyOf(ByteArray(32))
        val master = SecretBytes.copyOf(ByteArray(32))
        val rnd = SealRandomnessV2(ByteArray(32), ByteArray(12), ByteArray(12), ByteArray(16))
        val err = runCatching {
            EnvelopeCrypto.sealV2(
                ByteArray(16), ByteArray(16), com.lockwallet.custody.local.envelope.LocalEnvelope.KIND_KEYPAIR, 0, 0,
                keypairPubkey(material), com.lockwallet.core.crypto.Argon2Params.STRONG, ByteArray(16),
                alias, AuthMode.PIN_ONLY.id, material, master, rnd, store.encryptor(alias), kekGen = 3,
            )
        }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        material.close(); master.close()
    }

    @Test fun genThreeHeaderIsRejectedByTheParser() {
        val good = EnvelopeCodec.parse(
            Fixtures.json("lwle-v2.json").getAsJsonArray("positive")[0].asJsonObject["envelope_hex"].asString.hex(),
        ).encode()
        val bad = good.copyOf()
        bad[132] = 0x03
        val err = runCatching { EnvelopeCodec.parse(bad) }.exceptionOrNull() as EnvelopeFormatException
        assertEquals(EnvelopeError.BAD_KEK_GENERATION, err.error)
    }
}
