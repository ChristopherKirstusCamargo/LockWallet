package com.lockwallet.custody.local.material

import com.lockwallet.core.crypto.Bip39Wordlist

/**
 * UI-safe helpers for the English BIP-39 recovery field.
 *
 * Suggestions come only from the pinned 2,048-word list. They are rendered by
 * Lock Wallet; the secret-entry keyboard remains in password mode and receives
 * no external autocomplete data.
 */
object MnemonicPhraseInput {
    const val MIN_PREFIX_LENGTH = 3
    const val MAX_SUGGESTIONS = 16
    /** Longest BIP-39 phrase accepted by the restore flow; no separator is appended after its last word. */
    const val MAX_WORDS = 24

    /**
     * Phrase text plus a collapsed cursor offset. Not a data class on purpose: [toString] never prints the phrase,
     * so the value cannot leak into a log or crash report by accident.
     */
    class Edit(val text: String, val cursor: Int) {
        override fun toString(): String = "Edit(length=${text.length}, cursor=$cursor)"
    }

    /**
     * [normalize] plus cursor mapping: the returned offset points at the same logical place the user was typing,
     * so normalising (lowercase, collapsed spaces) never makes the cursor jump.
     */
    fun normalizeEdit(input: String, cursor: Int, maxLength: Int = Int.MAX_VALUE): Edit {
        val at = cursor.coerceIn(0, input.length)
        val full = normalize(input).take(maxLength)
        // normalize(prefix) is always a prefix of normalize(input), so its length is the mapped offset.
        val mapped = normalize(input.substring(0, at)).length.coerceAtMost(full.length)
        return Edit(full, mapped)
    }

    /** Start (inclusive) and end (exclusive) of the word touching [cursor] in already normalised [text]. */
    private fun wordBounds(text: String, cursor: Int): Pair<Int, Int> {
        val start = if (cursor == 0) 0 else text.lastIndexOf(' ', cursor - 1) + 1
        val end = text.indexOf(' ', cursor).let { if (it < 0) text.length else it }
        return start to end
    }

    /**
     * Suggestions for the word being typed at [cursor] (end of text or in the middle of the phrase). Uses the
     * letters before the cursor as the prefix; fewer than three letters never trigger a lookup.
     */
    fun suggestionsAt(input: String, cursor: Int, limit: Int = MAX_SUGGESTIONS): List<String> {
        require(limit in 1..MAX_SUGGESTIONS) { "invalid suggestion limit" }
        val e = normalizeEdit(input, cursor)
        val (start, _) = wordBounds(e.text, e.cursor)
        val prefix = e.text.substring(start, e.cursor)
        if (prefix.length < MIN_PREFIX_LENGTH || prefix.any { it !in 'a'..'z' }) return emptyList()
        return Bip39Wordlist.words.asSequence().filter { it.startsWith(prefix) }.take(limit).toList()
    }

    /**
     * Replaces only the word touching [cursor] with the chosen BIP-39 [word] and returns the new text with the
     * cursor placed right after the inserted word and its separator, ready for the next word:
     * - at the end of the phrase a single space is appended (except after the 24th word, where nothing follows);
     * - in the middle of the phrase the existing separator is reused and the cursor lands after it.
     */
    fun completeAt(input: String, cursor: Int, word: String): Edit {
        require(Bip39Wordlist.words.binarySearch(word) >= 0) { "word is not in the English BIP-39 list" }
        val e = normalizeEdit(input, cursor)
        val text = e.text
        val (start, end) = wordBounds(text, e.cursor)
        val prefix = text.substring(start, e.cursor)
        require(prefix.isNotEmpty()) { "no unfinished word" }
        require(word.startsWith(prefix)) { "suggestion does not match the current prefix" }
        val before = text.substring(0, start)
        val after = text.substring(end)
        if (after.isEmpty()) {
            val total = before.split(' ').count { it.isNotEmpty() } + 1
            val sep = if (total >= MAX_WORDS) "" else " "
            val out = before + word + sep
            return Edit(out, out.length)
        }
        // [after] starts with the single normalised separator; step over it.
        return Edit(before + word + after, before.length + word.length + 1)
    }

    /**
     * Lowercases ASCII, collapses Unicode whitespace and preserves one trailing
     * space to indicate that the next word has not started. Invalid letters are
     * deliberately preserved for the validator to reject; this is not a spell-corrector.
     */
    fun normalize(input: String): String {
        val out = StringBuilder(input.length)
        var hasContent = false
        var pendingSpace = false
        for (c in input) {
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                if (hasContent) pendingSpace = true
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(if (c in 'A'..'Z') c.lowercaseChar() else c)
                hasContent = true
            }
        }
        if (pendingSpace && hasContent) out.append(' ')
        return out.toString()
    }

    /** Suggestions for the unfinished last word; fewer than three letters never trigger a lookup. */
    fun suggestions(input: String, limit: Int = MAX_SUGGESTIONS): List<String> {
        require(limit in 1..MAX_SUGGESTIONS) { "invalid suggestion limit" }
        val normalized = normalize(input)
        if (normalized.isEmpty() || normalized.last() == ' ') return emptyList()

        val prefix = normalized.substring(normalized.lastIndexOf(' ') + 1)
        if (prefix.length < MIN_PREFIX_LENGTH || prefix.any { it !in 'a'..'z' }) return emptyList()

        return Bip39Wordlist.words.asSequence()
            .filter { it.startsWith(prefix) }
            .take(limit)
            .toList()
    }

    /** Completes only the current partial word and verifies the selected word and prefix. */
    fun complete(input: String, word: String): String {
        require(Bip39Wordlist.words.binarySearch(word) >= 0) { "word is not in the English BIP-39 list" }
        val normalized = normalize(input)
        require(normalized.isNotEmpty() && normalized.last() != ' ') { "no unfinished word" }
        val boundary = normalized.lastIndexOf(' ') + 1
        val prefix = normalized.substring(boundary)
        require(word.startsWith(prefix)) { "suggestion does not match the current prefix" }
        return normalized.substring(0, boundary) + word + " "
    }
}
