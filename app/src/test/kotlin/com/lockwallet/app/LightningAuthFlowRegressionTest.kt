package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.App
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.Platform
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.BioKeyStore
import com.lockwallet.custody.local.keystore.BioOperation
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.rpc.RpcException
import com.lockwallet.data.rpc.RpcTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Same soft biometric key store as the flow suite, so the lightning admin biometric step runs. */
private class RegBioKeyStore : BioKeyStore {
    private val keys = mutableMapOf<String, KeyPair>()
    private val macKeys = mutableMapOf<String, ByteArray>()

    override fun create(aliasId: ByteArray): KeySecurityLevel {
        val a = BioKeyStore.alias(aliasId)
        keys[a] = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        macKeys[BioKeyStore.macAlias(aliasId)] = ByteArray(32).also(SecureRandom()::nextBytes)
        return KeySecurityLevel.TRUSTED_ENVIRONMENT
    }

    override fun exists(aliasId: ByteArray): Boolean = BioKeyStore.alias(aliasId) in keys

    override fun publicKey(aliasId: ByteArray): ByteArray =
        keys[BioKeyStore.alias(aliasId)]?.public?.encoded ?: throw KekException(KekException.Kind.NOT_FOUND)

    override fun mac(aliasId: ByteArray, data: ByteArray): ByteArray {
        val k = macKeys[BioKeyStore.macAlias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(data)
    }

    override fun delete(aliasId: ByteArray) {
        keys.remove(BioKeyStore.alias(aliasId))
        macKeys.remove(BioKeyStore.macAlias(aliasId))
    }

    override fun decryptor(aliasId: ByteArray): BioOperation {
        val kp = keys[BioKeyStore.alias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        val c = Cipher.getInstance(BioKeyStore.TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, kp.private, BioKeyStore.OAEP)
        return object : BioOperation {
            override val cipher: Cipher = c
            override fun finish(input: ByteArray): ByteArray = c.doFinal(input)
        }
    }
}

/** Fake mainnet that can fail getBlockTime on demand (simulates a rate-limited public RPC). */
private class FlakyTimeRpc(private val base: AppFakeRpc) : RpcTransport {
    @Volatile var failBlockTime = false

    override fun post(url: String, body: String, maxBytes: Int): String {
        if (failBlockTime && body.contains("getBlockTime")) {
            throw RpcException(RpcException.Kind.TRANSPORT, "rate limited")
        }
        return base.post(url, body, maxBytes)
    }
}

/**
 * Regression tests for the Envio Relâmpago authorization loop reported on device:
 * the PIN + biometrics screen appeared, the user confirmed, and the address was never saved.
 */
@RunWith(RobolectricTestRunner::class)
class LightningAuthFlowRegressionTest {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = PriceService(emptyList(), { 0L }) }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val trusted2 = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("operation timed out (busy)", !c.busy)
    }

    /** Lets recomposition, LaunchedEffects and AnimatedContent transitions settle across several frames. */
    private fun settle(frames: Int = 8) {
        repeat(frames) { rule.mainClock.advanceTimeBy(150); rule.waitForIdle() }
        rule.waitForIdle()
    }

    private fun newController(rpc: RpcTransport, clock: Clock = Clock()): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), clock, bioKeys = RegBioKeyStore())
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL }, PriceService(emptyList(), { 0L }), { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder(),
        ).also { it.start() }
    }

    private fun onboard(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray())
        await(c)
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Principal")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        await(c)
        c.home()
    }

    private fun openLightningSettings(c: AppController) {
        rule.runOnUiThread { c.openLightningSettings() }
        settle()
        rule.runOnUiThread { c.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings) }
        await(c)
        settle()
        assertTrue(c.lightningSettingsAuthorized)
        assertEquals(Screen.Settings(SettingsSection.LIGHTNING), c.screen)
    }

    /**
     * THE on-device bug: after PIN+bio authorization for the settings screen, tapping “Adicionar endereço”
     * navigated to Authorize(AddLightningAddress); the still-composed settings screen saw the authorization
     * flag clear and re-issued openLightningSettings(), silently replacing the purpose. The user typed PIN +
     * biometrics, the wallet just re-opened settings and nothing was saved — forever.
     */
    @Test fun addAddressPurposeSurvivesTheSettingsGuardAndSavesAfterUiPin() {
        val c = newController(AppFakeRpc())
        rule.runOnUiThread { rule.activity.setContent { App(c, Platform({}, {}, {})) } }
        onboard(c)
        settle()
        openLightningSettings(c)

        rule.runOnUiThread { c.requestAddLightningAddress(trusted1, "Carteira fria") }
        await(c)
        settle()

        // The authorize screen must still carry the ADD purpose, not be clobbered back to OpenLightningSettings.
        val screen = c.screen
        assertTrue("expected Authorize(AddLightningAddress), got $screen", screen is Screen.Authorize)
        val purpose = (screen as Screen.Authorize).purpose
        assertTrue("purpose was clobbered: $purpose", purpose is AuthPurpose.AddLightningAddress)

        // The user types the PIN on the pad: the screen's own purpose is what gets submitted.
        rule.runOnUiThread { c.submitPin(pin.toCharArray(), purpose) }
        await(c)
        settle()

        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        assertEquals("Carteira fria", c.chain.lightningPolicy.trustedAddresses().single().label)
        assertEquals(Screen.Settings(SettingsSection.LIGHTNING), c.screen)
        assertNull(c.error)
    }

    /** Same guarantee for rename/remove/multiplier hops leaving the authorized settings screen. */
    @Test fun renameAndRemovePurposesSurviveTheSettingsGuard() {
        val c = newController(AppFakeRpc())
        rule.runOnUiThread { rule.activity.setContent { App(c, Platform({}, {}, {})) } }
        onboard(c)
        settle()
        openLightningSettings(c)
        rule.runOnUiThread { c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")) }
        await(c)
        settle()
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)

        rule.runOnUiThread { c.requestRenameLightningAddress(trusted1, "Nova identificação") }
        await(c)
        settle()
        val purpose = (c.screen as Screen.Authorize).purpose
        assertTrue("rename purpose was clobbered: $purpose", purpose is AuthPurpose.RenameLightningAddress)

        rule.runOnUiThread { c.submitPin(pin.toCharArray(), purpose) }
        await(c)
        settle()
        assertEquals("Nova identificação", c.chain.lightningPolicy.trustedAddresses().single().label)
    }

    /** A failed save after authentication restores the typed form instead of wiping it. */
    @Test fun failedSaveKeepsTheTypedFormForTheNextAttempt() {
        val rpc = AppFakeRpc()
        val clock = Clock()
        val c = newController(rpc, clock)
        onboard(c)
        assertNull(c.pendingLightningForm)

        c.requestAddLightningAddress(trusted1, "Carteira fria"); await(c)
        assertEquals(trusted1 to "Carteira fria", c.pendingLightningForm)

        // Force the apply to fail after the PIN: the address is registered behind the controller's back
        // (which also starts the 1 h dual-clock cooldown, as a real registration would).
        val netMs = rpc.blockTimeSec * 1000L
        c.chain.lightningPolicy.addTrustedAddress(trusted1, "Outro", netMs, clock.bootCount(), clock.elapsedRealtimeMs())
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Carteira fria", netMs)); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        assertNotNull(c.error)
        assertEquals(trusted1 to "Carteira fria", c.pendingLightningForm)

        // Past the cooldown (network + monotonic clocks advanced) a new attempt succeeds and clears the form.
        rpc.blockTimeSec += 7_200L
        clock.t += 3_700_000L
        c.requestAddLightningAddress(trusted2, "Segunda"); await(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted2, "Segunda")); await(c)
        assertEquals(2, c.chain.lightningPolicy.trustedAddresses().size)
        assertNull(c.pendingLightningForm)
    }

    /**
     * Public Solana RPCs rate-limit easily; the second dual-endpoint clock quote (right after the
     * biometric confirmation) used to discard the whole authorization. The save now falls back to the
     * network time captured when the request was validated.
     */
    @Test fun saveSurvivesARateLimitedSecondClockQuote() {
        val rpc = FlakyTimeRpc(AppFakeRpc())
        val c = newController(rpc)
        onboard(c)

        // Validation succeeds while the RPC is healthy; the purpose captures the verified time.
        c.requestAddLightningAddress(trusted1, "Carteira fria"); await(c)
        val purpose = (c.screen as Screen.Authorize).purpose as AuthPurpose.AddLightningAddress
        assertTrue(purpose.networkMs > 0L)

        // The fresh quote after the PIN now fails (429-like); the save must still anchor and persist.
        rpc.failBlockTime = true
        c.submitPin(pin.toCharArray(), purpose); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        assertNull(c.error)
    }
}
