package com.lockwallet.app.foundation

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lockwallet.app.MainActivity
import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.Compact
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.Motion
import com.lockwallet.app.ui.foundation.BalanceHero
import com.lockwallet.app.ui.foundation.BalanceHeroState
import com.lockwallet.app.ui.foundation.HeroChange
import com.lockwallet.app.ui.foundation.HeroFormat
import com.lockwallet.app.ui.foundation.HeroUnit
import com.lockwallet.app.ui.foundation.HeroValue
import com.lockwallet.data.price.Fiat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.math.BigDecimal

internal val F_WIDTHS = listOf(320, 360, 411, 480)
internal val F_FONTS = listOf(0.85f, 1f, 1.3f, 2f)

/** Base for foundation layout tests: offline app, animations off, theme/language restored. */
abstract class FoundationLayoutBase {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = com.lockwallet.data.price.PriceService(emptyList(), { 0L }); Motion.enabled = false }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true; Motion.enabled = true; Compact.enabled = true; I18n.resetForTests(manual = "pt-BR") }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    protected fun show(widthDp: Int, fontScale: Float, lang: AppLanguage, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.runOnUiThread {
            I18n.resetForTests(manual = lang.tag)
            rule.activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale), LocalLayoutDirection provides lang.layoutDirection) {
                    Box(Modifier.testTag("frame").width(widthDp.dp).background(C.bg).padding(horizontal = 20.dp)) { content() }
                }
            }
        }
        rule.waitForIdle()
    }
}

internal fun heroStates(): List<Pair<String, BalanceHeroState>> {
    val chg = HeroChange(BigDecimal("0.0231"), "+" + HeroFormat.fiat(BigDecimal("278.10"), Fiat.BRL))
    return listOf(
        "regular" to BalanceHeroState(HeroValue.Shown(HeroFormat.fiat(BigDecimal("1234.5"), Fiat.BRL), "R$ 1.234,50"), HeroUnit.FIAT, "BRL", "≈ 2,83 SOL", chg),
        "billions" to BalanceHeroState(HeroValue.Shown(HeroFormat.fiat(BigDecimal("987654321098.76"), Fiat.BRL)), HeroUnit.FIAT, "BRL", HeroFormat.sol(4_200_000_000_123_456_789L), HeroChange(BigDecimal("-0.1234"))),
        "full-digits" to BalanceHeroState(HeroValue.Shown(HeroFormat.fiat(BigDecimal("4200000000123.45"), Fiat.BRL, compact = false)), HeroUnit.FIAT, "BRL", HeroFormat.sol(4_200_000_000_123_456_789L, compact = false), chg, stale = true),
        "sol" to BalanceHeroState(HeroValue.Shown(HeroFormat.sol(Long.MAX_VALUE)), HeroUnit.SOL, "USD", HeroFormat.fiat(BigDecimal("98765432109876"), Fiat.USD), chg),
        "dust" to BalanceHeroState(HeroValue.Shown(HeroFormat.fiat(BigDecimal("0.004"), Fiat.EUR)), HeroUnit.FIAT, "EUR", HeroFormat.sol(1L), HeroChange(BigDecimal.ZERO)),
        "hidden" to BalanceHeroState(HeroValue.Hidden, HeroUnit.FIAT, "BRL", null, chg),
        "loading" to BalanceHeroState(HeroValue.Loading, HeroUnit.FIAT, null, null, null),
        "unavailable" to BalanceHeroState(HeroValue.Unavailable, HeroUnit.FIAT, null, "Cotação indisponível", null),
    )
}

/** The anchored balance hero at every width × font scale × language: no clipping, no overlap, stable line height. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h900dp")
class BalanceHeroLayoutTest(private val widthDp: Int, private val fontScale: Float, private val lang: AppLanguage) : FoundationLayoutBase() {
    companion object {
        @JvmStatic @Parameters(name = "w={0} font={1} {2}")
        fun data(): List<Array<Any>> = F_WIDTHS.flatMap { w -> F_FONTS.flatMap { f -> AppLanguage.entries.map { arrayOf<Any>(w, f, it) } } }
    }

    @Test fun anchoredAndNeverBroken() {
        val problems = mutableListOf<LayoutAudit.Problem>()
        var lineH: Float? = null
        I18n.resetForTests(manual = lang.tag)
        for ((name, s) in heroStates()) {
            show(widthDp, fontScale, lang) { BalanceHero(s, onToggleUnit = {}, onToggleHidden = {}) }
            val where = "w=$widthDp f=$fontScale ${lang.tag} $name"
            problems += LayoutAudit.audit(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), where)
            val frame = rule.onNodeWithTag("frame").getBoundsInRoot()
            val price = rule.onNodeWithTag("price").getBoundsInRoot()
            assertTrue("$where: number line outside frame", price.left >= frame.left && price.right <= frame.right + 0.5.dp)
            val h = (price.bottom - price.top).value
            if (lineH == null) lineH = h else assertEquals("$where: number line height changed (anchoring)", lineH!!, h, 0.6f)
            if (s.value is HeroValue.Shown) {
                val n = rule.onNodeWithTag("hero-number", useUnmergedTree = true).getBoundsInRoot()
                assertTrue("$where: number taller than its line $n vs $price", (n.bottom - n.top).value <= h + 0.6f)
                assertTrue("$where: number outside frame $n", n.left >= frame.left - 0.5.dp && n.right <= frame.right + 0.5.dp)
            }
        }
        assertTrue(problems.distinct().joinToString("\n"), problems.isEmpty())
    }

    /** T7 / M-44: the accessible description must never reveal more than the visible display —
     *  the exact balance is only shown on long-press, never in semantics (API < 34 has no
     *  setAccessibilityDataSensitive). The "regular" state displays a compact value while its
     *  exact value ("R$ 1.234,50") exists only in [HeroValue.Shown.exact]. */
    @Test fun exactBalanceNeverReachesAccessibility() {
        val state = heroStates().first { it.first == "regular" }.second
        show(widthDp, fontScale, lang) { BalanceHero(state, onToggleUnit = {}, onToggleHidden = {}) }
        val desc = rule.onNodeWithTag("price").fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)
        org.junit.Assert.assertNotNull("price node must expose a content description", desc)
        val text = desc!!.joinToString(" ")
        org.junit.Assert.assertFalse("semantics must not expose the exact balance ($text)", text.contains("1.234,50"))
    }
}
