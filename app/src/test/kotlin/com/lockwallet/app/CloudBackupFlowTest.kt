package com.lockwallet.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.CS
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.UnlockResult
import com.lockwallet.custody.local.exportCloudBackup
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.openCloudRecovery
import com.lockwallet.data.backup.AccessToken
import com.lockwallet.data.backup.CloudProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudBackupFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start(); it.cloud.onedriveClientId = ""; it.cloud.githubClientId = ""; it.cloud.googleClientId = "" }
    }

    @Test fun unconfiguredProvidersNeverOpenABrowser() {
        val c = controller()
        val opened = mutableListOf<String>()
        c.browserRunner = { opened += it }
        for (p in CloudProviderId.entries) {
            assertFalse(c.cloud.available(p))
            c.cloud.connect(p, githubAccepted = true)
            assertEquals(CS.NOT_CONFIGURED, c.cloud.message)
            assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        }
        assertTrue(opened.isEmpty())
    }

    @Test fun redirectWithoutPendingSignInIsIgnored() {
        val c = controller()
        c.cloud.onRedirect("lockwallet://oauth/onedrive?code=attacker&state=forged")
        assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        assertNull(c.cloud.account)
        assertNull(c.cloud.message)
    }

    @Test fun lockDropsTheCloudSession() {
        val c = controller()
        c.lockNow()
        assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        assertNull(c.cloud.provider)
        assertNull(c.cloudPreview)
    }

    @Test fun onlyTheExactOneDriveReturnResolvesToTheWallet() {
        val pm = ctx.packageManager
        fun resolves(u: String) = pm.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(ctx.packageName), 0,
        ).isNotEmpty()
        assertTrue(resolves("lockwallet://oauth/onedrive?code=x&state=y"))
        for (u in listOf("lockwallet://oauth/github", "lockwallet://oauth/onedrive/extra", "lockwallet://evil/onedrive",
            "lockwallet://send?to=x", "https://oauth/onedrive")) assertFalse(u, resolves(u))
    }

    // Phase 6: a sign-in result that lands after the session ended must be wiped, never adopted.
    @Test fun lateSignInTokenAfterDisconnectOrLockIsWipedNotAdopted() {
        val c = controller()
        c.browserRunner = { }
        c.cloud.onedriveClientId = "onedrive-test-client"
        c.cloud.connect(CloudProviderId.MICROSOFT_ONEDRIVE)
        assertEquals(CloudState.AUTHORIZING, c.cloud.state)
        val started = c.cloud.epoch
        c.lockNow()
        val now = System.currentTimeMillis()
        val late = AccessToken("late-token".toCharArray(), now + 3_600_000)
        runBlocking { c.cloud.onToken(late, started) }
        assertFalse(late.isUsable(now))
        assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        assertNull(c.cloud.provider); assertNull(c.cloud.account)
    }

    @Test fun tokenFromAnEarlierSignInNeverReachesTheNextOne() {
        val c = controller()
        c.browserRunner = { }
        c.cloud.onedriveClientId = "onedrive-test-client"
        c.cloud.connect(CloudProviderId.MICROSOFT_ONEDRIVE)
        val first = c.cloud.epoch
        c.cloud.connect(CloudProviderId.MICROSOFT_ONEDRIVE) // a new attempt (or another provider) supersedes it
        val now = System.currentTimeMillis()
        val stale = AccessToken("stale-token".toCharArray(), now + 3_600_000)
        runBlocking { c.cloud.onToken(stale, first) }
        assertFalse(stale.isUsable(now))
        assertEquals(CloudState.AUTHORIZING, c.cloud.state)
        assertNull(c.cloud.account)
    }

    @Test fun cloudRecoveryFinishingAfterLockIsWipedInsteadOfParked() {
        val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
        val pw = "abandon ability able about above absent absorb abstract"
        val src = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        val phrase = "neither lonely flavor argue grass remind eye tag avocado spot unusual intact"
        val w = PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            src.seal(src.beginNewVault(AuthMode.PIN_ONLY), m, m.discover(1)[0], "Origem", newPin = pin.toCharArray())
        }
        val bytes = (src.completeUnlock(src.beginUnlock(w.id), pin.toCharArray()) as UnlockResult.Success).session
            .use { it.exportCloudBackup(pw.toCharArray()) }.bytes()

        val c = controller()
        c.startFlow(FlowMode.RESTORE)
        val started = c.draft
        val late = c.provider.openCloudRecovery(bytes, pw.toCharArray())
        c.lockNow()
        c.acceptCloudRecovery(late, started)
        assertNull(c.cloudPreview)
        assertTrue(runCatching { late.material.account(late.material.suggested!!.profile, 0) }.isFailure)

        // Control: the same result under the still-current draft is offered for confirmation.
        c.startFlow(FlowMode.RESTORE)
        val ok = c.provider.openCloudRecovery(bytes, pw.toCharArray())
        c.acceptCloudRecovery(ok, c.draft)
        assertTrue(c.cloudPreview === ok)
        c.dropCloudPreview()
    }
}
