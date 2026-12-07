package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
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
 * H-04 (audit 5.12.0): the V-05 nets only ran in the foreground. A flag raised and then abandoned (Home /
 * app switch while the picker is up) was never re-evaluated — `checkIdle` returns early off-screen — so the
 * vault sat unlocked in the background past the 3 min ceiling and reopening the app days later resumed the
 * live session without a PIN, with `pendingExport` still in memory. Two nets close it: a watchdog Job
 * started on every raise locks the vault at the ceiling even off-screen, and `onResume` locks immediately
 * if it finds a stale flag.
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

    // ------------------------------------------------------------------ H-04

    /** The audit's exploit, end to end: flag raised, picker abandoned via Home, app left in the background.
     *  The watchdog must lock the vault at the ceiling even though no foreground callback ever runs, and the
     *  pending export secrets must be wiped — not left in memory for a days-later reopen. */
    @Test fun abandonedExternalPickerWatchdogLocksTheVaultAndWipesPendingExport() {
        val c = controller(); restore(c)
        assertFalse(c.locked)
        c.pendingExport = byteArrayOf(1, 2, 3) to "export-pw".toCharArray()
        AppController.externalPickerWatchdogMs = 60L // tests shrink the 3 min production watchdog
        try {
            // The user opens the export picker, then presses Home instead of picking a destination.
            c.externalPicker = true
            c.onPause(); c.onStop()
            assertFalse("picker just opened: no lock yet", c.locked)
            // …the app sits in the background. No onResume, no checkIdle — only the watchdog can fire.
            val end = System.currentTimeMillis() + 5_000
            while (!c.locked && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue("H-04: the watchdog must lock the vault past the ceiling, even off-screen", c.locked)
            assertFalse("H-04: the stale flag must be dropped by the watchdog", c.externalPicker)
            assertNull("H-04: lockNow() must wipe the pending export secrets", c.pendingExport)
        } finally {
            AppController.externalPickerWatchdogMs = AppController.EXTERNAL_PICKER_STALE_MS
        }
    }

    /** Second net, isolated from the watchdog: the flag goes stale while the watchdog Job provably never
     *  fires (armed with a 1 h delay), and the return itself must lock — reopening days later must never
     *  render unlocked content. */
    @Test fun staleExternalPickerLocksOnResumeEvenIfTheWatchdogNeverFired() {
        val c = controller(); restore(c)
        assertFalse(c.locked)
        AppController.externalPickerWatchdogMs = 3_600_000L // watchdog armed with a 1 h delay: cannot fire here
        try {
            c.externalPicker = true
            c.onPause(); c.onStop()
            // The ceiling for the onResume check is now shrunk; the already-armed watchdog still waits 1 h.
            AppController.externalPickerWatchdogMs = 50L
            Thread.sleep(100)
            assertFalse("precondition: the watchdog must not have locked yet", c.locked)
            assertTrue("precondition: the flag must still be raised", c.externalPicker)
            c.onStart(); c.onResume()
            assertTrue("H-04: a stale flag on resume must lock the vault before any content renders", c.locked)
            assertFalse("H-04: the stale flag must be dropped on resume", c.externalPicker)
        } finally {
            AppController.externalPickerWatchdogMs = AppController.EXTERNAL_PICKER_STALE_MS
        }
    }

    /** The legitimate flow survives: a quick return from a system screen (fresh flag) keeps the session and
     *  the pending export — only a STALE flag locks on resume. */
    @Test fun freshExternalPickerOnResumeKeepsSessionAndPendingExport() {
        val c = controller(); restore(c)
        assertFalse(c.locked)
        c.pendingExport = byteArrayOf(1, 2, 3) to "export-pw".toCharArray()
        c.externalPicker = true
        c.onPause(); c.onStop()
        c.onStart(); c.onResume()
        assertFalse("fresh flag: the in-progress export flow continues unlocked", c.locked)
        assertFalse("fresh flag: dropped on resume", c.externalPicker)
        assertNotNull("fresh flag: the pending export must survive a quick return", c.pendingExport)
    }

    /** Guard rail: with no vault yet (restore-from-file during onboarding) there is no session to lock, and
     *  the watchdog must not discard the in-progress restore draft — it only drops the flag. */
    @Test fun externalPickerWatchdogDoesNotDiscardRestoreDraftBeforeAnyVaultExists() {
        val c = controller()
        c.startFlow(FlowMode.RESTORE)
        assertNotNull(c.draft)
        AppController.externalPickerWatchdogMs = 60L
        try {
            c.externalPicker = true
            val end = System.currentTimeMillis() + 5_000
            while (c.externalPicker && System.currentTimeMillis() < end) Thread.sleep(20)
            assertFalse("H-04: the watchdog must still drop the flag with no vault", c.externalPicker)
            assertNotNull("H-04: no vault yet — the watchdog must not discard the restore draft", c.draft)
            assertEquals("H-04: no vault yet — no lock screen", Screen.RestoreMethod, c.screen)
            assertFalse(c.locked)
        } finally {
            AppController.externalPickerWatchdogMs = AppController.EXTERNAL_PICKER_STALE_MS
        }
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
