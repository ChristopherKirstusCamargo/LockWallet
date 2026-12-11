package com.lockwallet.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.CS
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.data.backup.CloudProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start() }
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
}
