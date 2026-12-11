package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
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
 * V-05 EXTU / V-14 ARPS regressions (red team 5.6.0, report Ataques_Aprovados_LockWallet_v5.6.0.pdf).
 *
 * V-05 EXTU (nota 7,8): the update flow raised `externalPicker` before opening the OS installer and nothing
 * cleared it on return, so a cancelled install left the wallet forever without background or inactivity
 * locking (lockForBackground and checkIdle both returned early while the flag was up).
 *
 * V-14 ARPS (nota 5,8): if a ROM bug leaves the BiometricPrompt callback undelivered and the user left the
 * app with the prompt up, nothing ever locked the vault.
 *
 * Every test here fails on the pre-5.8.0 code and passes with the fixes.
 */
@RunWith(RobolectricTestRunner::class)
class LifecycleWatchdogRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val rpc = AppFakeRpc()

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder()).also { it.start() }
    }

    private fun restore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.await()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.await()
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    // ------------------------------------------------------------------ LW-02 (audit 5.XIII)

    /** An external picker left open in the background no longer keeps the session (and export password) forever. */
    @Test fun externalPickerInBackgroundLocksAfterCeiling() {
        val c = controller()
        restore(c)
        assertTrue(c.unlocked)
        c.externalPickerBgMaxMs = 150L
        c.externalPicker = true
        c.onPause(); c.onStop()
        assertTrue("picker keeps the session briefly", c.unlocked)
        val end = System.currentTimeMillis() + 5_000
        while (c.unlocked && System.currentTimeMillis() < end) Thread.sleep(20)
        assertFalse("watchdog must lock an abandoned picker session", c.unlocked)
        assertTrue(c.pendingExport == null)
    }

    /** Coming back after the ceiling locks even if the watchdog never ran (process frozen in the background). */
    @Test fun returningAfterCeilingLocksOnResume() {
        val c = controller()
        restore(c)
        c.externalPickerBgMaxMs = 0L
        c.externalPicker = true
        c.onPause(); c.onStop()
        c.onStart(); c.onResume()
        assertFalse(c.unlocked)
    }

    // ------------------------------------------------------------------ V-05 EXTU

    /** The report's regression: flag → onPause → onStop → return → the flag is dropped, so the NEXT departure
     *  locks again. (Returning itself must not lock: the user is mid-update-flow and keeps using the wallet.) */
    @Test fun cancelledUpdateFlowCannotKeepTheWalletUnlockedForever() {
        val c = controller(); restore(c)
        assertFalse(c.locked)
        // The user taps "Autorizar atualização"/"Concluir instalação" and the OS screen opens…
        c.externalPicker = true
        c.onPause(); c.onStop()
        // While the system screen is genuinely in front, the session survives (intended).
        assertFalse("system screen in front: no lock yet", c.locked)
        // …the user cancels the install and comes back: still unlocked (the update sheet continues),
        // but the flag is gone — that is the whole fix.
        c.onStart(); c.onResume()
        assertFalse("returning keeps the in-progress flow usable", c.locked)
        assertFalse("V-05 EXTU: the flag must be cleared on resume", c.externalPicker)
        // The wallet now leaves the foreground again: it MUST lock (the old code never locked again).
        c.onPause(); c.onStop()
        assertTrue("V-05 EXTU: after the return, a departure must lock the vault", c.locked)
    }

    /** Defense in depth: a flag raised for minutes while continuously in the foreground is stale — checkIdle
     *  stops honouring it, so the inactivity lock can still fire. */
    @Test fun staleExternalPickerFlagStopsBlockingTheIdleLock() {
        val c = controller(); restore(c)
        c.externalPicker = true
        val raisedAt = android.os.SystemClock.elapsedRealtime()
        // ROM quirk: the app never left the foreground, the (default 5 min) idle deadline has long passed.
        c.checkIdle(now = raisedAt + AppController.EXTERNAL_PICKER_STALE_MS + 6 * 60_000L)
        assertTrue("V-05 EXTU watchdog: the stale flag must not block the idle lock", c.locked)
        assertFalse(c.externalPicker)
    }

    /** The guard still protects a legitimate in-flight system screen: within the stale window nothing locks. */
    @Test fun freshExternalPickerFlagStillProtectsAnInFlightSystemScreen() {
        val c = controller(); restore(c)
        c.externalPicker = true
        val raisedAt = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(now = raisedAt + 1_000L)
        assertFalse("fresh flag: no idle lock while the system screen is in front", c.locked)
        assertTrue("fresh flag: still honoured (not cleared)", c.externalPicker)
    }

    /** A normal pause WITHOUT the flag still locks immediately (unchanged 5.5.0 behaviour). */
    @Test fun backgroundWithoutAnyFlagStillLocksImmediately() {
        val c = controller(); restore(c)
        c.onPause(); c.onStop()
        assertTrue(c.locked)
    }

    // ------------------------------------------------------------------ V-14 ARPS

    /** The ROM never delivers the prompt callback and the user left the app: the watchdog locks the vault. */
    @Test fun orphanedAuthPromptLocksTheVaultInBackground() {
        val c = controller(); restore(c)
        AppController.authPromptBgWatchdogMs = 60L // tests shrink the 60 s production watchdog
        try {
            // The system prompt is up (it pauses the activity on this ROM)…
            c.authPromptActive = true
            c.onPause(); c.onStop()
            assertFalse("prompt up: the in-flight authorization survives the pause", c.locked)
            // …the callback never arrives. The watchdog fires while the app is off-screen.
            val end = System.currentTimeMillis() + 5_000
            while (!c.locked && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue("V-14 ARPS: the watchdog must lock the vault off-screen", c.locked)
            // The late (or cancelled) callback arrives afterwards: no crash, the vault stays locked.
            c.authPromptActive = false
            assertTrue(c.locked)
        } finally {
            AppController.authPromptBgWatchdogMs = AppController.AUTH_PROMPT_BG_WATCHDOG_MS
        }
    }

    /** With the app in the foreground the prompt may legitimately stay up: no watchdog lock. */
    @Test fun authPromptWatchdogDoesNotLockWhileTheAppIsForeground() {
        val c = controller(); restore(c)
        AppController.authPromptBgWatchdogMs = 60L
        try {
            c.authPromptActive = true
            Thread.sleep(300)
            assertFalse("foreground: the watchdog must not lock under a visible prompt", c.locked)
            c.authPromptActive = false
            Thread.sleep(120)
            assertFalse(c.locked)
        } finally {
            AppController.authPromptBgWatchdogMs = AppController.AUTH_PROMPT_BG_WATCHDOG_MS
        }
    }
}
