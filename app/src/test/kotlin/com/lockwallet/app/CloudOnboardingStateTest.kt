package com.lockwallet.app

import android.content.Context
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.data.backup.AccessToken
import com.lockwallet.data.backup.BackupObjectName
import com.lockwallet.data.backup.CloudBackupStorage
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.backup.EncryptedBackupBlob
import com.lockwallet.data.backup.RemoteBackup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Storage whose listing fails after the account was read, as a flaky provider would. */
private class ListFailingStorage(private val inner: FakeCloudStorage = FakeCloudStorage()) : CloudBackupStorage by inner {
    override fun list(token: AccessToken): List<RemoteBackup> = throw IllegalStateException("listing failed")
    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup = inner.create(token, name, blob)
}

/** Regression: cloud onboarding must never hang on "searching for backup". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudOnboardingStateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun controller(storage: CloudBackupStorage): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also {
            it.start()
            it.cloud.googleClientId = "123-test.apps.googleusercontent.com"
            it.cloud.storageFactory = { storage }
            it.googleAuthorizer = { GoogleAuthResult.Token("google-test-token".toCharArray()) }
        }
    }

    private fun until(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(10) }
    }

    /** Reads [block] inside a snapshot and returns how many state objects it observed. */
    private fun observedReads(block: () -> Unit): Int {
        var reads = 0
        val s = Snapshot.takeSnapshot(readObserver = { reads++ })
        try { s.enter(block) } finally { s.dispose() }
        return reads
    }

    @Test fun draftFieldsAreObservableComposeState() {
        val d = Draft(FlowMode.CREATE)
        assertTrue(observedReads { d.cloudCreate } > 0)
        assertTrue(observedReads { d.material } > 0)
        assertTrue(observedReads { d.account } > 0)
    }

    @Test fun emptyAccountFlipsCloudCreateAndPreparesMaterial() {
        val c = controller(FakeCloudStorage())
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("cloud create decided") { c.draft?.cloudCreate == true }
        until("material prepared") { c.draft?.material != null && !c.busy }
        assertTrue(c.draft!!.cloudCreate)
        assertNotNull(c.draft!!.material)
        assertEquals(Screen.CloudOnboard, c.screen)
    }

    @Test fun listingFailureAfterAccountEndsInFailedInsteadOfSearching() {
        val c = controller(ListFailingStorage())
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("failure surfaced") { c.cloud.state == CloudState.FAILED }
        assertNotNull(c.cloud.account)
        assertNotNull(c.cloud.message)
        assertEquals(Screen.CloudOnboard, c.screen)
    }
}
