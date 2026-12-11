package com.lockwallet.app.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseEditorTest {
    @Test fun typingFasThenTappingTheSuggestionPutsTheCursorAtTheEnd() {
        val typed = PhraseEditor.onEdit(TextFieldValue("fas", TextRange(3)))
        assertEquals(listOf("fashion"), PhraseEditor.suggestions(typed))
        val out = PhraseEditor.select(typed, "fashion")
        assertEquals("fashion ", out.text)
        assertEquals(TextRange(8), out.selection) // after the word and its space, never inside it at index 3
        val flash = PhraseEditor.select(TextFieldValue("abandon fla", TextRange(11)), "flash")
        assertEquals("abandon flash ", flash.text)
        assertEquals(TextRange(14), flash.selection)
    }

    @Test fun midTextSelectionReplacesOnlyThatWord() {
        val v = TextFieldValue("abandon fla zoo", TextRange(11))
        assertEquals("fla", PhraseEditor.typedPrefix(v))
        val out = PhraseEditor.select(v, "flavor")
        assertEquals("abandon flavor zoo", out.text)
        assertEquals(TextRange("abandon flavor ".length), out.selection)
    }

    @Test fun normalisingAnEditKeepsTheCursorInPlace() {
        val out = PhraseEditor.onEdit(TextFieldValue("Abandon  ABILITY", TextRange(9)))
        assertEquals("abandon ability", out.text)
        assertEquals(TextRange(8), out.selection)
        val clean = TextFieldValue("abandon abi", TextRange(11), composition = TextRange(8, 11))
        assertSame("clean input keeps the IME composition", clean, PhraseEditor.onEdit(clean))
    }

    @Test fun noSuggestionsWhileARangeIsSelectedAndTargetsFollowValidLengths() {
        assertTrue(PhraseEditor.suggestions(TextFieldValue("abandon fla", TextRange(8, 11))).isEmpty())
        assertEquals(12, PhraseEditor.targetLength(0))
        assertEquals(12, PhraseEditor.targetLength(12))
        assertEquals(15, PhraseEditor.targetLength(13))
        assertEquals(24, PhraseEditor.targetLength(30))
        assertEquals(3, PhraseEditor.wordCount("a b c "))
    }

    @Test fun pasteNormalisesAndMovesTheCursorToTheEnd() {
        val v = PhraseEditor.pasted("  ABANDON\tability ")
        assertEquals("abandon ability ", v.text)
        assertEquals(TextRange(v.text.length), v.selection)
    }
}
