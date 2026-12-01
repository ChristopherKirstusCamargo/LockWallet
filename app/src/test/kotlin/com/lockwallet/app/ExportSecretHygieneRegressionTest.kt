package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.ExportState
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
 * 5.9.0 independent audit — RF-01 regression (full line-by-line review of 5.8.0).
 *
 * The LWRP export flow kept the user's export password (the secret that protects the seed inside the
 * recovery package) and the encrypted LWRP bytes referenced by `AppController.pendingExport` on two
 * failure paths:
 *
 *  1. `prepareExport`: if the system document picker cannot even launch (ROM without a document
 *     creator, ActivityNotFoundException), the secrets stayed referenced until some later lock —
 *     and `home()` did not clear them either.
 *  2. `onExportDestination`: if the SAF provider crashed while writing (`write` throwing), the
 *     trailing `clearExport()` never ran.
 *
 * Every test here fails on the pre-5.9.0 code and passes with the fix.
 */
@RunWith(RobolectricTestRunner::class)
class ExportSecretHygieneRegressionTest {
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

    /** Opens the export session exactly as the UI does (PIN → Authorize(ExportLwrp) → Export screen). */
    private fun openExportSession(c: AppController) {
        val id = c.wallets.first().id
        c.submitPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray(), AuthPurpose.ExportLwrp(id)); c.await()
        assertNotNull("the export session must be open", c.opened)
        assertTrue(c.screen is Screen.Export)
    }

    private val exportPassword = "senha forte de exportacao 5.9"

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    // ------------------------------------------------------------------ RF-01: picker launch failure

    /** A picker that cannot launch (ActivityNotFoundException) must not leave the export secrets referenced. */
    @Test fun failedPickerLaunchClearsPendingExportAndFlag() {
        val c = controller(); restore(c); openExportSession(c)
        c.prepareExport(exportPassword.toCharArray()) { _ -> throw android.content.ActivityNotFoundException("no document creator") }
        c.await()
        assertNull("export secrets must be cleared when the picker fails to launch", c.pendingExport)
        assertFalse("the externalPicker flag must drop with the failed launch", c.externalPicker)
        assertNotNull("the user must see why the export did not start", c.error)
    }

    // ------------------------------------------------------------------ RF-01: hostile/crashing SAF provider

    /** A SAF provider that crashes mid-write must not keep the password and LWRP bytes alive. */
    @Test fun hostileWriteFailureClearsPendingExport() {
        val c = controller(); restore(c); openExportSession(c)
        c.prepareExport(exportPassword.toCharArray()) { } // picker "launches" as a no-op in tests
        c.await()
        assertNotNull("pending export exists before the destination answers", c.pendingExport)
        c.onExportDestination { _, _ -> throw RuntimeException("hostile SAF provider") }
        c.await()
        assertNull("export secrets must be cleared even when the write throws", c.pendingExport)
        assertNull("no fake success may be reported", c.exportResult)
        assertNotNull("the failure is surfaced to the user", c.error)
    }

    // ------------------------------------------------------------------ RF-01: navigation hygiene

    /** Leaving the export screen through home() must not carry export secrets either. */
    @Test fun homeClearsPendingExport() {
        val c = controller(); restore(c); openExportSession(c)
        c.prepareExport(exportPassword.toCharArray()) { }
        c.await()
        assertNotNull(c.pendingExport)
        c.home()
        assertNull("home() must clear pending export secrets", c.pendingExport)
        assertNull("the opened session is closed by home() as before", c.opened)
    }

    // ------------------------------------------------------------------ happy path unchanged

    /** The refactor must not change the verified-export flow: VERIFIED still marks the wallet backed up. */
    @Test fun verifiedExportStillReportsSuccessAndClearsSecrets() {
        val c = controller(); restore(c); openExportSession(c)
        val id = c.wallets.first().id
        assertFalse(c.backedUp.contains(id))
        c.prepareExport(exportPassword.toCharArray()) { }
        c.await()
        assertNotNull(c.pendingExport)
        c.onExportDestination { _, _ -> ExportState.VERIFIED }
        c.await()
        assertEquals(com.lockwallet.app.ui.S.EXPORT_VERIFIED, c.exportResult)
        assertNull("secrets are cleared after a successful export", c.pendingExport)
        assertTrue("the wallet is marked backed up", c.backedUp.contains(id))
    }
}
