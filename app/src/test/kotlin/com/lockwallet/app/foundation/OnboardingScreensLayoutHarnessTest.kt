package com.lockwallet.app.foundation

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.AppController
import com.lockwallet.app.AppFakeRpc
import com.lockwallet.app.AuthPurpose
import com.lockwallet.app.Clock
import com.lockwallet.app.Curated
import com.lockwallet.app.FlowMode
import com.lockwallet.app.MainActivity
import com.lockwallet.app.Prefs
import com.lockwallet.app.RestoreKind
import com.lockwallet.app.Screen
import com.lockwallet.app.SettingsSection
import com.lockwallet.app.SoftKek
import com.lockwallet.app.Tab
import com.lockwallet.app.TokenImages
import com.lockwallet.app.ui.App
import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.Platform
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.price.CoinbaseChange
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.price.PriceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

/**
 * Strict layout harness for the screens redesigned on r4-screens: the whole onboarding (welcome, phrase length,
 * warning, phrase hidden + revealed, quiz, restore method + input, name, PIN, vault protection), Receive and the
 * Security Center. Same matrix and audit as [MainScreensLayoutHarnessTest] (320–480 dp × 0.85–2.0 font, pt-BR,
 * English extremes, every language at 360 dp / 130 %), but with NO baseline: any clipped / ellipsized number,
 * glyph cut, mid-word split, text leaving the window or colliding fails. LW_FOUNDATION_SHOTS=/dir saves PNGs
 * under onboarding/<config>/.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h1000dp")
class OnboardingScreensLayoutHarnessTest(private val widthDp: Int, private val heightDp: Int, private val fontScale: Float, private val lang: AppLanguage) {
    companion object {
        @JvmStatic @Parameters(name = "w={0} h={1} font={2} {3}")
        fun data(): List<Array<Any>> = MainScreensLayoutHarnessTest.data()
    }

    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = price() }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true; I18n.resetForTests(manual = "pt-BR") }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val label = "w$widthDp-f${(fontScale * 100).toInt()}-${lang.tag}"
    private val shots: File? = LayoutAudit.shotsDir?.let { File(it, "onboarding/$label") }
    private val rpc = AppFakeRpc()
    private val problems = mutableListOf<LayoutAudit.Problem>()

    private fun price() = PriceService(listOf(object : PriceSource {
        override val name = "Teste"
        override fun fetch() = mapOf(Fiat.USD to BigDecimal("98765.43"), Fiat.BRL to BigDecimal("532198.77"))
    }), { 0L }, change = CoinbaseChange { _, _ -> """{"open":"70","last":"73.5"}""".toByteArray() })

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    private fun settle(frames: Int = 10, stepMs: Long = 140) = repeat(frames) { rule.mainClock.advanceTimeBy(stepMs); rule.waitForIdle() }
    private fun onUi(block: () -> Unit) = rule.runOnUiThread { block() }

    private fun shot(name: String) {
        settle(2, 60)
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val frame = rule.onNodeWithTag("lw-frame").getBoundsInRoot()
        problems += LayoutAudit.audit(root, "$label $name", windowHeightPx = with(rule.density) { frame.bottom.toPx() })
        val dir = shots ?: return
        lateinit var bmp: android.graphics.Bitmap
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            val px = with(rule.density) { widthDp.dp.roundToPx() to heightDp.dp.roundToPx() }
            val full = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(full))
            bmp = android.graphics.Bitmap.createBitmap(full, 0, 0, px.first.coerceAtMost(v.width), px.second.coerceAtMost(v.height))
        }
        dir.mkdirs()
        java.io.FileOutputStream(File(dir, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun scrolled(name: String) {
        repeat(2) { rule.onNodeWithTag("lw-frame").performTouchInput { swipeUp() }; settle(4) }
        shot(name)
    }

    private fun newController(): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        rpc.handlers["getBalance"] = { """{"context":{"slot":1},"value":4200000000123456789}""" }
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL; it.hideBalance = false; it.compactAmounts = true },
            price(), { _, _ -> true }, transport = rpc, dataDir = tmp.newFolder(),
        ).also { it.start() }
    }

    @Test fun onboardingReceiveAndSecurityCenterNeverClipOrOverlap() {
        settle(8)
        onUi { I18n.resetForTests(manual = lang.tag) }
        val c = newController()
        onUi {
            rule.activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                    Box(Modifier.size(widthDp.dp, heightDp.dp).testTag("lw-frame")) { App(c, Platform({}, {}, {})) }
                }
            }
        }
        settle(6); shot("00-welcome")
        onUi { c.go(Screen.SecurityCenter) }; settle(); shot("00b-security-center-first-run")
        onUi { c.startFlow(FlowMode.CREATE) }; settle(); shot("01-length")
        onUi { c.go(Screen.Warning) }; settle(); shot("02-warning"); scrolled("02b-warning-scrolled")
        onUi { c.generatePhrase() }; await(c); settle(); shot("03-phrase")
        rule.onNodeWithTag("reveal-words").performClick(); settle(4); shot("03b-phrase-revealed"); scrolled("03c-phrase-revealed-scrolled")
        onUi { c.beginQuiz() }; await(c); settle(); shot("04-quiz")
        onUi { c.startFlow(FlowMode.RESTORE) }; settle(); shot("05-restore-method")
        onUi { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }; settle(); shot("06-restore-input")
        onUi { c.go(Screen.RestoreInput(RestoreKind.LWRP)) }; settle(); shot("06b-restore-lwrp")
        onUi { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }; settle()
        onUi { c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()) }
        await(c); settle(); shot("07-name")
        onUi { c.submitName("Maximiliano Ribeiro"); c.go(Screen.PinCreate) }; settle(); shot("08-pin-create"); scrolled("08b-pin-create-scrolled")
        onUi { c.setNewPin(pin.toCharArray()) }; settle(); shot("09-bio"); scrolled("09b-bio-scrolled")
        onUi { c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC) }; await(c)
        onUi { c.home() }; settle(6)
        onUi { c.go(Screen.Receive) }; settle(); shot("30-receive"); scrolled("30b-receive-scrolled")
        onUi { c.go(Screen.SecurityCenter) }; settle(); shot("39-security-center"); scrolled("39b-security-center-scrolled")
        val found = problems.map { it.toString() }.distinct()
        assertTrue("Layout problems at $label:\n" + found.joinToString("\n"), found.isEmpty())
    }
}
