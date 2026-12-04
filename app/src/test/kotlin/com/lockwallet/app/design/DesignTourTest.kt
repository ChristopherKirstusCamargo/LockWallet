package com.lockwallet.app.design

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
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
import com.lockwallet.app.ui.C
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

/**
 * Design tour: drives the real app through every main screen and state at one window size / font scale and
 * balance magnitude, saves PNGs (LW_TOUR_SHOTS=dir; off by default) and fails if any number is cut, ellipsized or
 * pushed past the window edge. Subclasses pin the device matrix.
 */
abstract class DesignTourBase(private val label: String, private val huge: Boolean, private val compact: Boolean = true) {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = price() }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val shotsDir: File? = System.getenv("LW_TOUR_SHOTS")?.takeIf { it.isNotEmpty() }?.let { File(it, label) }
    private val rpc = AppFakeRpc()
    private val problems = mutableListOf<String>()

    private fun price() = PriceService(listOf(object : PriceSource {
        override val name = "Teste"
        override fun fetch() = if (huge) mapOf(Fiat.USD to BigDecimal("98765.43"), Fiat.BRL to BigDecimal("532198.77"))
            else mapOf(Fiat.USD to BigDecimal("73.965"), Fiat.BRL to BigDecimal("436.24"))
    }), { 0L }, change = CoinbaseChange { _, _ -> """{"open":"70","last":"73.5"}""".toByteArray() })

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    private fun settle(frames: Int = 10, stepMs: Long = 140) {
        repeat(frames) { rule.mainClock.advanceTimeBy(stepMs); rule.waitForIdle() }
    }

    private fun onUi(block: () -> Unit) = rule.runOnUiThread { block() }

    /** Numbers (amounts, balances, percentages) must never be ellipsized, clipped or leave the window. */
    private fun checkLayout(name: String) {
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val w = root.boundsInRoot.width
        fun walk(n: SemanticsNode) {
            val texts = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            if (texts != null && texts.any { it.isDigit() } && n.boundsInRoot.width > 0f) {
                val b = n.boundsInRoot
                if (b.left < -1f || b.right > w + 1f) problems += "$name: '$texts' outside window (${b.left.toInt()}..${b.right.toInt()} of ${w.toInt()})"
                val results = mutableListOf<TextLayoutResult>()
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                // Only trust a layout that matches the node's final size (a parent's intrinsic pass can leave a stale one).
                results.firstOrNull()?.takeIf { kotlin.math.abs(it.size.width - n.size.width) <= 1 && kotlin.math.abs(it.size.height - n.size.height) <= 1 }?.let { r ->
                    val numeric = Regex("[0-9][0-9.,]*").containsMatchIn(texts) && (texts.contains("R$") || texts.contains("SOL") || texts.contains("$") || texts.contains("%"))
                    val cut = (0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1f } || r.isLineEllipsized(r.lineCount - 1) ||
                        r.lineCount * 1.0f * r.getLineBottom(0) > r.size.height + 2f
                    if (numeric && cut) problems += "$name: number '$texts' cut/ellipsized"
                    // A word split across lines ("Disponív el") is a layout bug even when nothing is clipped.
                    val str = r.layoutInput.text.text
                    for (i in 0 until r.lineCount - 1) {
                        val e = r.getLineEnd(i)
                        if (e in 1 until str.length && !str[e - 1].isWhitespace() && !str[e].isWhitespace() && str[e - 1].isLetterOrDigit() && str[e].isLetterOrDigit())
                            problems += "$name: word split in '$texts'"
                    }
                }
            }
            n.children.forEach { walk(it) }
        }
        walk(root)
    }

    /** Scrolled to the end, the last line of the home list must rest above the floating dock, never under it. */
    private fun assertListClearsDock(name: String) {
        repeat(6) { rule.onRoot().performTouchInput { swipeUp() }; settle(3) }
        shot(name)
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val tabs = mutableListOf<androidx.compose.ui.geometry.Rect>()
        val texts = mutableListOf<androidx.compose.ui.geometry.Rect>()
        fun walk(n: SemanticsNode, inTab: Boolean) {
            val tag = n.config.getOrNull(SemanticsProperties.TestTag)
            val tab = inTab || (tag?.startsWith("tab-") == true)
            if (tag?.startsWith("tab-") == true) tabs += n.boundsInRoot
            if (!tab && n.config.getOrNull(SemanticsProperties.Text) != null && n.boundsInRoot.height > 0f) texts += n.boundsInRoot
            n.children.forEach { walk(it, tab) }
        }
        walk(root, false)
        if (tabs.isEmpty()) return
        val dockTop = tabs.minOf { it.top }
        val lowest = texts.filter { it.top < root.boundsInRoot.bottom }.maxOfOrNull { it.bottom } ?: return
        if (lowest > dockTop + 1f) problems += "$name: list ends under the dock (${lowest.toInt()} > ${dockTop.toInt()})"
    }

    private fun shot(name: String) {
        settle(2, 60)
        checkLayout(name)
        val dir = shotsDir ?: return
        lateinit var bmp: android.graphics.Bitmap
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
        }
        dir.mkdirs()
        java.io.FileOutputStream(File(dir, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun scrolled(name: String, swipes: Int = 2) {
        repeat(swipes) { rule.onRoot().performTouchInput { swipeUp() }; settle(4) }
        shot(name)
    }

    private fun newController(): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        if (huge) rpc.handlers["getBalance"] = { """{"context":{"slot":1},"value":4200000000123456789}""" }
        return AppController(
            p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL; it.hideBalance = false; it.compactAmounts = compact },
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
        val Pda = com.lockwallet.core.solana.Pda
        val stake = if (huge) 3_000_000_000_000_000_000L else 8_002_282_880L
        val vote = com.lockwallet.core.solana.SolanaPublicKey.fromBase58(Curated.LIST.first().vote).toByteArray()
        rpc.accounts[com.lockwallet.data.rpc.ChainReader.stakeAddress(me, 0).toBase58()] =
            Triple(P.STAKE.toBase58(), stake, stakeImage(me.toByteArray(), vote, stake - 2_282_880))
        rpc.handlers["getInflationReward"] = { _ -> """[{"epoch":19,"effectiveSlot":1,"amount":1234567,"postBalance":8002282880,"commission":0}]""" }
        val mint = com.lockwallet.core.solana.SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
        rpc.accounts[mint.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val ata = Pda.associatedTokenAddress(me, mint, P.SPL_TOKEN_LEGACY)
        rpc.accounts[ata.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280,
            TokenImages.account(mint.toByteArray(), me.toByteArray(), if (huge) 9_000_000_000_000_000_000uL.toLong() else 5_000_000))
        runBlocking { c.chain.refreshHome(); c.chain.refreshTokens() }
    }

    @Test fun tour() {
        settle(16)
        shot("00-welcome")
        val c = newController()
        onUi { rule.activity.setContent { App(c, Platform({}, {}, {})) } }
        onUi { c.startFlow(FlowMode.CREATE) }; settle(); shot("01-length")
        onUi { c.go(Screen.Warning) }; settle(); shot("02-warning")
        onUi { c.generatePhrase() }; await(c); settle(); shot("03-phrase")
        onUi { c.beginQuiz() }; await(c); settle(); shot("04-quiz")
        onUi { c.startFlow(FlowMode.RESTORE) }; settle(); shot("05-restore-method")
        onUi { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }; settle(); shot("06-restore-input")
        onUi { c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()) }
        await(c); settle(); shot("07-name")
        onUi { c.submitName("Christopher Kirstus"); c.go(Screen.PinCreate) }; settle(); shot("08-pin-create")
        onUi { c.setNewPin(pin.toCharArray()) }; settle(); shot("09-bio")
        onUi { c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC) }; await(c)
        onUi { c.home() }; settle(6)
        seedHoldings(c)
        settle(12)
        shot("10-home")
        scrolled("10b-home-scrolled")
        assertListClearsDock("10c-home-end")
        onUi { c.homeSegment = 1 }; settle(); shot("11-home-activity")
        onUi { c.homeSegment = 0; c.toggleBalanceUnit() }; settle(); shot("12-home-sol")
        onUi { c.toggleBalanceUnit(); c.setHideBalancePref(true) }; settle(); shot("13-home-hidden")
        onUi { c.setHideBalancePref(false) }; settle()
        onUi { C.dark = false }; settle(8); shot("14-home-light")
        onUi { C.dark = true }; settle(6)
        if (System.getenv("LW_TOUR_SKIP_DRAWER") == null) { rule.onAllNodesWithTag("account-selector")[0].performClick(); settle(8); shot("15-accounts") }
        onUi { c.home() }; settle(6)
        onUi { c.go(Screen.Detail(c.chain.wallet()!!.id)) }; settle(); shot("16-profile")
        scrolled("16b-profile-scrolled")
        onUi { c.home(); c.tab = Tab.STAKE }; settle(); shot("17-stake-tab")
        onUi { c.tab = Tab.PRIVACY }; settle(); shot("18-privacy-tab")
        onUi { c.tab = Tab.SETTINGS }; settle(); shot("19-settings")
        scrolled("19b-settings-scrolled")
        for ((i, s) in SettingsSection.entries.withIndex()) {
            if (s == SettingsSection.LIGHTNING) continue
            onUi { c.go(Screen.Settings(s)) }; settle(); shot("2${i}-settings-${s.name.lowercase()}")
        }
        onUi { c.tab = Tab.HOME; c.go(Screen.Receive) }; settle(); shot("30-receive")
        onUi { c.go(Screen.Send()) }; settle(); shot("31-send")
        onUi { c.chain.reviewSol(trusted1, "0.25", max = false) }; await(c); settle(); shot("32-review")
        scrolled("32b-review-scrolled")
        onUi { c.go(Screen.Authorize(AuthPurpose.Sign(c.chain.wallet()!!.id))) }; settle(); shot("33-authorize")
        onUi { c.chain.cancelReview() }; settle(4)
        c.chain.tokens.let { t -> (t as? com.lockwallet.app.Loadable.Ready)?.value?.firstOrNull()?.let { h ->
            onUi { c.go(Screen.Token(h.account.toBase58())) }; settle(); shot("34-token")
        } }
        onUi { c.go(Screen.LightningSend) }; settle(); shot("35-lightning")
        onUi { c.go(Screen.StakeNew) }; settle(); shot("36-stake-new")
        onUi { c.go(Screen.Network) }; settle(); shot("37-network")
        onUi { c.go(Screen.Contacts) }; settle(); shot("38-contacts")
        onUi { c.go(Screen.SecurityCenter) }; settle(); shot("39-security-center")
        onUi { c.lockNow() }; settle(8); shot("40-lock")
        assertTrue("Layout problems at $label:\n" + problems.distinct().joinToString("\n"), problems.isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp")
class DesignTour360Test : DesignTourBase("w360-f100", huge = false)

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class DesignTour411HugeTest : DesignTourBase("w411-f100-huge", huge = true)

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp", fontScale = 1.3f)
class DesignTour320LargeFontTest : DesignTourBase("w320-f130-huge", huge = true)

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp", fontScale = 2.0f)
class DesignTour360MaxFontFullDigitsTest : DesignTourBase("w360-f200-huge-full", huge = true, compact = false)

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp")
class DesignTour360HugeTest : DesignTourBase("w360-f100-huge", huge = true)
