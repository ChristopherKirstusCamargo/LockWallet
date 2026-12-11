package com.lockwallet.app.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.lockwallet.custody.local.material.MnemonicPhraseInput

/**
 * Cursor-aware glue between the recovery phrase field and [MnemonicPhraseInput]. The text is always normalised
 * (lowercase, single spaces); the selection is mapped through that normalisation, and a tapped suggestion puts
 * the cursor right after the inserted word and its separator instead of leaving it where the prefix ended.
 */
internal object PhraseEditor {
    const val MAX_CHARS = 400

    /** Applies a keystroke / IME edit. Untouched values pass through as-is so the IME composition is preserved. */
    fun onEdit(v: TextFieldValue): TextFieldValue {
        val start = MnemonicPhraseInput.normalizeEdit(v.text, v.selection.start, MAX_CHARS)
        if (start.text == v.text) return v
        val end = MnemonicPhraseInput.normalizeEdit(v.text, v.selection.end, MAX_CHARS)
        return TextFieldValue(start.text, TextRange(start.cursor, end.cursor))
    }

    /** A pasted phrase replaces the field; the cursor goes to the end. */
    fun pasted(text: String): TextFieldValue {
        val t = MnemonicPhraseInput.normalize(text).take(MAX_CHARS)
        return TextFieldValue(t, TextRange(t.length))
    }

    /** Suggestions for the word at the cursor; none while a range is selected. */
    fun suggestions(v: TextFieldValue): List<String> =
        if (!v.selection.collapsed) emptyList() else MnemonicPhraseInput.suggestionsAt(v.text, v.selection.end)

    /** Letters already typed for the word at the cursor (drawn dimmer inside each suggestion). */
    fun typedPrefix(v: TextFieldValue): String {
        val at = v.selection.end.coerceIn(0, v.text.length)
        val start = if (at == 0) 0 else v.text.lastIndexOf(' ', at - 1) + 1
        return v.text.substring(start, at)
    }

    /** Replaces only the active word with [word] and parks the cursor at the end of the inserted word + space. */
    fun select(v: TextFieldValue, word: String): TextFieldValue {
        val e = MnemonicPhraseInput.completeAt(v.text, v.selection.end, word)
        return TextFieldValue(e.text, TextRange(e.cursor))
    }

    fun wordCount(text: String): Int = text.split(' ').count { it.isNotEmpty() }

    /** Next accepted BIP-39 length at or above [n] (12 · 15 · 18 · 21 · 24), capped at 24. */
    fun targetLength(n: Int): Int = VALID_LENGTHS.firstOrNull { it >= n } ?: VALID_LENGTHS.last()

    val VALID_LENGTHS = listOf(12, 15, 18, 21, 24)
}
