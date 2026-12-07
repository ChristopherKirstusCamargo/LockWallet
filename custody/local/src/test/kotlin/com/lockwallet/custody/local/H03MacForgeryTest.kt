package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.bio.BioGate
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

/**
 * H-03 regression (TDD — RED on 5.12.0, must turn GREEN with the fix): the HMAC keys that
 * authenticate the PIN-attempt limiter state, the BioVault state, the Lightning policy and the
 * transaction journal are created without `setUserAuthenticationRequired`, without StrongBox,
 * without `setUnlockedDeviceRequired` and without invalidation on biometric enrollment change
 * (`AndroidKeystoreKekStore.createAttemptMacKey`). Any code running as the app UID (threat model
 * T-03, in scope) can therefore use the keys themselves to forge a valid state from scratch.
 *
 * The existing test `BiometricUnlockTest.forgedStateWithRecomputedDigestIsRejected` forges with an
 * *unkeyed* SHA-256 — its premise (attacker without the MAC key) is false for UID code. These
 * tests forge with the REAL Keystore MAC, exactly as UID code would, and assert the forgery is
 * rejected. Assumed fix shape (see REPORT.md): the MAC keys become unusable without user
 * authentication (or the states gain an anchor UID code cannot forge), so the forgery attempt
 * itself fails and the pre-forgery state survives.
 */
class H03MacForgeryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val bioKeys = FakeBioKeyStore()
    private val clock = FakeClock()
    private val pin = "839174"
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun provider() = LocalSecureProvider(tmp.root, kek, clock, bioKeys = bioKeys)

    private fun create(p: LocalSecureProvider, bio: Boolean = false): WalletInfo =
        PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray(), enableBiometric = bio)
        }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id); kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    /** PIN-attempt limiter state, byte-for-byte as `PinAttemptLimiter.encode` builds it. */
    private fun forgedLimiterState(aliasId: ByteArray, failures: Int, lockStart: Long, lockDur: Long, boot: Int): ByteArray {
        val body = ByteBuffer.allocate(29)
            .putInt(0x4C57504E).put(2.toByte()).putInt(failures).putLong(lockStart).putLong(lockDur).putInt(boot)
            .array()
        val tag = kek.attemptMac(aliasId, "LockWallet/PIN-attempt-state/v2\u0000".toByteArray(Charsets.US_ASCII) + body)
        return body + tag
    }

    /**
     * (4a) After 5 wrong PINs the limiter is locked out for 1 h. UID code forges both limiter
     * copies with a *valid* Keystore MAC for a zero-failure state — today `decode()` accepts it
     * and the lockout evaporates. After the fix the MAC must not be computable without user
     * authentication, so the forgery cannot be produced and the lockout survives.
     */
    @Test fun pinLimiterStateForgedWithTheKeystoreMacMustBeRejected() {
        val p = provider()
        val w = create(p)
        repeat(5) { assertTrue(unlock(p, w.id, "000001") is UnlockResult.Failed) }
        assertTrue("setup: limiter must be locked after 5 wrong PINs", p.attempts.lockoutRemainingMs() > 0)
        assertEquals("setup: 5 failures recorded", 5, p.attempts.failures())

        // Attack: rewrite both copies with a validly-MAC'd zero-failure state, using the app's own
        // Keystore MAC key (no authentication is required to use it today). No user authentication
        // is presented for this call (biometricsPresented = 0), exactly as UID code would do it.
        // If the fix gates the MAC key behind user authentication, the MAC call below throws and
        // no forgery can be produced at all — which is itself the fixed behaviour.
        val alias = EnvelopeCodec.parse(File(tmp.root, "envelopes/${w.id}.lwle").readBytes()).aliasId()
        kek.biometricsPresented = 0
        val forged = runCatching {
            forgedLimiterState(alias, failures = 0, lockStart = 0, lockDur = 0, boot = clock.bootCount())
        }.getOrNull()
        if (forged != null) {
            File(tmp.root, "attempts.bin").writeBytes(forged)
            File(tmp.root, "attempts.mirror").writeBytes(forged)
        }

        assertTrue(
            "H-03: a forged zero-failure limiter state (valid Keystore MAC) must not clear the lockout",
            p.attempts.lockoutRemainingMs() > 0,
        )
        assertEquals(
            "H-03: the recorded failure count must survive a MAC-forged state rewrite",
            5, p.attempts.failures(),
        )
        assertTrue(
            "H-03: the vault must still refuse guesses while locked out",
            unlock(p, w.id, "000001") is UnlockResult.LockedOut,
        )
    }

    /**
     * (4b) After `biometricLockdown()` the BioVault gate is PIN_LOCKDOWN. UID code forges
     * `state.lwbs` with the REAL BioVault MAC key — fresh `lastPinElapsed`, 72 h window, lockdown
     * cleared — and today `decodeState()` accepts it, so `gate()` returns READY without any PIN.
     * After the fix the MAC must not be computable without user authentication, so the forgery
     * cannot be produced and the lockdown survives.
     */
    @Test fun bioVaultStateForgedWithTheKeystoreMacMustBeRejected() {
        val p = provider()
        val w = create(p, bio = true)
        assertEquals(BioGate.READY, p.biometricGate())
        p.biometricLockdown()
        assertEquals(BioGate.PIN_LOCKDOWN, p.biometricGate())

        // Attack: forge state.lwbs with the real Keystore MAC key (no authentication required to
        // use it today): "PIN just entered", 72 h window, lockdown cleared. No user authentication
        // is presented for this call (bioKeys.biometrics = 0), exactly as UID code would do it.
        // If the fix gates the MAC key behind user authentication, the MAC call below throws and
        // no forgery can be produced at all — which is itself the fixed behaviour.
        val st = File(File(tmp.root, "bio"), "state.lwbs")
        val good = st.readBytes()
        assertEquals(68, good.size)
        val alias = good.copyOfRange(5, 21)
        val body = ByteBuffer.allocate(36)
            .putInt(0x4C574253).put(2.toByte()).put(alias)
            .putInt(clock.bootCount()).putLong(clock.elapsedRealtimeMs())
            .putShort(72).put(0.toByte())
            .array()
        bioKeys.biometrics = 0
        val tag = runCatching {
            bioKeys.mac(alias, "LWBIO-v1/state".toByteArray(Charsets.US_ASCII) + body)
        }.getOrNull()
        if (tag != null) st.writeBytes(body + tag)

        assertTrue(
            "H-03: a forged BioVault state (valid Keystore MAC, lockdown cleared) must not re-enable biometrics",
            p.biometricGate() != BioGate.READY,
        )
        assertEquals(
            "H-03: biometric unlock must still require the PIN after the forgery attempt",
            CustodyException.Reason.BIO_PIN_REQUIRED,
            (runCatching { p.beginBiometricUnlock(w.id) }.exceptionOrNull() as CustodyException).reason,
        )
        assertTrue("H-03: the PIN still opens the vault", unlock(p, w.id) is UnlockResult.Success)
    }
}
