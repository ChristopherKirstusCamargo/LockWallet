package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.price.PriceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * H-05 (audit 5.12.0): phrase screens (ShowPhrase, Quiz, Reveal, RestoreInput) ignored the
 * configured idle lock and imposed a fixed 10 min ceiling that also acted as a floor — a user
 * with 1 min configured had the seed phrase exposed for up to 10x the configured time. The
 * 5 s poll loop also renewed lastInteraction on every poll (else-branch touch()).
 *
 * The fix: on phrase screens the effective limit is min(idleLockMinutes, PHRASE_MAX_IDLE_MS),
 * measured from entering the phrase screen and never renewed by the poll loop. A user with
 * 10 min configured keeps exactly the previous behaviour (the hand-copying grace).
 */
@RunWith(RobolectricTestRunner::class)
class PhraseIdleLockH05Test {
    @get:Rule val tmp = TemporaryFolder()

    /** Fresh unlocked vault, mirroring RedTeam590AppRegressionTest.phrsIdleAndBioArpsLockUnconditionally. */
    private fun unlockedController(): AppController {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val p = LocalSecureProvider(tmp.newFolder("custody"), SoftKek(), Clock())
        val c = AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx),
            PriceService(emptyList(), { 0L }),
            { _, _ -> true },
            transport = AppFakeRpc(),
            dataDir = tmp.newFolder("data"),
        ).also { it.start() }

        fun awaitBusy() {
            val end = System.currentTimeMillis() + 20_000
            Thread.sleep(30)
            while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
            assertFalse("busy timed out", c.busy)
        }

        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray())
        awaitBusy()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Main")
        c.setNewPin("839174".toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        awaitBusy()
        assertTrue(c.vaultPresent)
        assertFalse(c.locked)
        c.onResume()
        return c
    }

    @Test fun phraseScreenHonoursConfiguredOneMinuteLock() {
        val c = unlockedController()
        c.setIdleLockPref(1)
        c.go(Screen.ShowPhrase)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + 50_000L)
        assertFalse("1 min configured: phrase screen must stay unlocked before 1 min", c.locked)
        c.checkIdle(base + 61_000L)
        assertTrue("1 min configured: phrase screen must lock after 1 min, not after 10 min", c.locked)
    }

    @Test fun phraseScreenHonoursFiveMinuteDefaultInsteadOfTenMinuteCeiling() {
        val c = unlockedController()
        c.setIdleLockPref(5)
        c.go(Screen.ShowPhrase)
        val base = android.os.SystemClock.elapsedRealtime()
        // Under the old code this was still unlocked: the fixed 10 min ceiling acted as a floor.
        c.checkIdle(base + 9 * 60_000L)
        assertTrue("5 min configured: phrase screen must already be locked at 9 min", c.locked)
    }

    @Test fun phraseScreenKeepsTenMinuteGraceWhenConfiguredTen() {
        val c = unlockedController()
        c.setIdleLockPref(10)
        c.go(Screen.ShowPhrase)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + 9 * 60_000L + 50_000L)
        assertFalse("10 min configured: grace preserved, still unlocked just before 10 min", c.locked)
        c.checkIdle(base + AppController.PHRASE_MAX_IDLE_MS + 1_000L)
        assertTrue("10 min configured: phrase screen must lock at the 10 min ceiling", c.locked)
    }

    @Test fun pollLoopDoesNotRenewPhraseTimer() {
        val c = unlockedController()
        c.setIdleLockPref(1)
        c.go(Screen.ShowPhrase)
        val base = android.os.SystemClock.elapsedRealtime()
        // Simulate the App.kt 5 s poll loop: 11 polls over 55 s must not extend the deadline.
        for (i in 1..11) {
            c.checkIdle(base + i * 5_000L)
            assertFalse("poll $i must not lock early nor renew the timer", c.locked)
        }
        // The deadline is 1 min after *entering* the screen, not 1 min after the last poll.
        c.checkIdle(base + 61_000L)
        assertTrue("phrase screen must lock 1 min after entry despite continuous polling", c.locked)
    }

    @Test fun quizScreenUsesSamePhraseLimit() {
        val c = unlockedController()
        c.setIdleLockPref(1)
        c.go(Screen.Quiz)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + 61_000L)
        assertTrue("1 min configured: Quiz screen must lock after 1 min, like ShowPhrase", c.locked)
    }
}
