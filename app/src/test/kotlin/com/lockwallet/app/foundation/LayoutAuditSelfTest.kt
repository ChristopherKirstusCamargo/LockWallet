package com.lockwallet.app.foundation

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The audit must actually catch the bugs it claims to (otherwise a green harness means nothing). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutAuditSelfTest {
    @get:Rule(order = 0) val env = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null }; MainActivity.priceOverride = com.lockwallet.data.price.PriceService(emptyList(), { 0L }) }
        override fun after() { MainActivity.priceOverride = null; MainActivity.rpcOverride = null }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    private fun problems(content: @androidx.compose.runtime.Composable () -> Unit): List<LayoutAudit.Problem> {
        rule.runOnUiThread { rule.activity.setContent { content() } }
        rule.waitForIdle()
        return LayoutAudit.audit(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), "self")
    }

    @Test fun catchesEllipsizedNumber() {
        val p = problems { Text("R$ 1.234.567,89", Modifier.width(60.dp), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        assertTrue(p.toString(), p.any { it.what.contains("cut or ellipsized") })
    }

    @Test fun catchesWrappedNumber() {
        val p = problems { Text("1.234.567,89%", Modifier.width(40.dp), fontSize = 20.sp) }
        assertTrue(p.toString(), p.isNotEmpty())
    }

    @Test fun catchesOverlap() {
        val p = problems { Box { Text("Saldo total"); Text("Ocultar", Modifier.offset(x = 10.dp)) } }
        assertTrue(p.toString(), p.any { it.what.contains("overlaps") })
    }

    @Test fun cleanLayoutPasses() {
        val p = problems { Column { Text("Saldo total"); Text("R$ 1.234,56", fontSize = 30.sp, maxLines = 1) } }
        assertTrue(p.toString(), p.isEmpty())
    }
}
