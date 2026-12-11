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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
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
 * Layout harness over the real app: drives every main screen (home in all its states, profile, tabs, settings
 * sections, receive, send, review, authorize, Relâmpago, stake, contacts, security center, lock) inside a frame of
 * [widthDp] × [heightDp] at [fontScale] in [lang], with huge balances, and fails on any clipped / ellipsized / wrapped
 * number, glyphs cut without an ellipsis, a word split across lines, text leaving the window, or two texts colliding
 * in the same local layout ([LayoutAudit]). LW_FOUNDATION_SHOTS=/dir also saves a PNG per screen.
 *
 * Matrix: pt-BR at every width (320/360/411/480 dp) × font scale (0.85/1/1.3/2); English at the two extremes; every
 * other language at the 360 dp / 130 % stress point.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h1000dp")
class MainScreensLayoutHarnessTest(private val widthDp: Int, private val heightDp: Int, private val fontScale: Float, private val lang: AppLanguage) {
    companion object {
        @JvmStatic @Parameters(name = "w={0} h={1} font={2} {3}")
        fun data(): List<Array<Any>> {
            val h = mapOf(320 to 640, 360 to 760, 411 to 891, 480 to 960)
            val out = mutableListOf<Array<Any>>()
            for (w in F_WIDTHS) for (f in F_FONTS) out += arrayOf<Any>(w, h.getValue(w), f, AppLanguage.PT_BR)
            out += arrayOf<Any>(320, 640, 2f, AppLanguage.EN)
            out += arrayOf<Any>(411, 891, 1f, AppLanguage.EN)
            for (l in AppLanguage.entries) if (l != AppLanguage.PT_BR && l != AppLanguage.EN) out += arrayOf<Any>(360, 760, 1.3f, l)
            return out
        }
    }

    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = price() }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true; I18n.resetForTests(manual = "pt-BR") }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val label = "w$widthDp-f${(fontScale * 100).toInt()}-${lang.tag}"
    private val shots: File? = LayoutAudit.shotsDir?.let { File(it, "app/$label") }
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
        // Header content that has collapsed under the opaque profile bar is not visible (same rule as FoundationShotsTest).
        val bar = runCatching { rule.onNodeWithTag("collapsing-bar").fetchSemanticsNode().boundsInRoot.bottom }.getOrNull()
        problems += LayoutAudit.audit(root, "$label $name", windowHeightPx = with(rule.density) { frame.bottom.toPx() },
            covered = bar?.let { LayoutAudit.Covered("collapsing-header", it) })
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

    private fun stakeImage(me: ByteArray, voter: ByteArray, stake: Long): ByteArray {
        fun le(v: Long, n: Int) = ByteArray(n) { ((v ushr (8 * it)) and 0xff).toByte() }
        val b = le(2, 4) + le(2_282_880, 8) + me + me + le(0, 8) + le(0, 8) + ByteArray(32) + voter + le(stake, 8) + le(0, 8) + le(-1, 8) + ByteArray(8) + le(0, 8) + ByteArray(1)
        return b + ByteArray(200 - b.size)
    }

    private fun seedHoldings(c: AppController) {
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val stake = 3_000_000_000_000_000_000L
        val vote = com.lockwallet.core.solana.SolanaPublicKey.fromBase58(Curated.LIST.first().vote).toByteArray()
        rpc.accounts[com.lockwallet.data.rpc.ChainReader.stakeAddress(me, 0).toBase58()] =
            Triple(P.STAKE.toBase58(), stake, stakeImage(me.toByteArray(), vote, stake - 2_282_880))
        rpc.handlers["getInflationReward"] = { _ -> """[{"epoch":19,"effectiveSlot":1,"amount":1234567,"postBalance":8002282880,"commission":0}]""" }
        val mint = com.lockwallet.core.solana.SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
        rpc.accounts[mint.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val ata = com.lockwallet.core.solana.Pda.associatedTokenAddress(me, mint, P.SPL_TOKEN_LEGACY)
        rpc.accounts[ata.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280,
            TokenImages.account(mint.toByteArray(), me.toByteArray(), 9_000_000_000_000_000_000uL.toLong()))
        runBlocking { c.chain.refreshHome(); c.chain.refreshTokens() }
    }

    @Test fun mainScreensNeverClipOrOverlap() {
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
        onUi { c.startFlow(FlowMode.RESTORE) }; settle(4)
        onUi { c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()) }
        await(c); settle(4)
        onUi { c.submitName("Maximiliano Ribeiro"); c.go(Screen.PinCreate) }; settle(4); shot("01-pin-create")
        onUi { c.setNewPin(pin.toCharArray()) }; settle(4)
        onUi { c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC) }; await(c)
        onUi { c.home() }; settle(6)
        seedHoldings(c); settle(12)
        shot("10-home"); scrolled("10b-home-scrolled")
        onUi { c.homeSegment = 1 }; settle(); shot("11-home-activity")
        onUi { c.homeSegment = 0; c.toggleBalanceUnit() }; settle(); shot("12-home-sol")
        onUi { c.toggleBalanceUnit(); c.setHideBalancePref(true) }; settle(); shot("13-home-hidden")
        onUi { c.setHideBalancePref(false) }; settle()
        onUi { c.go(Screen.Detail(c.chain.wallet()!!.id)) }; settle(); shot("16-profile"); scrolled("16b-profile-scrolled")
        onUi { c.home(); c.tab = Tab.STAKE }; settle(); shot("17-stake-tab")
        onUi { c.tab = Tab.PRIVACY }; settle(); shot("18-privacy-tab")
        onUi { c.tab = Tab.SETTINGS }; settle(); shot("19-settings")
        for (s in SettingsSection.entries) {
            if (s == SettingsSection.LIGHTNING) continue
            onUi { c.go(Screen.Settings(s)) }; settle(); shot("2x-settings-${s.name.lowercase()}")
        }
        onUi { c.tab = Tab.HOME; c.go(Screen.Receive) }; settle(); shot("30-receive")
        onUi { c.go(Screen.Send()) }; settle(); shot("31-send")
        runCatching { rule.onNodeWithTag("fee-cap").performScrollTo() }; settle(4); shot("31b-send-fee")
        onUi { c.chain.reviewSol(trusted1, if (lang.usesCommaDecimal) "0,25" else "0.25", max = false) }; await(c); settle(); shot("32-review")
        onUi { c.go(Screen.Authorize(AuthPurpose.Sign(c.chain.wallet()!!.id))) }; settle(); shot("33-authorize")
        onUi { c.chain.cancelReview() }; settle(4)
        onUi { c.go(Screen.LightningSend) }; settle(); shot("35-lightning")
        runCatching { rule.onNodeWithTag("lightning-fee-breakdown", useUnmergedTree = true).performScrollTo() }; settle(4); shot("35b-lightning-bottom")
        onUi { c.go(Screen.StakeNew) }; settle(); shot("36-stake-new")
        onUi { c.go(Screen.Contacts) }; settle(); shot("38-contacts")
        onUi { c.go(Screen.SecurityCenter) }; settle(); shot("39-security-center")
        onUi { c.lockNow() }; settle(8); shot("40-lock")
        val found = problems.map { it.toString() }.distinct()
        System.getenv("LW_LAYOUT_BASELINE_WRITE")?.takeIf { it.isNotBlank() }?.let { dir ->
            File(dir).mkdirs(); File(dir, "$label.txt").writeText(found.joinToString("\n", postfix = if (found.isEmpty()) "" else "\n"))
        }
        // Ratchet: layout-baseline.txt listed ~200 problems of the pre-redesign screens; after the R4 redesign it is EMPTY,
        // so any clipping, overlap, cut number or mid-word split on these 26 configurations now fails the build.
        val baseline = javaClass.getResourceAsStream("/foundation/layout-baseline.txt")?.bufferedReader()?.readLines()?.toSet() ?: emptySet()
        val fresh = found.filter { it !in baseline }
        assertTrue("New layout problems at $label (not in the baseline):\n" + fresh.joinToString("\n"), fresh.isEmpty())
    }
}
