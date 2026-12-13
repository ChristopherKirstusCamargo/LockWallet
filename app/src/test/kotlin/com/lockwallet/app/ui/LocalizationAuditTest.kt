package com.lockwallet.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static audit of the 10-language catalogue and of UI sources:
 * no mixed-script words, no Portuguese leaking into other slots, no hardcoded Portuguese UI copy
 * outside `tr(...)`, and placeholder parity across all 10 slots.
 */
class LocalizationAuditTest {
    private val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.isDirectory }
    private val sources: List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    private class Call(val file: String, val line: Int, val args: List<String>)

    /** Raw scanner over Kotlin source: string literals (with templates) and `tr(...)` spans. */
    private class Scanner(val s: String) {
        var i = 0
        fun skipString(): String {
            val triple = s.startsWith("\"\"\"", i)
            val start = i
            i += if (triple) 3 else 1
            while (i < s.length) {
                if (triple && s.startsWith("\"\"\"", i)) { i += 3; break }
                val ch = s[i]
                if (!triple && ch == '\\') { i += 2; continue }
                if (s.startsWith("\${", i)) { i += 2; skipCode('}'); continue }
                if (!triple && ch == '"') { i++; break }
                i++
            }
            return s.substring(start, i)
        }
        /** Skips code until the matching [close]; returns the top-level comma-separated pieces. */
        fun skipCode(close: Char): List<String> {
            val parts = mutableListOf<String>(); var depth = 0; var segStart = i
            while (i < s.length) {
                val ch = s[i]
                when {
                    s.startsWith("//", i) -> { val e = s.indexOf('\n', i); i = if (e < 0) s.length else e }
                    s.startsWith("/*", i) -> { val e = s.indexOf("*/", i + 2); i = if (e < 0) s.length else e + 2 }
                    ch == '"' -> skipString()
                    ch == '\'' -> { i++; if (i < s.length && s[i] == '\\') i++; i++; if (i < s.length && s[i] == '\'') i++ }
                    ch == '(' || ch == '{' || ch == '[' -> { depth++; i++ }
                    (ch == ')' || ch == '}' || ch == ']') && depth > 0 -> { depth--; i++ }
                    ch == close && depth == 0 -> { parts += s.substring(segStart, i); i++; return parts }
                    ch == ',' && depth == 0 -> { parts += s.substring(segStart, i); i++; segStart = i }
                    else -> i++
                }
            }
            return parts
        }
    }

    private val trStart = Regex("""(?<![\w.])tr\s*\(|(?<=ui\.)tr\s*\(""")

    private fun trCalls(f: File): Pair<List<Call>, List<IntRange>> {
        val s = f.readText()
        val calls = mutableListOf<Call>(); val spans = mutableListOf<IntRange>()
        for (m in trStart.findAll(s)) {
            if (spans.any { m.range.first in it }) continue
            val sc = Scanner(s); sc.i = m.range.last + 1
            val parts = sc.skipCode(')').map { it.trim() }.filter { it.isNotEmpty() }
            spans += m.range.first until sc.i
            if (s.substring(0, m.range.first).trimEnd().endsWith("fun")) continue // the definition itself
            calls += Call(f.name, s.substring(0, m.range.first).count { it == '\n' } + 1, parts)
        }
        return calls to spans
    }

    private val all by lazy { sources.map { it to trCalls(it) } }
    private val calls by lazy { all.flatMap { it.second.first } }
    private val catalogue by lazy { calls.filter { it.args.size == 10 } }

    private fun literalText(arg: String): String =
        Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(arg).joinToString(" ") { it.groupValues[1] }

    private fun stripTemplates(t: String): String {
        val out = StringBuilder(); var i = 0
        while (i < t.length) {
            if (t.startsWith("\${", i)) { var d = 0; while (i < t.length) { if (t[i] == '{') d++; if (t[i] == '}') { d--; if (d == 0) { i++; break } }; i++ }; out.append(' '); continue }
            if (t[i] == '$' && i + 1 < t.length && (t[i + 1].isLetter() || t[i + 1] == '_')) { i++; while (i < t.length && (t[i].isLetterOrDigit() || t[i] == '_')) i++; out.append(' '); continue }
            out.append(t[i]); i++
        }
        return out.toString().replace("\\n", " ").replace("\\u00A0", " ")
    }

    @Test fun catalogueIsLarge() { assertTrue("tr calls found: ${catalogue.size}", catalogue.size > 900) }

    @Test fun catalogueCallsProvideTenNonblankArguments() {
        val quotedWhitespace = Regex("\"(?:\\s|\\\\[nrt])*\"")
        val rawDelimiter = "\"\"\""
        val bad = calls.flatMap { call ->
            if (call.args.size != 10) {
                listOf("${call.file}:${call.line} has ${call.args.size} translation arguments")
            } else {
                call.args.mapIndexedNotNull { index, arg ->
                    val blank = quotedWhitespace.matches(arg) ||
                        (arg.startsWith(rawDelimiter) && arg.endsWith(rawDelimiter) &&
                            arg.removeSurrounding(rawDelimiter).isBlank())
                    if (blank) "${call.file}:${call.line} has a blank translation in slot $index" else null
                }
            }
        }
        assertTrue("Incomplete translation calls:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun contactsDoNotRenderAHardcodedShieldedBadgeOrContactKind() {
        val (file, audit) = all.single { it.first.name == "Protections.kt" }
        val source = file.readText()
        val scanner = Scanner(source)
        val rawBadge = Regex("""(?i)\s*(?:[·•]\s*)?shielded\s*""")
        val rawKind = Regex("""\??\.kind\??\.(?:name\b|toString\s*\()""")
        val executable = StringBuilder(source)
        while (scanner.i < source.length) {
            val start = scanner.i
            when {
                source.startsWith("//", start) -> scanner.i = source.indexOf('\n', start).takeIf { it >= 0 } ?: source.length
                source.startsWith("/*", start) -> scanner.i = source.indexOf("*/", start + 2).let { if (it < 0) source.length else it + 2 }
                source[start] == '"' -> {
                    val literal = scanner.skipString()
                    assertFalse(
                        "Contacts must use a localized shielded badge",
                        audit.second.none { start in it } &&
                            rawBadge.matches(literal.removeSurrounding("\"\"\"").removeSurrounding("\"")),
                    )
                    assertFalse("Contacts must not interpolate raw contact-kind enum names", rawKind.containsMatchIn(literal))
                }
                else -> { scanner.i++; continue }
            }
            for (index in start until scanner.i) executable.setCharAt(index, ' ')
        }
        assertFalse("Contacts must not show raw contact-kind enum names", rawKind.containsMatchIn(executable))
    }

    @Test fun translationSelectorRoutesTheExactTenSupportedLocales() {
        val source = sources.single { it.name == "I18n.kt" }.readText()
        val expectedTags = linkedMapOf(
            "EN" to "en", "ZH_HANS" to "zh-Hans", "HI_IN" to "hi-IN", "ES" to "es",
            "AR" to "ar", "FR" to "fr", "BN_BD" to "bn-BD", "PT_BR" to "pt-BR",
            "ID_ID" to "id-ID", "UR_PK" to "ur-PK",
        )
        val declarations = Regex("""(?m)^\s*([A-Z][A-Z_]*)\("([a-zA-Z-]+)",[^\n]*$""")
            .findAll(source).toList()
        assertEquals(expectedTags.entries.map { it.key to it.value },
            declarations.map { it.groupValues[1] to it.groupValues[2] })
        assertEquals(setOf("AR", "UR_PK"), declarations
            .filter { Regex("""\bisRtl\s*=\s*true\b""").containsMatchIn(it.value) }
            .map { it.groupValues[1] }.toSet())

        val selector = Regex("""fun\s+tr\s*\([^)]*\)\s*:\s*String\s*=\s*when\s*\(I18n\.lang\)\s*\{([^}]*)}""")
            .find(source)?.groupValues?.get(1) ?: error("Expected an explicit locale selector")
        val branches = Regex("""(?m)^\s*AppLanguage\.([A-Z_]+)\s*->\s*([a-z]+)\s*$""")
            .findAll(selector).associate { it.groupValues[1] to it.groupValues[2] }
        val expectedSlots = expectedTags.mapValues { (_, tag) -> tag.substringBefore('-') }
        assertEquals(expectedSlots, branches)
        assertFalse("Supported languages must not fall back to an unrelated slot",
            Regex("""\belse\s*->""").containsMatchIn(selector))
    }

    @Test fun noMixedScriptWords() {
        val bad = mutableListOf<String>()
        for (c in catalogue) for (arg in c.args) {
            val text = stripTemplates(literalText(arg))
            for (word in text.split(Regex("[^\\p{L}\\p{M}]+"))) {
                val scripts = word.codePoints().toArray().map { Character.UnicodeScript.of(it) }
                    .filter { it != Character.UnicodeScript.COMMON && it != Character.UnicodeScript.INHERITED }.toSet()
                if (scripts.size > 1) bad += "${c.file}:${c.line} '$word' $scripts"
            }
        }
        assertTrue("Mixed-script words:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun noPortugueseInOtherSlots() {
        val ptOnly = Regex("[ãõÃÕ]|ção\\b|ções\\b|\\bnão\\b|\\bvocê\\b|\\bvocês\\b")
        val bad = mutableListOf<String>()
        for (c in catalogue) c.args.forEachIndexed { idx, arg ->
            if (idx == 7) return@forEachIndexed
            val text = stripTemplates(literalText(arg))
            if (ptOnly.containsMatchIn(text)) bad += "${c.file}:${c.line} slot $idx: $text"
            if (idx == 3 && Regex("[çÇ]").containsMatchIn(text)) bad += "${c.file}:${c.line} es slot has 'ç': $text"
        }
        assertTrue("Portuguese leaks:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun noHardcodedPortugueseUiCopy() {
        val pt = Regex("[ãõçÃÕÇáéíóúâêôÁÉÍÓÚÂÊÔ]|\\b(não|você|Carteira|Endereço|Saldo|Enviar|Contato|Taxa|Valor|Sacar|Nenhum|Informe)\\b")
        val bad = mutableListOf<String>()
        for ((f, r) in all) {
            if (f.name == "I18n.kt") continue // language names in their own language
            val s = f.readText(); val spans = r.second
            val sc = Scanner(s)
            while (sc.i < s.length) {
                when {
                    s.startsWith("//", sc.i) -> { val e = s.indexOf('\n', sc.i); sc.i = if (e < 0) s.length else e }
                    s.startsWith("/*", sc.i) -> { val e = s.indexOf("*/", sc.i + 2); sc.i = if (e < 0) s.length else e + 2 }
                    s[sc.i] == '\'' -> { sc.i++; if (sc.i < s.length && s[sc.i] == '\\') sc.i++; sc.i += 2 }
                    s[sc.i] == '"' -> {
                        val at = sc.i; val lit = sc.skipString()
                        if (spans.none { at in it } && pt.containsMatchIn(stripTemplates(lit)))
                            bad += "${f.name}:${s.substring(0, at).count { it == '\n' } + 1} $lit"
                    }
                    else -> sc.i++
                }
            }
        }
        assertTrue("Hardcoded Portuguese outside tr(...):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun placeholderParityAcrossSlots() {
        val simple = Regex("\\$\\{([a-z_][A-Za-z0-9_]*)}|\\$([a-z_][A-Za-z0-9_]*)")
        val bad = mutableListOf<String>()
        for (c in catalogue) {
            val texts = c.args.map { literalText(it) }
            val required = simple.findAll(texts[0]).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
            texts.forEachIndexed { idx, t ->
                val words = Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(
                    Regex("\\$\\{[^}]*}|\\$[A-Za-z_][A-Za-z0-9_]*").findAll(t).joinToString(" ") { it.value }
                ).map { it.value }.toSet()
                val missing = required - words
                val extra = simple.findAll(t).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet() - required - Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(c.args[0]).map { it.value }.toSet()
                if (missing.isNotEmpty() || extra.isNotEmpty()) bad += "${c.file}:${c.line} slot $idx missing=$missing extra=$extra"
            }
        }
        assertTrue("Placeholder mismatches:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
