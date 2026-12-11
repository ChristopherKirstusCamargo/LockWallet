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
 * 5.XVIII: after leaving the app and unlocking again, the user returns to the screen they were on — but only for
 * allow-listed screens that hold no secret. Locking itself is unchanged: every secret and session is wiped.
 */
@RunWith(RobolectricTestRunner::class)
class ResumeAfterUnlockTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pinText = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.root, SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true })
            .also { it.start() }
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(20)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("operation timed out", !busy)
    }

    private fun createWallet(c: AppController): String {
        c.startFlow(FlowMode.CREATE)
        c.draft!!.words = 12
        c.generatePhrase(); c.await()
        c.beginQuiz(); c.await()
        c.quizPassed()
        c.submitName("Main")
        c.setNewPin(pinText.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        c.await()
        return (c.screen as Screen.Detail).walletId
    }

    private fun AppController.unlockWithPin() { submitPin(pinText.toCharArray(), null); await() }

    @Test fun safeScreensAreRestoredAfterLockAndUnlock() {
        val c = controller()
        val id = createWallet(c)
        val safe = listOf(
            Screen.Detail(id), Screen.Settings(SettingsSection.APPEARANCE), Screen.Settings(SettingsSection.SECURITY),
            Screen.Network, Screen.Contacts, Screen.Home,
        )
        for (s in safe) {
            c.go(s)
            c.lockNow()
            assertTrue(c.locked)
            assertEquals(Screen.Lock, c.screen)
            assertEquals(s, c.pendingResumeScreen)
            c.unlockWithPin()
            assertTrue(c.unlocked)
            assertEquals("unlock must return to $s", s, c.screen)
            assertNull("the target is consumed on use", c.pendingResumeScreen)
        }
    }

    @Test fun backgroundingTwiceKeepsTheTargetAndUnlockRestoresIt() {
        val c = controller()
        val id = createWallet(c)
        c.go(Screen.Detail(id))
        c.onPause(); c.onStop()
        assertTrue(c.locked)
        assertEquals(Screen.Detail(id), c.pendingResumeScreen)
        c.onStart(); c.onResume()
        assertTrue("returning to the foreground never unlocks by itself", c.locked)
        c.unlockWithPin()
        assertEquals(Screen.Detail(id), c.screen)
    }

    @Test fun sensitiveScreensAreNeverRestored() {
        val c = controller()
        val id = createWallet(c)
        val sensitive = listOf(
            Screen.Reveal(id), Screen.ShowPhrase, Screen.Quiz, Screen.Review, Screen.Export(id), Screen.Privacy,
            Screen.RestoreInput(RestoreKind.PHRASE), Screen.RestoreMethod, Screen.CloudRestore, Screen.CloudOnboard,
            Screen.Name, Screen.PinCreate, Screen.BioChoice, Screen.LightningSend, Screen.TxStatus("sig"),
            Screen.Authorize(AuthPurpose.Sign(id)), Screen.Settings(SettingsSection.LIGHTNING),
        )
        for (s in sensitive) {
            c.go(s)
            c.lockNow()
            assertNull("$s must never be remembered", c.pendingResumeScreen)
            c.unlockWithPin()
            assertEquals("$s must fall back to Home", Screen.Home, c.screen)
        }
    }

    @Test fun lockStillWipesEverySecretAndOpenSession() {
        val c = controller()
        val id = createWallet(c)
        c.go(Screen.Authorize(AuthPurpose.RevealPhrase(id)))
        c.submitPin(pinText.toCharArray(), AuthPurpose.RevealPhrase(id)); c.await()
        assertEquals(Screen.Reveal(id), c.screen)
        assertNotNull(c.opened)
        c.pendingExport = ByteArray(8) { 7 } to "secret".toCharArray()
        c.startFlow(FlowMode.RESTORE)
        assertNotNull(c.draft)
        c.go(Screen.Reveal(id))
        c.lockNow()
        assertNull(c.opened)
        assertNull(c.draft)
        assertNull(c.pendingExport)
        assertFalse(c.unlocked)
        assertFalse(c.lightningSettingsAuthorized)
        assertNull(c.pendingResumeScreen)
        c.unlockWithPin()
        assertEquals(Screen.Home, c.screen)
        assertNull(c.opened)
    }

    @Test fun aTargetWhoseWalletOrDataIsGoneFallsBackHome() {
        val c = controller()
        createWallet(c)
        for (s in listOf(Screen.Detail("missing"), Screen.Token("missing"), Screen.StakeAccount("missing"), Screen.Send("missing"))) {
            c.go(s)
            c.lockNow()
            assertEquals(s, c.pendingResumeScreen)
            c.unlockWithPin()
            assertEquals(Screen.Home, c.screen)
        }
    }

    @Test fun emergencyLockAlwaysReturnsHome() {
        val c = controller()
        val id = createWallet(c)
        c.go(Screen.Detail(id))
        c.lockdown()
        assertTrue(c.locked)
        assertNull(c.pendingResumeScreen)
    }

    @Test fun classificationIsAnAllowList() {
        assertEquals(Screen.Network, resumableAfterLock(Screen.Network))
        assertEquals(Screen.Send(null), resumableAfterLock(Screen.Send(null)))
        assertEquals(Screen.Settings(SettingsSection.WALLETS), resumableAfterLock(Screen.Settings(SettingsSection.WALLETS)))
        assertNull(resumableAfterLock(Screen.Settings(SettingsSection.LIGHTNING)))
        assertNull(resumableAfterLock(Screen.Lock))
        assertNull(resumableAfterLock(Screen.Warning))
        assertNull(resumableAfterLock(Screen.Length))
        assertNull(resumableAfterLock(Screen.Export("w")))
        assertNull(resumableAfterLock(Screen.Authorize(AuthPurpose.OpenLightningSettings)))
    }
}
