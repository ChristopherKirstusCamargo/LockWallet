package com.lockwallet.app

import android.content.Context
import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.app.policy.Lookalike
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.app.update.AppUpdater
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.price.PriceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class RedTeam590AppRegressionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun updSigRejectsSideloadedNonOfficialCertWhenOfficialPinActive() {
        val apk = tmp.newFile("sideload.apk").apply { writeBytes("payload".toByteArray()) }
        val sha = AppUpdater.bytesToHex(MessageDigest.getInstance("SHA-256").digest(apk.readBytes()))
        val rogueCert = "aa".repeat(32)
        val res = AppUpdater.verifyDownloadedApk(
            apkFile = apk,
            expectedSha256Hex = sha,
            installedPackageName = "com.lockwallet.app",
            installedVersionCode = 29L,
            installedCertSha256Hex = rogueCert,
            inspector = AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 30L, rogueCert) },
            pinnedOfficialCertSha256Hex = AppUpdater.OFFICIAL_SIGNING_CERT_SHA256,
        )
        assertTrue(res is AppUpdater.VerifyResult.Rejected)
    }

    @Test fun clipBidiStripsUnicodeBidiOverridesFromContactAndLightningLabels() {
        val store = object : SendPolicy.Store {
            val m = HashMap<String, String>()
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        }
        val sp = SendPolicy(store)
        val addr = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        val evil = "Alice\u202Eevil\u2066"
        val c = sp.addContact(addr, evil, 1_800_000_000_000L)
        assertEquals("Aliceevil", c.name)

        val lp = LightningPolicy(File(tmp.root, "lp.json"))
        val t = lp.addTrustedAddress(addr, evil, 1_800_000_000_000L, 1, 100L)
        assertEquals("Aliceevil", t.label)
    }

    @Test fun lka01Detects4Plus2VanityAddressPoisoning() {
        val real = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        val fake = real.take(4) + "22222222222222222222222222222222222222" + real.takeLast(2)
        assertTrue(Lookalike.similar(fake, real))
    }

    @Test fun phrsIdleAndBioArpsLockUnconditionally() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val custodyDir = tmp.newFolder("custody")
        val dataDir = tmp.newFolder("data")
        val p = LocalSecureProvider(custodyDir, SoftKek(), Clock())
        val c = AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx),
            PriceService(emptyList(), { 0L }),
            { _, _ -> true },
            transport = AppFakeRpc(),
            dataDir = dataDir,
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
        c.go(Screen.ShowPhrase)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + 1_000L)
        assertFalse(c.locked)
        c.checkIdle(base + AppController.PHRASE_MAX_IDLE_MS + 2_000L)
        assertTrue("Phrase screen must idle-lock after 10 min", c.locked)

        // BIO-ARPS: watchdog locks even if foreground remained true
        c.submitPin("839174".toCharArray(), null)
        awaitBusy()
        assertFalse(c.locked)
        AppController.authPromptMaxMs = 60L
        try {
            c.authPromptActive = true
            val end = System.currentTimeMillis() + 5_000
            while (!c.locked && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue("Watchdog must lock unconditionally", c.locked)
        } finally {
            AppController.authPromptMaxMs = AppController.AUTH_PROMPT_MAX_MS
        }
    }

    private fun onboardingController(): AppController {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val custodyDir = tmp.newFolder("custody-onboarding")
        val dataDir = tmp.newFolder("data-onboarding")
        val p = LocalSecureProvider(custodyDir, SoftKek(), Clock())
        return AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx),
            PriceService(emptyList(), { 0L }),
            { _, _ -> true },
            transport = AppFakeRpc(),
            dataDir = dataDir,
        ).also { it.start() }
    }

    private fun awaitIdle(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertFalse("busy timed out", c.busy)
    }

    @Test fun firstOnboardingPhraseScreenIdleLocksWithoutVault() {
        // M-13: the idle loop must also run during the first onboarding (no vault yet): a phrase left
        // on screen in the foreground must lock (discard the draft) after the 10-minute ceiling.
        val c = onboardingController()
        c.onResume()
        c.startFlow(FlowMode.CREATE)
        c.generatePhrase()
        awaitIdle(c)
        assertEquals(Screen.ShowPhrase, c.screen)
        assertFalse(c.vaultPresent)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + AppController.PHRASE_MAX_IDLE_MS - 60_000L)
        assertEquals("under the ceiling the draft must survive", Screen.ShowPhrase, c.screen)
        assertTrue(c.draft != null)
        c.checkIdle(base + AppController.PHRASE_MAX_IDLE_MS + 2_000L)
        assertEquals("phrase screen must idle-lock during first onboarding", Screen.Home, c.screen)
        assertEquals(null, c.draft)
    }

    @Test fun phraseCeilingDoesNotRestartAcrossShowPhraseQuizNavigation() {
        // L-48: the 10-minute ceiling runs per phrase-display session, not per visit: going
        // ShowPhrase -> Quiz -> ShowPhrase must not restart it.
        val c = onboardingController()
        c.onResume()
        c.startFlow(FlowMode.CREATE)
        c.generatePhrase()
        awaitIdle(c)
        assertEquals(Screen.ShowPhrase, c.screen)
        val base = android.os.SystemClock.elapsedRealtime()
        c.checkIdle(base + 9 * 60_000L)
        assertEquals(Screen.ShowPhrase, c.screen)
        c.go(Screen.Quiz)
        c.go(Screen.ShowPhrase)
        c.checkIdle(base + AppController.PHRASE_MAX_IDLE_MS + 2_000L)
        assertEquals("ceiling must run from the first phrase entry, not the last navigation", Screen.Home, c.screen)
        assertEquals(null, c.draft)
    }
}
