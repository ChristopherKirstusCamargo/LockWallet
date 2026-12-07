package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.graphics.asAndroidBitmap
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
import com.lockwallet.data.price.CoinbaseChange
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.price.PriceSource
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RSA + HMAC stand-in for the hardware-backed biometric key store (same as LightningPolicyAndFlowTest). */
private class SimBioKeyStore : BioKeyStore {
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

private fun simPrice() = PriceService(listOf(object : PriceSource {
    override val name = "Teste"
    override fun fetch() = mapOf(Fiat.USD to BigDecimal("73.965"), Fiat.BRL to BigDecimal("436.24"))
}), { 0L }, change = CoinbaseChange { _, _ -> """{"open":"70","last":"73.5"}""".toByteArray() })

/**
 * Full-app layout simulation: drives the real composables through every screen and dumps PNG
 * screenshots for visual design review. Set LOCKWALLET_SHOTS to override the output directory
 * (default: build/layout-shots inside the module).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp")
class LayoutSimulationTest {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = simPrice() }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val trusted2 = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"
    private val shotsDir = File(System.getenv("LOCKWALLET_SHOTS") ?: "build/layout-shots")

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assert(!c.busy) { "operation timed out (busy)" }
    }

    /** Same capture as the design suite (decorView.draw): the whole window incl. glass layers. */
    private fun shot(name: String) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(60)
        rule.waitForIdle()
        lateinit var bmp: android.graphics.Bitmap
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
        }
        val dir = shotsDir.apply { mkdirs() }
        java.io.FileOutputStream(File(dir, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        assert(bmp.width > 0 && bmp.height > 0)
    }

    /** Steps the clock frame by frame so recomposition, LaunchedEffects and transitions all settle. */
    private fun settle(frames: Int = 10, stepMs: Long = 140) {
        repeat(frames) { rule.mainClock.advanceTimeBy(stepMs); rule.waitForIdle() }
        rule.waitForIdle()
    }

    /** Extra screenshot after scrolling the content down (tall screens render below the fold too). */
    private fun shotScrolled(name: String, swipes: Int = 2) {
        repeat(swipes) { rule.onRoot().performTouchInput { swipeUp() }; settle(4) }
        shot(name)
    }

    private fun onUi(block: () -> Unit) = rule.runOnUiThread { block() }

    /** Fake biometric answer; false cancels the prompt (used to keep the lock screen on for its shot). */
    private var bioOk = true

    private fun newController(): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock(), bioKeys = SimBioKeyStore())
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL; it.hideBalance = false },
            simPrice(), { _, _ -> bioOk }, transport = AppFakeRpc(), dataDir = tmp.newFolder(),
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

    @Test fun simulateEveryScreen() {
        // ---------- Phase 0: first run (the activity's own controller, no vault yet) ----------
        settle(16)
        shot("01-welcome-dark")
        onUi { C.dark = false }; settle(10)
        shot("02-welcome-light")
        onUi { C.dark = true }

        val c = newController()
        onUi { rule.activity.setContent { App(c, Platform({}, {}, {})) } }

        // ---------- Phase 1: create-flow screens ----------
        onUi { c.startFlow(FlowMode.CREATE) }; settle()
        shot("03-length")
        onUi { c.go(Screen.Warning) }; settle()
        shot("04-warning")
        onUi { c.generatePhrase() }; await(c); settle()
        shot("05-show-phrase")
        onUi { c.beginQuiz() }; await(c); settle()
        shot("06-quiz")

        // ---------- Phase 2: restore-flow screens (this is the wallet we keep) ----------
        onUi { c.startFlow(FlowMode.RESTORE) }; settle()
        shot("07-restore-method")
        onUi { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }; settle()
        shot("08-restore-input")
        onUi {
            c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray())
        }
        await(c); settle()
        shot("09-name")
        onUi { c.submitName("Principal"); c.go(Screen.PinCreate) }; settle()
        shot("10-pin-create")
        onUi { c.setNewPin(pin.toCharArray()) }; settle()
        shot("11-bio-choice")
        onUi { c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC) }; await(c)
        onUi { c.home() }; settle(12)

        // ---------- Phase 3: main tabs ----------
        shot("12-home-dark")
        onUi { c.tab = Tab.STAKE }; settle()
        shot("13-home-stake")
        onUi { c.tab = Tab.PRIVACY }; settle()
        shot("14-home-privacy")
        onUi { c.tab = Tab.HOME }; settle()
        onUi { C.dark = false }; settle(10)
        shot("15-home-light")
        onUi { C.dark = true }; settle(6)
        onUi { c.tab = Tab.SETTINGS }; settle()
        shot("16-home-settings")
        shotScrolled("16b-home-settings-bottom")

        // ---------- Phase 4: core flows ----------
        onUi { c.go(Screen.Receive) }; settle()
        shot("17-receive")
        onUi { c.go(Screen.Send()) }; settle()
        shot("18-send")
        shotScrolled("18b-send-bottom")
        onUi { c.chain.reviewSol(trusted1, "0.25", max = false) }; await(c); settle()
        shot("19-review")
        shotScrolled("19b-review-bottom")
        onUi { c.chain.cancelReview() }; settle(6)

        // ---------- Phase 5: Envio Relâmpago (empty → authorize → settings → add → filled) ----------
        onUi { c.go(Screen.LightningSend) }; settle()
        shot("20-lightning-send-empty")
        onUi { c.openLightningSettings() }; settle()
        shot("21-lightning-authorize-open")
        onUi { c.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings) }; await(c); settle()
        shot("22-lightning-settings-empty")
        shotScrolled("22b-lightning-settings-empty-bottom")
        onUi { c.requestAddLightningAddress(trusted1, "Carteira fria") }; await(c); settle()
        shot("23-lightning-authorize-add")
        onUi { c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Carteira fria")) }; await(c); settle()
        shot("24-lightning-settings-filled")
        shotScrolled("24b-lightning-settings-filled-bottom")
        // Manage sheet for a trusted address.
        rule.onNodeWithTag("lightning-trusted-$trusted1").performScrollTo().performClick(); settle(7)
        shot("25-trusted-manage-sheet")
        onUi { c.go(Screen.LightningSend) }; settle()
        shot("26-lightning-send-filled")
        onUi { C.dark = false }; settle(10)
        shot("27-lightning-send-filled-light")
        onUi { C.dark = true }; settle(6)
        // Full lightning transfer: M-24 review screen first, then authorize → transaction status screen.
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        onUi { c.chain.sendLightningSol(trusted1, "0.25", LightningMultiplier.X3, typedTail = "DBBv") }; await(c); settle()
        shot("27c-lightning-review")
        onUi { c.chain.authorizeLightning() }; await(c); settle()
        shot("28-tx-status")

        // ---------- Phase 6: settings sections ----------
        onUi { c.go(Screen.Settings(SettingsSection.WALLETS)) }; settle()
        shot("29-settings-wallets")
        onUi { c.go(Screen.Settings(SettingsSection.SECURITY)) }; settle()
        shot("30-settings-security")
        shotScrolled("30b-settings-security-bottom")
        onUi { c.go(Screen.Settings(SettingsSection.PRIVACY)) }; settle()
        shot("31-settings-privacy")
        onUi { c.go(Screen.Settings(SettingsSection.CURRENCY)) }; settle()
        shot("32-settings-currency")
        onUi { c.go(Screen.Settings(SettingsSection.APPEARANCE)) }; settle()
        shot("33-settings-appearance")
        onUi { c.go(Screen.Settings(SettingsSection.ABOUT)) }; settle()
        shot("34-settings-about")

        // ---------- Phase 7: remaining screens ----------
        onUi { c.go(Screen.Network) }; settle()
        shot("35-network")
        onUi { c.go(Screen.Contacts) }; settle()
        shot("36-contacts")
        onUi { c.go(Screen.StakeNew) }; settle()
        shot("37-stake-new")
        shotScrolled("37b-stake-new-bottom")
        onUi { c.go(Screen.SecurityCenter) }; settle()
        shot("38-security-center")
        onUi { c.lockNow() }
        bioOk = false // the auto prompt must not silently unlock the wallet before the capture
        settle(8)
        shot("39-lock")
        bioOk = true
    }
}

/** Small phone + large font: the same key screens under stress (no clipping or overflow allowed). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp", fontScale = 1.3f)
class LayoutStressTest {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = simPrice() }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val shotsDir = File(System.getenv("LOCKWALLET_SHOTS") ?: "build/layout-stress")

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assert(!c.busy) { "operation timed out (busy)" }
    }

    /** Same capture as the design suite (decorView.draw): the whole window incl. glass layers. */
    private fun shot(name: String) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(60)
        rule.waitForIdle()
        lateinit var bmp: android.graphics.Bitmap
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
        }
        val dir = shotsDir.apply { mkdirs() }
        java.io.FileOutputStream(File(dir, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        assert(bmp.width > 0 && bmp.height > 0)
    }

    /** Steps the clock frame by frame so recomposition, LaunchedEffects and transitions all settle. */
    private fun settle(frames: Int = 10, stepMs: Long = 140) {
        repeat(frames) { rule.mainClock.advanceTimeBy(stepMs); rule.waitForIdle() }
        rule.waitForIdle()
    }

    /** Extra screenshot after scrolling the content down (tall screens render below the fold too). */
    private fun shotScrolled(name: String, swipes: Int = 2) {
        repeat(swipes) { rule.onRoot().performTouchInput { swipeUp() }; settle(4) }
        shot(name)
    }
    private fun onUi(block: () -> Unit) = rule.runOnUiThread { block() }

    /** Fake biometric answer; false cancels the prompt (used to keep the lock screen on for its shot). */
    private var bioOk = true

    private fun newController(): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock(), bioKeys = SimBioKeyStore())
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL; it.hideBalance = false },
            simPrice(), { _, _ -> bioOk }, transport = AppFakeRpc(), dataDir = tmp.newFolder(),
        ).also { it.start() }
    }

    @Test fun keyScreensUnderSmallPhoneAndLargeFont() {
        settle(16)
        shot("S01-welcome")
        val c = newController()
        onUi { rule.activity.setContent { App(c, Platform({}, {}, {})) } }
        onboardStress(c)
        settle(12)
        shot("S02-home")
        onUi { c.go(Screen.Receive) }; settle()
        shot("S03-receive")
        onUi { c.go(Screen.Send()) }; settle()
        shot("S04-send")
        onUi { c.chain.reviewSol(trusted1, "0.25", max = false) }; await(c); settle()
        shot("S05-review")
        onUi { c.chain.cancelReview() }; settle(5)
        onUi { c.go(Screen.LightningSend) }; settle()
        shot("S06-lightning-send-empty")
        onUi { c.openLightningSettings() }; settle()
        shot("S07-lightning-authorize")
        onUi { c.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings) }; await(c); settle()
        onUi { c.requestAddLightningAddress(trusted1, "Carteira fria") }; await(c); settle()
        shot("S08-lightning-authorize-add")
        onUi { c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Carteira fria")) }; await(c); settle()
        shot("S09-lightning-settings-filled")
        onUi { c.go(Screen.LightningSend) }; settle()
        shot("S10-lightning-send-filled")
        onUi { c.tab = Tab.SETTINGS; c.go(Screen.Home) }; settle()
        shot("S11-home-settings")
        onUi { c.lockNow() }
        bioOk = false // the auto prompt must not silently unlock the wallet before the capture
        settle(8)
        shot("S12-lock")
        bioOk = true
    }

    private fun onboardStress(c: AppController) {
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
}
