package com.lockwallet.app.design

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.WordSafeText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** WordSafeText never breaks inside a word: a word wider than the space shrinks the text instead. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp")
class WordSafeTextTest : com.lockwallet.app.foundation.FoundationLayoutBase() {
    private fun lines(text: String, widthDp: Int): Int {
        show(360, 2f, com.lockwallet.app.ui.AppLanguage.PT_BR) { WordSafeText(text, TextStyle(fontSize = 16.sp), Modifier.width(widthDp.dp).testTag("t")) }
        val res = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(res)
        val r = res.first()
        for (i in 0 until r.lineCount - 1) {
            val e = r.getLineEnd(i)
            check(!(text[e - 1].isLetterOrDigit() && text[e].isLetterOrDigit())) { "word split at $e in '$text' (width ${r.size.width}, lines ${r.lineCount})" }
        }
        return r.lineCount
    }

    @Test fun longWordShrinksInsteadOfSplitting() { assertEquals(1, lines("Renombrar", 70)) }
    @Test fun numberStaysWithItsWord() { lines("8\u00A0dígitos", 70) }
    @Test fun wrapsBetweenWords() { lines("Desbloquear com digital", 120) }
}
