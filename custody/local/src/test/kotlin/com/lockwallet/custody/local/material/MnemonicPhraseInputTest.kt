package com.lockwallet.custody.local.material

import com.lockwallet.core.crypto.Bip39Wordlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class MnemonicPhraseInputTest {
    @Test fun normalizesCaseAndUnicodeWhitespaceButPreservesInvalidCharacters() {
        assertEquals("neither lonely fla", MnemonicPhraseInput.normalize(" Neither\u2009LONELY\tFLA"))
        assertEquals("neither lonely ", MnemonicPhraseInput.normalize("neither   LONELY "))
        assertEquals("viewé", MnemonicPhraseInput.normalize("VIEWé"))
        assertTrue(MnemonicPhraseInput.suggestions("viewé").isEmpty())
    }

    @Test fun suggestionsComeFromThePinnedEnglishListAndNeedThreeLetters() {
        assertTrue(MnemonicPhraseInput.suggestions("neither lonely fl").isEmpty())
        val suggestions = MnemonicPhraseInput.suggestions("neither lonely fla")
        assertTrue(suggestions.contains("flavor"))
        assertTrue(suggestions.all { it in Bip39Wordlist.words && it.startsWith("fla") })
        assertTrue(MnemonicPhraseInput.suggestions("neither lonely flav").contains("flavor"))
        assertTrue(MnemonicPhraseInput.suggestions("neither lonely flavor ").isEmpty())
    }

    @Test fun fourLetterPrefixesUniquelyIdentifyEveryEnglishWord() {
        Bip39Wordlist.words.filter { it.length >= 4 }.forEach { word ->
            assertEquals("four-letter prefix for $word", listOf(word), MnemonicPhraseInput.suggestions(word.take(4)))
        }
    }

    @Test fun selectionReplacesOnlyTheCurrentPartialWordAndAdvances() {
        assertEquals("neither lonely flavor ", MnemonicPhraseInput.complete("neither LONELY fla", "flavor"))
    }

    @Test fun selectionRejectsWordsOutsideTheEnglishListOrPrefix() {
        assertThrows(IllegalArgumentException::class.java) { MnemonicPhraseInput.complete("neither lonely fla", "bonjour") }
        assertThrows(IllegalArgumentException::class.java) { MnemonicPhraseInput.complete("neither lonely fla", "abandon") }
    }

    @Test fun parserAcceptsCaseAndUnicodeWhitespaceWithoutChangingThePhrase() {
        val spaced = " Neither\u2009LONELY\tflavor\nargue grass remind eye tag avocado spot unusual intact "
        PendingMaterial.fromPhrase(spaced.toCharArray()).use { material ->
            assertTrue(material.isMnemonic)
            assertEquals(12, material.wordCount)
        }
    }

    @Test fun defaultSuggestionsIncludeEveryMatchForEveryThreeLetterPrefix() {
        val prefixes = Bip39Wordlist.words.map { it.take(3) }.toSet()
        prefixes.forEach { prefix ->
            val expected = Bip39Wordlist.words.filter { it.startsWith(prefix) }
            val actual = MnemonicPhraseInput.suggestions(prefix)
            assertEquals("all candidates must be shown for prefix $prefix", expected, actual)
            assertTrue("prefix $prefix exceeds safe UI capacity", actual.size <= MnemonicPhraseInput.MAX_SUGGESTIONS)
        }
        assertEquals(13, MnemonicPhraseInput.suggestions("pro").size)
    }

    @Test fun suggestionsCanBeExplicitlyBoundedAndNeverIncludeNonWordlistEntries() {
        assertTrue(MnemonicPhraseInput.suggestions("a").isEmpty())
        val matches = MnemonicPhraseInput.suggestions("pro", limit = 8)
        assertTrue(matches.size <= 8)
        assertFalse(matches.any { it !in Bip39Wordlist.words })
    }

    // ---- 5.XVIII: cursor-aware completion (the cursor never lands in the middle of the chosen word)

    @Test fun tappingASuggestionPutsTheCursorAfterTheWordAndSpace() {
        // "fast" is not a BIP-39 word; "fas" completes to "fashion".
        val e = MnemonicPhraseInput.completeAt("fas", 3, "fashion")
        assertEquals("fashion ", e.text)
        assertEquals(8, e.cursor)
        val f = MnemonicPhraseInput.completeAt("neither LONELY fla", 18, "flavor")
        assertEquals("neither lonely flavor ", f.text)
        assertEquals(f.text.length, f.cursor)
    }

    @Test fun midTextCompletionReplacesOnlyTheActiveWordAndStepsOverTheSeparator() {
        // Cursor right after "fa" inside "abandon fa zoo".
        val e = MnemonicPhraseInput.completeAt("abandon fa zoo", 10, "fault")
        assertEquals(listOf("fault"), MnemonicPhraseInput.suggestionsAt("abandon fau zoo", 11).filter { it == "fault" })
        assertEquals("abandon fault zoo", e.text)
        assertEquals("abandon fault ".length, e.cursor)
        // Cursor in the middle of a word: the whole word is replaced, not just the letters before the cursor.
        val g = MnemonicPhraseInput.completeAt("abandon fasxx zoo", 11, "fashion")
        assertEquals("abandon fashion zoo", g.text)
        assertEquals("abandon fashion ".length, g.cursor)
    }

    @Test fun suggestionsFollowTheCursorNotJustTheLastWord() {
        assertTrue(MnemonicPhraseInput.suggestionsAt("abandon fla zoo", 11).contains("flavor"))
        assertTrue(MnemonicPhraseInput.suggestionsAt("abandon fla zoo", 13).isEmpty())
        assertTrue(MnemonicPhraseInput.suggestionsAt("abandon fla ", 12).isEmpty())
        assertTrue(MnemonicPhraseInput.suggestionsAt("fl", 2).isEmpty())
    }

    @Test fun twelfthWordKeepsASeparatorAndTwentyFourthEndsThePhrase() {
        val eleven = List(11) { "abandon" }.joinToString(" ") + " "
        val twelve = MnemonicPhraseInput.completeAt(eleven + "abo", eleven.length + 3, "about")
        assertEquals(eleven + "about ", twelve.text)
        assertEquals(twelve.text.length, twelve.cursor)
        val twentyThree = List(23) { "abandon" }.joinToString(" ") + " "
        val last = MnemonicPhraseInput.completeAt(twentyThree + "art", twentyThree.length + 3, "art")
        assertEquals(twentyThree + "art", last.text)
        assertEquals(last.text.length, last.cursor)
    }

    @Test fun normalisingKeepsTheCursorOnTheSameLogicalPosition() {
        val e = MnemonicPhraseInput.normalizeEdit("  Neither   LONELY fla", 12)
        assertEquals("neither lonely fla", e.text)
        assertEquals("neither ".length, e.cursor)
        val f = MnemonicPhraseInput.normalizeEdit("abc", 99)
        assertEquals(3, f.cursor)
        assertFalse("never prints the phrase", f.toString().contains("abc"))
    }

    @Test fun cursorCompletionRejectsForeignWordsAndEmptyPrefixes() {
        assertThrows(IllegalArgumentException::class.java) { MnemonicPhraseInput.completeAt("fla", 3, "bonjour") }
        assertThrows(IllegalArgumentException::class.java) { MnemonicPhraseInput.completeAt("fla", 3, "abandon") }
        assertThrows(IllegalArgumentException::class.java) { MnemonicPhraseInput.completeAt("fla ", 4, "flavor") }
    }
}
