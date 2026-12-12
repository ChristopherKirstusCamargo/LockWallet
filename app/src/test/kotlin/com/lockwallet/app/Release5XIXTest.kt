package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.avatarInitial
import com.lockwallet.app.ui.feeCapBelowBase
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.backup.CloudAccount
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.rpc.FeePreference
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

/** 5.XIX: avatar initials, fee ceilings below the base fee, single-account cloud backups and the photo picker session. */
@RunWith(RobolectricTestRunner::class)
class Release5XIXTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start() }
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    private fun restore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.await()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.await()
    }

    @Test fun avatarInitialIsOneWholeCharacter() {
        assertEquals("O", avatarInitial("  olivia"))
        assertEquals("L", avatarInitial("   "))
        assertEquals("É", avatarInitial("élan"))
        assertEquals("\uD83D\uDE80", avatarInitial("\uD83D\uDE80 rocket"))
    }

    @Test fun feeCeilingBelowBaseFeeIsAllowedAndFlagged() {
        assertEquals(1L, FeePreference.parseCap("1"))
        assertEquals(4_999L, FeePreference.parseCap("4999"))
        assertNull(FeePreference.parseCap("0"))
        assertTrue(feeCapBelowBase(4_999L))
        assertFalse(feeCapBelowBase(5_000L))
        assertFalse(feeCapBelowBase(null))
        assertEquals(1L, FeePreference(maxTotalLamports = 1L).maxTotalLamports)
        assertEquals(1L, decodeFeePreference("FAST", 1L).maxTotalLamports)
    }

    @Test fun oneDriveIsNeverOfferedToTheUser() {
        assertEquals(listOf(CloudProviderId.GOOGLE_DRIVE, CloudProviderId.GITHUB_GIST), CloudBackupFlow.USER_PROVIDERS)
        val c = controller()
        assertFalse(CloudProviderId.MICROSOFT_ONEDRIVE in c.cloud.userProviders())
    }

    @Test fun boundWalletOnlyAcceptsItsProviderAndAccount() {
        val google = CloudAccount(CloudProviderId.GOOGLE_DRIVE, "Ana", null, null, "perm-123")
        val b = CloudBinding.of(google)
        assertTrue(b.matches(CloudProviderId.GOOGLE_DRIVE, "perm-123"))
        assertFalse("another Google account", b.matches(CloudProviderId.GOOGLE_DRIVE, "perm-999"))
        assertFalse("unknown account id", b.matches(CloudProviderId.GOOGLE_DRIVE, null))
        assertFalse("another provider", b.matches(CloudProviderId.GITHUB_GIST, "perm-123"))
        assertEquals(b, CloudBinding.decode(b.encode()))
        assertFalse("the account id itself is never stored", b.encode().contains("perm-123"))
        assertNull(CloudBinding.decode("garbage"))
        assertNull(CloudBinding.decode(null))
    }

    @Test fun boundWalletOffersOnlyItsProviderAndBindingIsPerWallet() {
        val c = controller()
        val b = CloudBinding.of(CloudAccount(CloudProviderId.GOOGLE_DRIVE, "Ana", null, null, "perm-1"))
        c.prefs.setCloudBinding("w1", b)
        assertEquals(b, c.prefs.cloudBinding("w1"))
        assertNull(c.prefs.cloudBinding("w2"))
        c.cloud.binding = b
        assertEquals(listOf(CloudProviderId.GOOGLE_DRIVE), c.cloud.userProviders())
        c.cloud.binding = null
        c.prefs.setCloudBinding("w1", null)
        assertNull(c.prefs.cloudBinding("w1"))
    }

    @Test fun galleryPickKeepsTheSessionAndClearsTheFlagOnReturn() {
        val c = controller()
        restore(c)
        val id = c.wallets.first().id
        c.beginProfilePhotoPick(id)
        c.onPause(); c.onStop()
        assertTrue("opening the gallery must not lock mid-pick", c.unlocked)
        c.onStart()
        assertEquals(id, c.endProfilePhotoPick())
        c.onResume()
        assertTrue(c.unlocked)
        assertFalse(c.externalPicker)
        assertNull("no post-unlock detour when the session survived", c.profilePhotoReturnWalletId)
    }

    @Test fun abandonedGalleryStillLocksAfterTheWatchdog() {
        val c = controller()
        restore(c)
        val id = c.wallets.first().id
        c.externalPickerBgMaxMs = 150L
        c.beginProfilePhotoPick(id)
        c.onPause(); c.onStop()
        val end = System.currentTimeMillis() + 5_000
        while (c.unlocked && System.currentTimeMillis() < end) Thread.sleep(20)
        assertFalse("LW-02 watchdog must still lock an abandoned gallery", c.unlocked)
        assertEquals("a late photo still knows its wallet", id, c.endProfilePhotoPick())
        assertEquals("after the lock, unlocking returns to that profile", id, c.profilePhotoReturnWalletId)
    }

    @Test fun curatedListHoldsOnlyTheVerifiedWellKnownOperators() {
        assertEquals(listOf("Helius", "Jupiter", "Jito", "Anza", "Solflare", "Laine", "Everstake", "Nansen"), Curated.LIST.map { it.name })
        assertEquals("he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk", Curated.find("he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk")!!.vote)
    }
}
