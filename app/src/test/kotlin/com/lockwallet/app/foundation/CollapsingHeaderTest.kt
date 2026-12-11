package com.lockwallet.app.foundation

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lockwallet.app.MainActivity
import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.Motion
import com.lockwallet.app.ui.foundation.CollapsingBar
import com.lockwallet.app.ui.foundation.CollapsingHeaderScaffold
import com.lockwallet.app.ui.foundation.CollapsingHeaderState
import com.lockwallet.app.ui.foundation.ProfileHeader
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

/**
 * Collapsing profile header: compact when expanded (≤ 40 % of a 640 dp screen even at 200 % font), the list always
 * starts at the header's bottom edge (never covered), the bar never sits over the list, and the header collapses to
 * exactly the bar and comes back.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h640dp")
class CollapsingHeaderTest(private val widthDp: Int, private val fontScale: Float, private val lang: AppLanguage) {
    companion object {
        @JvmStatic @Parameters(name = "w={0} font={1} {2}")
        fun data(): List<Array<Any>> = F_WIDTHS.flatMap { w -> F_FONTS.flatMap { f -> listOf(AppLanguage.PT_BR, AppLanguage.EN, AppLanguage.AR).map { arrayOf<Any>(w, f, it) } } }
    }

    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = com.lockwallet.data.price.PriceService(emptyList(), { 0L }) }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null; Motion.enabled = true; I18n.resetForTests(manual = "pt-BR") }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @Test fun neverCoversContentAndStaysCompact() {
        val state = CollapsingHeaderState()
        rule.runOnUiThread {
            I18n.resetForTests(manual = lang.tag)
            rule.activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale), LocalLayoutDirection provides lang.layoutDirection) {
                    Box(Modifier.testTag("frame").size(widthDp.dp, 640.dp).background(C.bg)) {
                        CollapsingHeaderScaffold(
                            state = state,
                            header = { p ->
                                ProfileHeader(p, name = "Maximiliano Ribeiro Carvalho", handle = "7xKX…gAsU",
                                    avatar = { Box(Modifier.size(72.dp).clip(CircleShape).background(C.dim)) })
                            },
                            bar = { p -> CollapsingBar(p, title = "Maximiliano Ribeiro Carvalho", subtitle = "R$ 1.234,56") },
                        ) {
                            LazyColumn(Modifier.fillMaxWidth().testTag("list")) {
                                items(40) { i -> Text("Linha $i", Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 20.dp), color = C.text) }
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val frame = rule.onNodeWithTag("frame").getBoundsInRoot()
        val screenH = (frame.bottom - frame.top).value
        fun check(step: String) {
            val header = rule.onNodeWithTag("collapsing-header").getBoundsInRoot()
            val bar = rule.onNodeWithTag("collapsing-bar").getBoundsInRoot()
            val content = rule.onNodeWithTag("collapsing-content").getBoundsInRoot()
            assertEquals("$step: list must start at the header bottom", header.bottom.value, content.top.value, 1f)
            assertTrue("$step: bar over the list ($bar vs $content)", bar.bottom.value <= content.top.value + 1f)
        }
        val expanded = rule.onNodeWithTag("collapsing-header").getBoundsInRoot()
        val expandedH = (expanded.bottom - expanded.top).value
        assertTrue("expanded header ${expandedH}dp is more than 40% of ${screenH}dp", expandedH <= screenH * 0.40f)
        check("expanded")
        val problems = LayoutAudit.audit(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), "w=$widthDp f=$fontScale ${lang.tag}")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())

        repeat(4) { i ->
            rule.onNodeWithTag("list").performTouchInput { swipeUp(startY = centerY, endY = centerY - 60f, durationMillis = 300) }
            rule.waitForIdle(); check("step up $i")
        }
        repeat(3) { rule.onNodeWithTag("list").performTouchInput { swipeUp() }; rule.waitForIdle() }
        check("collapsed")
        val header = rule.onNodeWithTag("collapsing-header").getBoundsInRoot()
        val bar = rule.onNodeWithTag("collapsing-bar").getBoundsInRoot()
        assertEquals("collapsed header must equal the bar", (bar.bottom - bar.top).value, header.bottom.value - frame.top.value, 1.5f)
        assertEquals(1f, state.progress, 0.001f)
        repeat(12) { rule.onNodeWithTag("list").performTouchInput { swipeDown() }; rule.waitForIdle() }
        check("re-expanded")
        assertEquals(0f, state.progress, 0.001f)
    }
}
