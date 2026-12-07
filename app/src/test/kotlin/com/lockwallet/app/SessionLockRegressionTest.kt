package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.BioKeyStore
import com.lockwallet.custody.local.keystore.BioOperation
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Soft RSA biometric key store (same shape as LightningAuthFlowRegressionTest.RegBioKeyStore). */
internal class Tst2BioKeyStore : BioKeyStore {
    private val keys = mutableMapOf<String, KeyPair>()
    private val macKeys = mutableMapOf<String, ByteArray>()

    override fun create(aliasId: ByteArray): KeySecurityLevel {
        val a = BioKeyStore.alias(aliasId)
        keys[a] = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        macKeys[BioKeyStore.macAlias(aliasId)] = ByteArray(32).also(SecureRandom()::nextBytes)
        return KeySecurityLevel.TRUSTED_ENVIRONMENT
    }

    override fun exists(aliasId: ByteArray): Boolean = BioKeyStore.alias(aliasId) in keys

    override fun publicKey(aliasId: ByteArray): ByteArray =
        keys[BioKeyStore.alias(aliasId)]?.public?.encoded ?: throw KekException(KekException.Kind.NOT_FOUND)

    override fun mac(aliasId: ByteArray, data: ByteArray): ByteArray {
        val k = macKeys[BioKeyStore.macAlias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(data)
    }

    override fun delete(aliasId: ByteArray) {
        keys.remove(BioKeyStore.alias(aliasId))
        macKeys.remove(BioKeyStore.macAlias(aliasId))
    }

    override fun decryptor(aliasId: ByteArray): BioOperation {
        val kp = keys[BioKeyStore.alias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        val c = Cipher.getInstance(BioKeyStore.TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, kp.private, BioKeyStore.OAEP)
        return object : BioOperation {
            override val cipher: Cipher = c
            override fun finish(input: ByteArray): ByteArray = c.doFinal(input)
        }
    }
}

/**
 * TST2 — TDD regression tests for the session / background-lock / signature findings of the
 * LockWallet v5.12.0 audit (H-04, H-05, M-12, M-13, L-20, L-21).
 *
 * Contract each test encodes (all must FAIL on the v5.12.0 code and PASS after the fix):
 * - H-04: an `externalPicker` abandoned in the background must not suppress locking forever.
 *   Returning after the stale window ([AppController.EXTERNAL_PICKER_STALE_MS]) must lock.
 * - H-05: phrase screens must honour the configured [AppController.idleLockMinutes], not only the
 *   fixed 10-minute ceiling.
 * - M-12: `sendLightningSol` must not resume after a lock and fire the biometric prompt.
 * - M-13: the first onboarding must idle-lock (and discard the draft) on a phrase screen even
 *   before any vault exists.
 * - L-20: `prepare()` must not resurrect `prepared`/`review` (nor navigate to Review) after
 *   `cancelReview()` or `onLock()` happened while it was suspended on RPC.
 * - L-21: a signature in flight must not survive `lockNow()` — nothing may be transmitted after
 *   the lock, and the app must not land on TxStatus.
 *
 * Tests marked CONTROL pass on the current code: they prove the harness reaches the vulnerable
 * step, so a failing regression test cannot be a vacuous harness failure.
 *
 * No production code is touched; only tests. No Java is available on this VM, so these tests were
 * written and statically reviewed here but NOT executed (see REPORT.md).
 */
@RunWith(RobolectricTestRunner::class)
class SessionLockRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pinText = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val dest = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val blockhashJson =
        """{"blockhash":"4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY","lastValidBlockHeight":250}"""

    private var testClock = Clock()

    private fun controller(rpc: AppFakeRpc, bio: Boolean = false): AppController {
        testClock = Clock()
        val p = if (bio) {
            val bm = ctx.getSystemService(BiometricManager::class.java)
            org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm)
                .setCanAuthenticate(true)
            LocalSecureProvider(tmp.newFolder(), SoftKek(), testClock, bioKeys = Tst2BioKeyStore())
        } else {
            LocalSecureProvider(tmp.newFolder(), SoftKek(), testClock)
        }
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx), null, { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder(),
        ).also { it.start() }
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("operation timed out", !busy)
    }

    private fun restore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.await()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(pinText.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.await()
        assertFalse("setup: wallet must be unlocked after restore", c.locked)
    }

    /** Reaches ShowPhrase with a real draft (create flow), on top of an existing unlocked vault. */
    private fun openPhraseScreen(c: AppController) {
        c.startFlow(FlowMode.CREATE)
        c.generatePhrase(); c.await()
        assertEquals(Screen.ShowPhrase, c.screen)
    }

    private fun awaitBioReady(c: AppController) {
        val end = System.currentTimeMillis() + 10_000
        while (!c.lightningBiometricReady && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(
            "test setup: biometric lightning path was not ready " +
                "(bioCapable=${c.bioCapable} bioEnabled=${c.bioEnabled} bioReady=${c.bioReady} " +
                "refreshing=${c.biometricPolicyRefreshing})",
            c.lightningBiometricReady,
        )
    }

    /** Blocks getLatestBlockhash (the first RPC inside TxCoordinator.prepare) until [release]. */
    private fun blockPrepare(rpc: AppFakeRpc): Pair<CountDownLatch, CountDownLatch> {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rpc.handlers["getLatestBlockhash"] = {
            entered.countDown()
            assertTrue("prepare blocked too long", release.await(20, TimeUnit.SECONDS))
            blockhashJson
        }
        return entered to release
    }

    // ------------------------------------------------------------------ H-04

    /** H-04: the picker is abandoned in the background (Home / app switch, no callback) and the
     *  user only returns hours later. The vault must be locked on return: the 3-minute stale
     *  window is the bound, not an indefinite suppression. */
    @Test fun abandonedExternalPickerMustLockOnReturnAfterStaleWindow() {
        val c = controller(AppFakeRpc()); restore(c)
        c.externalPicker = true
        c.onPause(); c.onStop()
        assertFalse("system screen genuinely in front: no lock yet", c.locked)
        // The user never comes back through the picker callback; hours pass with the app stopped.
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        c.onStart(); c.onResume()
        assertTrue("H-04: returning long after an abandoned picker must lock the vault", c.locked)
        assertFalse(c.externalPicker)
    }

    /** CONTROL (passes on current code): a fresh picker return keeps the in-progress flow usable
     *  (V-05) — the fix must only lock stale pickers, not every resume. */
    @Test fun freshExternalPickerStillProtectsTheReturnTrip() {
        val c = controller(AppFakeRpc()); restore(c)
        c.externalPicker = true
        c.onPause(); c.onStop()
        assertFalse("system screen genuinely in front: no lock yet", c.locked)
        c.onStart(); c.onResume()
        assertFalse("fresh picker: returning keeps the in-progress flow usable (V-05)", c.locked)
        assertFalse("flag must be cleared on resume", c.externalPicker)
        c.onPause(); c.onStop()
        assertTrue("after the return, a departure must lock the vault", c.locked)
    }

    // ------------------------------------------------------------------ H-05

    /** H-05: with a 1-minute idle lock configured, a phrase screen left untouched for just over
     *  a minute must lock — not stay exposed for the fixed 10-minute ceiling. */
    @Test fun phraseScreenMustRespectConfiguredOneMinuteIdleLock() {
        val c = controller(AppFakeRpc()); restore(c)
        c.setIdleLockPref(1)
        openPhraseScreen(c)
        val enteredAt = SystemClock.elapsedRealtime()
        c.checkIdle(now = enteredAt + 61_000L)
        assertTrue("H-05: phrase screen must lock after the configured 1 min of idleness", c.locked)
    }

    /** CONTROL (passes on current code): the 10-minute ceiling itself still fires. */
    @Test fun phraseScreenStillLocksAtTheTenMinuteCeiling() {
        val c = controller(AppFakeRpc()); restore(c)
        c.setIdleLockPref(1)
        openPhraseScreen(c)
        val enteredAt = SystemClock.elapsedRealtime()
        c.checkIdle(now = enteredAt + AppController.PHRASE_MAX_IDLE_MS + 1L)
        assertTrue("10-minute phrase ceiling must still lock", c.locked)
    }

    // ------------------------------------------------------------------ M-13

    /** M-13: during the very first onboarding there is no vault yet, so checkIdle returns early
     *  and the revealed phrase stays exposed in the foreground indefinitely. The draft must be
     *  discarded and the phrase screen left once the phrase ceiling passes. */
    @Test fun firstOnboardingPhraseMustNotStayExposedForever() {
        val c = controller(AppFakeRpc())
        assertFalse("setup: no vault must exist yet", c.hasVault())
        c.startFlow(FlowMode.CREATE)
        c.generatePhrase(); c.await()
        assertEquals(Screen.ShowPhrase, c.screen)
        val enteredAt = SystemClock.elapsedRealtime()
        c.checkIdle(now = enteredAt + AppController.PHRASE_MAX_IDLE_MS + 1_000L)
        assertNull("M-13: the onboarding draft (seed material) must be discarded on idle lock", c.draft)
        assertTrue("M-13: the app must leave the phrase screen on idle lock", c.screen != Screen.ShowPhrase)
    }

    // ------------------------------------------------------------------ L-20

    /** L-20 (cancel path): the user taps "Revisar", the RPC stalls, the user cancels — when the
     *  RPC finally answers, no prepared transaction and no Review screen may come back. */
    @Test fun prepareMustNotResurrectAfterCancelReview() {
        val rpc = AppFakeRpc()
        val c = controller(rpc); restore(c)
        val (entered, release) = blockPrepare(rpc)
        c.chain.reviewSol(dest, "0,5", max = false)
        assertTrue("setup: prepare did not reach the RPC", entered.await(20, TimeUnit.SECONDS))
        try {
            c.chain.cancelReview()
            assertNull("setup: cancelReview must clear the slot at once", c.chain.prepared)
        } finally {
            release.countDown()
        }
        c.await()
        assertNull("L-20: prepare() resurrected `prepared` after cancelReview()", c.chain.prepared)
        assertNull("L-20: prepare() resurrected `review` after cancelReview()", c.chain.review)
        assertTrue("L-20: prepare() navigated back to Review after cancelReview()", c.screen != Screen.Review)
        assertNull(c.error)
    }

    /** L-20 (lock path): the app locks while prepare() is suspended on RPC — the prepared
     *  transaction must not be recreated behind the lock. */
    @Test fun prepareMustNotResurrectAfterLock() {
        val rpc = AppFakeRpc()
        val c = controller(rpc); restore(c)
        val (entered, release) = blockPrepare(rpc)
        c.chain.reviewSol(dest, "0,5", max = false)
        assertTrue("setup: prepare did not reach the RPC", entered.await(20, TimeUnit.SECONDS))
        try {
            c.lockNow()
            assertTrue("setup: lockNow must lock", c.locked)
            assertNull("setup: onLock must clear the slot at once", c.chain.prepared)
        } finally {
            release.countDown()
        }
        c.await()
        assertNull("L-20: prepare() resurrected `prepared` after onLock()", c.chain.prepared)
        assertNull("L-20: prepare() resurrected `review` after onLock()", c.chain.review)
        assertTrue("L-20: the lock must still hold after prepare() resumes", c.locked)
        assertTrue("L-20: prepare() navigated away from the Lock screen", c.screen != Screen.Review)
    }

    /** CONTROL (passes on current code): without any cancel/lock the same flow reaches Review. */
    @Test fun reviewReachesReviewWhenNotCancelled() {
        val c = controller(AppFakeRpc()); restore(c)
        c.chain.reviewSol(dest, "0,5", max = false); c.await()
        assertEquals(Screen.Review, c.screen)
        assertNotNull(c.chain.prepared)
        assertNotNull(c.chain.review)
    }

    // ------------------------------------------------------------------ M-12

    /** M-12: the user confirms a Lightning send, the prepare stalls on RPC, the app goes to the
     *  background and locks — when the RPC answers, no new `lightningPrepared` may arm the
     *  authorization, no biometric prompt may fire, and nothing may be transmitted. */
    @Test fun lightningSendMustNotResumeAfterLock() {
        val rpc = AppFakeRpc()
        val c = controller(rpc, bio = true); restore(c)
        awaitBioReady(c)
        val netMs = rpc.blockTimeSec * 1000L
        c.chain.lightningPolicy.addTrustedAddress(dest, "Teste", netMs, testClock.bootCount(), testClock.elapsedRealtimeMs())
        val promptAfterLock = AtomicBoolean(false)
        val lockedFlag = AtomicBoolean(false)
        c.biometricWithContext = { _, _, _, _ ->
            if (lockedFlag.get()) promptAfterLock.set(true)
            true
        }
        val (entered, release) = blockPrepare(rpc)
        c.chain.sendLightningSol(dest, "0,1", LightningMultiplier.X2)
        assertTrue("setup: lightning prepare did not reach the RPC", entered.await(20, TimeUnit.SECONDS))
        try {
            // Background departure mid-prepare: onStop locks the vault (audit §M-12 steps 1–2).
            c.onPause(); c.onStop()
            assertTrue("setup: background departure must lock", c.locked)
            lockedFlag.set(true)
            // Let the stuck biometric-policy refresh (triggered by lockNow) settle so the
            // resumed coroutine sees the same ready state the device path would see.
            val end = System.currentTimeMillis() + 5_000
            while (c.biometricPolicyRefreshing && System.currentTimeMillis() < end) Thread.sleep(10)
        } finally {
            release.countDown()
        }
        c.await()
        assertTrue("M-12: the lock must still hold after the prepare resumes", c.locked)
        assertFalse("M-12: the biometric prompt fired after the lock", promptAfterLock.get())
        assertTrue("M-12: a Lightning transaction was transmitted after the lock", rpc.sent.isEmpty())
        assertTrue("M-12: the app left the Lock screen for TxStatus after the lock", c.screen !is Screen.TxStatus)
    }

    /** CONTROL (passes on current code): the same Lightning send without any lock fires the
     *  biometric prompt and transmits exactly one transaction — proving the harness exercises
     *  the real M-12 path and the regression test above is not vacuous. */
    @Test fun lightningSendCompletesWithoutLock() {
        val rpc = AppFakeRpc()
        val c = controller(rpc, bio = true); restore(c)
        awaitBioReady(c)
        val netMs = rpc.blockTimeSec * 1000L
        c.chain.lightningPolicy.addTrustedAddress(dest, "Teste", netMs, testClock.bootCount(), testClock.elapsedRealtimeMs())
        val prompts = AtomicInteger(0)
        c.biometricWithContext = { _, _, _, _ -> prompts.incrementAndGet(); true }
        c.chain.sendLightningSol(dest, "0,1", LightningMultiplier.X2); c.await()
        assertEquals("control: the biometric prompt must fire once without a lock", 1, prompts.get())
        assertEquals("control: exactly one transaction must be transmitted", 1, rpc.sent.size)
        assertTrue("control: the send must land on TxStatus", c.screen is Screen.TxStatus)
    }

    // ------------------------------------------------------------------ L-21

    /** L-21: the user authorizes a send with the PIN and the app is backgrounded while the
     *  signature is still in flight (validity check on RPC). `lockNow()` must end the operation:
     *  no signature may be produced and no transaction transmitted after the lock. */
    @Test fun inFlightSignatureMustNotSurviveLockNow() {
        val rpc = AppFakeRpc()
        val c = controller(rpc); restore(c)
        c.chain.reviewSol(dest, "0,5", max = false); c.await()
        assertEquals(Screen.Review, c.screen)
        assertTrue(c.chain.prepared!!.signable)
        c.chain.authorize(); c.await()
        assertTrue("setup: authorize must reach the Authorize screen", c.screen is Screen.Authorize)
        // Block only the stillValid() check inside signAndSubmit (authorize() already ran its own).
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val block = AtomicBoolean(false)
        rpc.handlers["getBlockHeight"] = {
            if (block.get()) {
                entered.countDown()
                assertTrue("signing blocked too long", release.await(20, TimeUnit.SECONDS))
            }
            "100"
        }
        block.set(true)
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose)
        assertTrue("setup: signing did not reach the validity check", entered.await(20, TimeUnit.SECONDS))
        try {
            c.lockNow()
            assertTrue("setup: lockNow must lock", c.locked)
        } finally {
            release.countDown()
        }
        c.await()
        assertTrue("L-21: a transaction was transmitted after lockNow()", rpc.sent.isEmpty())
        assertTrue("L-21: the lock must still hold after the signing resumes", c.locked)
        assertTrue("L-21: the app landed on TxStatus after lockNow()", c.screen !is Screen.TxStatus)
    }
}
