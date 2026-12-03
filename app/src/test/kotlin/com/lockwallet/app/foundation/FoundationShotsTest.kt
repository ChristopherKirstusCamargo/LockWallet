package com.lockwallet.app.foundation

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.MainActivity
import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.Ic
import com.lockwallet.app.ui.Icon
import com.lockwallet.app.ui.Motion
import com.lockwallet.app.ui.SolLogo
import com.lockwallet.app.ui.foundation.BalanceHero
import com.lockwallet.app.ui.foundation.BalanceHeroState
import com.lockwallet.app.ui.foundation.BarIconButton
import com.lockwallet.app.ui.foundation.CollapsingBar
import com.lockwallet.app.ui.foundation.CollapsingHeaderScaffold
import com.lockwallet.app.ui.foundation.CollapsingHeaderState
import com.lockwallet.app.ui.foundation.HeroChange
import com.lockwallet.app.ui.foundation.HeroFormat
import com.lockwallet.app.ui.foundation.HeroMetrics
import com.lockwallet.app.ui.foundation.HeroUnit
import com.lockwallet.app.ui.foundation.HeroValue
import com.lockwallet.app.ui.foundation.ProfileHeader
import com.lockwallet.app.ui.foundation.heroPercent
import com.lockwallet.app.ui.foundation.heroTextStyle
import com.lockwallet.data.price.Fiat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

/**
 * Renders the foundations as a home/profile composition (collapsing X-style header, anchored balance hero, action
 * row, flat asset rows) at several devices and states. Always audited; PNGs only with LW_FOUNDATION_SHOTS=/dir.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h1000dp")
class FoundationShotsTest(private val label: String, private val w: Int, private val h: Int, private val font: Float, private val dark: Boolean, private val lang: AppLanguage) {
    companion object {
        @JvmStatic @Parameters(name = "{0}")
        fun data(): List<Array<Any>> = listOf(
            arrayOf("w360-f100-dark-pt", 360, 780, 1f, true, AppLanguage.PT_BR),
            arrayOf("w320-f130-dark-pt", 320, 640, 1.3f, true, AppLanguage.PT_BR),
            arrayOf("w411-f200-dark-pt", 411, 891, 2f, true, AppLanguage.PT_BR),
            arrayOf("w480-f085-dark-en", 480, 960, 0.85f, true, AppLanguage.EN),
            arrayOf("w360-f130-dark-ar", 360, 780, 1.3f, true, AppLanguage.AR),
        )
    }

    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = com.lockwallet.data.price.PriceService(emptyList(), { 0L }); Motion.enabled = false }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; C.dark = true; Motion.enabled = true; I18n.resetForTests(manual = "pt-BR") }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val dir: File? = LayoutAudit.shotsDir?.let { File(it, label) }
    private val problems = mutableListOf<LayoutAudit.Problem>()

    private fun shot(name: String) {
        rule.waitForIdle()
        val bar = runCatching { rule.onNodeWithTag("collapsing-bar").fetchSemanticsNode().boundsInRoot.bottom }.getOrNull()
        problems += LayoutAudit.audit(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), "$label $name",
            covered = bar?.let { LayoutAudit.Covered("collapsing-header", it) })
        val d = dir ?: return
        lateinit var bmp: android.graphics.Bitmap
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            val px = with(rule.density) { w.dp.roundToPx() to h.dp.roundToPx() }
            val full = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(full))
            bmp = android.graphics.Bitmap.createBitmap(full, 0, 0, px.first.coerceAtMost(v.width), px.second.coerceAtMost(v.height))
        }
        d.mkdirs()
        java.io.FileOutputStream(File(d, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun frame(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.runOnUiThread {
            C.dark = dark
            I18n.resetForTests(manual = lang.tag)
            rule.activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font), LocalLayoutDirection provides lang.layoutDirection) {
                    Box(Modifier.size(w.dp, h.dp).background(C.bg).testTag("shot-frame")) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun Action(icon: Ic, label: String, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(C.glass).border(1.dp, C.glassBorder, CircleShape), contentAlignment = Alignment.Center) { Icon(icon, C.text, 22.dp) }
        Spacer(Modifier.height(6.dp))
        // One line that steps down before it would split a word ("Relâmpago" on a 320 dp phone at 130 %).
        androidx.compose.foundation.text.BasicText(label, style = androidx.compose.ui.text.TextStyle(color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
            maxLines = 1, softWrap = false, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp))
    }

    @androidx.compose.runtime.Composable
    private fun AssetLine(name: String, sub: String, value: String, change: BigDecimal) = Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = HeroMetrics.Gutter, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SolLogo(40.dp); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(sub, color = C.dim, style = heroTextStyle(13.sp, FontWeight.Medium), maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(value, color = C.text, style = heroTextStyle(15.sp, FontWeight.SemiBold), maxLines = 1)
            Text(heroPercent(change), color = if (change.signum() >= 0) C.up else C.down, style = heroTextStyle(13.sp, FontWeight.Medium), maxLines = 1)
        }
    }

    private fun profileScreen(state: CollapsingHeaderState, hero: BalanceHeroState) = frame {
        CollapsingHeaderScaffold(
            state = state,
            header = { p ->
                ProfileHeader(p, name = "Christopher Kirstus", handle = "7xKX…gAsU · Principal",
                    banner = { Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF3A3A3F), Color(0xFF0B0B0C))))) },
                    avatar = { Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFFEDEDED), Color(0xFF8A8A8A))))) },
                    actions = {
                        Text("Editar", color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            modifier = Modifier.clip(CircleShape).border(1.dp, C.glassBorder, CircleShape).padding(horizontal = 16.dp, vertical = 7.dp))
                    })
            },
            bar = { p -> CollapsingBar(p, title = "Christopher Kirstus", subtitle = (hero.value as? HeroValue.Shown)?.text,
                navigation = { BarIconButton({}, "Voltar") { Icon(Ic.BACK, Color.White, 18.dp) } },
                actions = { BarIconButton({}, "Mais") { Icon(Ic.SETTINGS, Color.White, 18.dp) } }) },
        ) {
            LazyColumn(Modifier.fillMaxSize().testTag("shot-list")) {
                item {
                    Column(Modifier.padding(horizontal = HeroMetrics.Gutter).padding(top = 4.dp)) {
                        BalanceHero(hero, onToggleUnit = {}, onToggleHidden = {})
                        Spacer(Modifier.height(18.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action(Ic.SEND, "Enviar", Modifier.weight(1f)); Action(Ic.RECEIVE, "Receber", Modifier.weight(1f))
                            Action(Ic.STAKE, "Stake", Modifier.weight(1f)); Action(Ic.BOLT, "Relâmpago", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
                item { AssetLine("Solana", "2,83 SOL", HeroFormat.fiat(BigDecimal("1234.5"), Fiat.BRL), BigDecimal("0.0231")) }
                item { AssetLine("Em stake", "8,00 SOL", HeroFormat.fiat(BigDecimal("3490.71"), Fiat.BRL), BigDecimal("0.0012")) }
                item { AssetLine("USDC", "120,00 USDC", HeroFormat.fiat(BigDecimal("652.80"), Fiat.BRL), BigDecimal("-0.0004")) }
                items(12) { i -> AssetLine("Token $i", "${i + 1},00", HeroFormat.fiat(BigDecimal(i * 13 + 1), Fiat.BRL), BigDecimal("-0.01")) }
            }
        }
    }

    @Test fun render() {
        val chg = HeroChange(BigDecimal("0.0231"), "+" + HeroFormat.fiat(BigDecimal("278.10"), Fiat.BRL))
        I18n.resetForTests(manual = lang.tag)
        val regular = BalanceHeroState(HeroValue.Shown(HeroFormat.fiat(BigDecimal("12345.67"), Fiat.BRL)), HeroUnit.FIAT, "BRL", "≈ 28,30 SOL", chg)
        // Home/profile composition, expanded → mid → collapsed.
        val s1 = CollapsingHeaderState()
        profileScreen(s1, regular); shot("01-profile-expanded")
        rule.onNodeWithTag("shot-list").performTouchInput { swipeUp(startY = centerY, endY = centerY - 90f, durationMillis = 400) }
        shot("02-profile-mid")
        repeat(3) { rule.onNodeWithTag("shot-list").performTouchInput { swipeUp() } }
        shot("03-profile-collapsed")
        // Hero states.
        for ((name, s) in heroStates()) {
            frame { Column(Modifier.padding(horizontal = HeroMetrics.Gutter, vertical = 24.dp)) { BalanceHero(s, onToggleUnit = {}, onToggleHidden = {}) } }
            shot("hero-$name")
        }
        frame { Column(Modifier.padding(horizontal = HeroMetrics.Gutter, vertical = 24.dp)) {
            BalanceHero(regular, onToggleUnit = {}, onToggleHidden = {}, container = com.lockwallet.app.ui.foundation.HeroContainer.Card)
        } }
        shot("hero-card")
        assertTrue(problems.distinct().joinToString("\n"), problems.isEmpty())
    }
}
