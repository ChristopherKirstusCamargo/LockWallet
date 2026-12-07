package com.lockwallet.custody.local

import android.security.keystore.KeyProperties
import com.lockwallet.custody.local.bio.BioGate
import com.lockwallet.custody.local.bio.BioVault
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.buildMacKeySpec
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.AttemptGate
import com.lockwallet.custody.local.pin.PinAttemptLimiter
import com.lockwallet.custody.local.pin.PinAttemptLimiter.Companion.HOUR
import com.lockwallet.custody.local.storage.AtomicFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer

/**
 * H-03 — HMAC keys without authentication forge the PIN-attempt limiter, the BioVault state,
 * the Lightning policy and the transaction journal.
 *
 * What this file proves, in two parts:
 *
 * Part A (the shipped hardening): every HMAC key this app creates is hardware-bound where
 * available (StrongBox, else TEE) and usable only while the device is unlocked (Android 15+).
 * These are properties of the Keystore spec, asserted here against [buildMacKeySpec].
 *
 * Part B (the documented residual): a symmetric MAC cannot authenticate state against code
 * running as the app UID, because that code can call the same Keystore key the app uses. The
 * `*_residualH03` tests forge each state with the legitimate MAC function — the exact
 * capability UID code has — and assert the forgery is ACCEPTED. They are expected to pass
 * until the auth-gated signature scheme (H-03 REPORT.md) lands, at which point they must be
 * turned into rejection tests. They pin the remaining work; they do not claim a fix.
 */
@RunWith(RobolectricTestRunner::class)
class H03MacKeyHardeningTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ Part A: the spec

    @Test fun specRequestsStrongBoxWhenAvailable() {
        val spec = buildMacKeySpec("lw.pinmac.test", strongBox = true, unlockedDeviceRequired = false)
        assertTrue("StrongBox must be requested when the device declares it", spec.isStrongBoxBacked)
        assertFalse(spec.isUnlockedDeviceRequired)
    }

    @Test fun specBindsToUnlockedDeviceWhenAsked() {
        val spec = buildMacKeySpec("lw.pinmac.test", strongBox = false, unlockedDeviceRequired = true)
        assertTrue("key must be usable only while the device is unlocked", spec.isUnlockedDeviceRequired)
        assertFalse(spec.isStrongBoxBacked)
    }

    @Test fun specKeepsSignOnlySha256And256BitKey() {
        val spec = buildMacKeySpec("lw.pinmac.test", strongBox = false, unlockedDeviceRequired = false)
        assertEquals(KeyProperties.PURPOSE_SIGN, spec.purposes)
        assertTrue(KeyProperties.DIGEST_SHA256 in spec.digests)
        assertEquals(256, spec.keySize)
    }

    @Test fun specIsDeliberatelyNotUserAuthGated() {
        // Not an oversight: the limiter state is read by the unlock gate itself, before any
        // PIN/biometric exists to authorize the MAC. Per-use auth would break the unlock flow.
        // (And setInvalidatedByBiometricEnrollment would be dead config: it applies only to
        // keys that require user authentication.)
        val spec = buildMacKeySpec("lw.pinmac.test", strongBox = false, unlockedDeviceRequired = false)
        assertFalse(spec.isUserAuthenticationRequired)
    }

    // ------------------------------------------------------------------ Part B: the residual

    private val clock = FakeClock()
    private val macKey = ByteArray(32) { (it + 1).toByte() }
    /** The MAC function as UID code sees it: the Keystore key, callable without authentication. */
    private fun mac(data: ByteArray): ByteArray = javax.crypto.Mac.getInstance("HmacSHA256").apply {
        init(javax.crypto.spec.SecretKeySpec(macKey, "HmacSHA256"))
    }.doFinal(data)

    private fun limiter(dir: File) =
        PinAttemptLimiter(File(dir, "a.bin"), File(dir, "a.mirror"), clock, AtomicFiles(), { true }, ::mac)

    @Test fun forgedLimiterStateWithKeystoreMacIsAccepted_residualH03() {
        // A genuine "zero failures" state, MAC'd with the real key (produced here by
        // recordSuccess, exactly as the app does after a correct PIN).
        val cleanDir = tmp.newFolder("clean")
        limiter(cleanDir).recordSuccess()
        // The victim limiter: 5 wrong PINs => 1 h lockout.
        val victimDir = tmp.newFolder("victim")
        val victim = limiter(victimDir)
        repeat(5) { victim.gate() }
        assertEquals(HOUR, victim.lockoutRemainingMs())
        // UID code overwrites both copies with the clean state (valid MAC, same key).
        File(cleanDir, "a.bin").copyTo(File(victimDir, "a.bin"), overwrite = true)
        File(cleanDir, "a.mirror").copyTo(File(victimDir, "a.mirror"), overwrite = true)
        // The forgery is accepted: the lockout is gone and a new attempt is allowed.
        assertEquals(0L, limiter(victimDir).lockoutRemainingMs())
        assertTrue(limiter(victimDir).gate() is AttemptGate.Allowed)
    }

    // ---- BioVault forgery (mirrors BiometricUnlockTest.forgedStateWithRecomputedDigestIsRejected,
    // but with the real Keystore MAC instead of an unkeyed SHA-256 digest) ----

    private val kek = FakeKekStore()
    private val bioKeys = FakeBioKeyStore()
    private fun provider() = LocalSecureProvider(tmp.root, kek, clock, bioKeys = bioKeys)
    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val mnemonic = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun create(p: LocalSecureProvider, mode: AuthMode = AuthMode.PIN_AND_BIOMETRIC, bio: Boolean = false) =
        PendingMaterial.fromPhrase(mnemonic.toCharArray()).use { m ->
            val t = p.beginNewVault(mode); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray(), enableBiometric = bio)
        }

    private fun pinUnlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id); kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun bioUnlock(p: LocalSecureProvider, id: String? = null): UnlockedWallet {
        val t = p.beginBiometricUnlock(id); bioKeys.biometrics = 1
        return p.completeBiometricUnlock(t)
    }

    @Test fun forgedBioStateWithKeystoreMacIsAccepted_residualH03() {
        val p = provider(); val w = create(p, AuthMode.PIN_ONLY, bio = true)
        assertEquals(BioGate.READY, p.biometricGate())
        clock.elapsed += BioVault.MAX_WITHOUT_PIN_MS + 1
        assertEquals("window expired, PIN required", BioGate.PIN_EXPIRED, p.biometricGate())
        // UID code rewrites state.lwbs with "PIN just entered" and recomputes the MAC with the
        // legitimate Keystore key (bioKeys.mac) — the exact capability the audit describes.
        val st = File(File(tmp.root, "bio"), "state.lwbs"); val good = st.readBytes()
        val body = good.copyOf(36)
        ByteBuffer.wrap(body).putLong(25, clock.elapsed) // lastPinElapsed = now
        val alias = good.copyOfRange(5, 21)
        st.writeBytes(body + bioKeys.mac(alias, "LWBIO-v1/state".toByteArray(Charsets.US_ASCII) + body))
        // The forgery is accepted: biometrics are usable again without the PIN.
        assertEquals(BioGate.READY, p.biometricGate())
        bioUnlock(p, w.id).close()
        // The user can still recover with the PIN (the forgery did not damage the vault).
        assertTrue(pinUnlock(p, w.id) is UnlockResult.Success)
    }
}
