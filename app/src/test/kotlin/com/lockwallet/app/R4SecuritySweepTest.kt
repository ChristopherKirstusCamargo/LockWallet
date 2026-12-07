package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.rpc.LightningMultiplier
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

/**
 * R4 sweep regressions (see docs in lockwallet-notes/r4/foundations.md).
 *
 * R4-S1: Envio Relâmpago must obey contacts-only mode (24 h aging) and the daily limit exactly like a regular send,
 * both when the transfer is prepared and again right before signing.
 */
@RunWith(RobolectricTestRunner::class)
class R4SecuritySweepTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(20)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("operation timed out", !c.busy)
    }

    /** PIN-only device: every Relâmpago transfer goes through the PIN screen (keeps the test free of biometrics). */
    private fun newController(rpc: AppFakeRpc): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(false)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        val c = AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL }, PriceService(emptyList(), { 0L }), { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder(),
        )
        c.start()
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray())
        await(c)
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Principal")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        await(c)
        c.home()
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertNotNull(c.chain.lightningPolicy.trustedAddress(trusted1))
        return c
    }

    @Test fun lightningRespectsContactsOnlyModeAtPrepareTime() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        c.chain.policy.enableAllowlist()

        // Trusted for Relâmpago but not an aged contact: blocked, nothing prepared or sent.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertNotNull(c.error)
        assertTrue(c.error!!.contains("contatos"))
        assertEquals(null, c.chain.lightningPrepared)
        assertEquals(0, rpc.sent.size)

        // Added as a contact: still blocked during the 24 h aging.
        c.chain.policy.addContact(trusted1, "Pessoal", rpc.blockTimeSec * 1000)
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertNotNull(c.error)
        assertEquals(0, rpc.sent.size)

        // After 24 h on the network clock the contact is usable, and the transfer goes through the
        // Lightning Review screen and then the PIN screen. M-24: nothing is sent before the review.
        rpc.blockTimeSec += 24 * 3600 + 5
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        c.chain.authorizeLightning(); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
        assertEquals(1, rpc.sent.distinct().size)
    }

    @Test fun lightningRechecksContactsOnlyModeRightBeforeSigning() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        // Prepared while no protection is on — the review is confirmed first…
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        c.chain.authorizeLightning(); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        // …then contacts-only mode is switched on before the PIN is entered: the signature must be refused.
        c.chain.policy.enableAllowlist()
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
        assertEquals(0, rpc.sent.size)
        assertNotNull(c.error)
    }

    @Test fun lightningStillWorksWithNoProtectionsOn() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        c.chain.sendLightningSol(trusted1, "0,2", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        // T7 / L-43: the PIN screen shows only the intent summary before signing, so the
        val summary = c.chain.lightningPrepared!!.intent.summary
        assertTrue("PIN summary must disambiguate the label with the address ($summary)",
            summary.contains("Pessoal (GcXb…GDBBv)"))
        assertEquals(Screen.LightningReview, c.screen)
        c.chain.authorizeLightning(); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
        assertEquals(1, rpc.sent.distinct().size)
    }

    /** R4-S3: only a strictly newer dotted version is offered as an update. */
    @Test fun updaterOffersOnlyStrictlyNewerTags() {
        val u = com.lockwallet.app.update.AppUpdater
        assertEquals(true, u.isNewerTag("v5.9.1", "5.9.0"))
        assertEquals(true, u.isNewerTag("v5.10.0", "5.9.0"))
        assertEquals(true, u.isNewerTag("6", "5.9.0"))
        assertEquals(false, u.isNewerTag("v5.9.0", "5.9.0"))
        assertEquals(false, u.isNewerTag("v5.9", "5.9.0"))
        assertEquals(false, u.isNewerTag("v5.8.9", "5.9.0"))
        assertEquals(false, u.isNewerTag("v4.99.99", "5.9.0"))
        assertEquals(null, u.isNewerTag("lock-wallet", "5.9.0"))
        assertEquals(null, u.isNewerTag("v5.9.0-rc1", "5.9.0"))
        assertEquals(null, u.isNewerTag("v99999999999.0", "5.9.0"))
    }
}
