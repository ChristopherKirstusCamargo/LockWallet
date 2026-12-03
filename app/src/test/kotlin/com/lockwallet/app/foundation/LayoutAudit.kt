package com.lockwallet.app.foundation

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import java.io.File

/**
 * Generic layout audit over the unmerged semantics tree. Finds:
 *  - text leaving the window horizontally;
 *  - a number (anything with a digit next to R$/US$/SOL/%/€ or a grouping separator) clipped, ellipsized or wrapped
 *    to a second line;
 *  - any text clipped without an ellipsis (glyphs cut off), or a word split across two lines;
 *  - two texts overlapping inside the same local layout (lowest common ancestor ≤ [overlapDepth] levels above
 *    both), which is how a real collision looks; floating chrome (pill bar, bars) lives in a different branch near
 *    the root and is not reported against the list it floats over.
 */
object LayoutAudit {
    data class Problem(val where: String, val what: String) { override fun toString() = "$where: $what" }

    private val NUMERIC = Regex("[0-9]")
    private val MONEY = Regex("(R\\$|US\\$|\\$|€|£|SOL|%|[0-9][.,][0-9]{3})")

    fun isNumber(text: String) = NUMERIC.containsMatchIn(text) && MONEY.containsMatchIn(text)

    private class T(val node: SemanticsNode, val text: String, val path: List<Int>, val bounds: Rect)

    /** Nodes inside the subtree tagged [tag] whose top is above [limitPx] are under an opaque bar: not visible. */
    data class Covered(val tag: String, val limitPx: Float)

    fun audit(root: SemanticsNode, where: String, overlapDepth: Int = 4, windowHeightPx: Float? = null, covered: Covered? = null): List<Problem> {
        val out = mutableListOf<Problem>()
        val w = root.boundsInRoot.width
        val h = windowHeightPx ?: root.boundsInRoot.height
        val texts = mutableListOf<T>()
        fun walk(n: SemanticsNode, path: List<Int>, inCovered: Boolean) {
            val tagHere = n.config.getOrNull(SemanticsProperties.TestTag)
            val under = inCovered || (covered != null && tagHere == covered.tag)
            if (under && covered != null && n.boundsInRoot.top < covered.limitPx) {
                n.children.forEachIndexed { i, c -> walk(c, path + i, true) }
                return
            }
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
                ?: n.config.getOrNull(SemanticsProperties.EditableText)?.text
            val b = n.boundsInRoot
            if (text != null && text.isNotBlank() && b.width > 0.5f && b.height > 0.5f && b.bottom > 0f && b.top < h) {
                texts += T(n, text, path, b)
                if (b.left < -1f || b.right > w + 1f) out += Problem(where, "'${text.take(60)}' leaves the window (${b.left.toInt()}..${b.right.toInt()} of ${w.toInt()})")
                val results = mutableListOf<TextLayoutResult>()
                runCatching { n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) }
                results.firstOrNull()?.takeIf { kotlin.math.abs(it.size.width - n.size.width) <= 1 && kotlin.math.abs(it.size.height - n.size.height) <= 1 }?.let { r ->
                    val last = r.lineCount - 1
                    val ellipsized = r.isLineEllipsized(last)
                    val wide = (0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1f }
                    // Initials and icon glyphs (1–2 chars) sit in tight circles; their line box padding is not ink.
                    val tall = text.trim().length > 2 && r.getLineBottom(last) > r.size.height + 2f
                    if (isNumber(text)) {
                        if (ellipsized || wide || tall) out += Problem(where, "number '${text.take(60)}' cut or ellipsized")
                        if (r.lineCount > 1 && text.length <= 40 && !text.contains(' ') && !text.contains('\n')) out += Problem(where, "number '$text' wrapped")
                    } else if ((wide || tall) && !ellipsized) {
                        out += Problem(where, "text '${text.take(60)}' clipped")
                    }
                    val str = r.layoutInput.text.text
                    for (i in 0 until last) {
                        val e = r.getLineEnd(i)
                        if (e in 1 until str.length && str[e - 1].isLetterOrDigit() && str[e].isLetterOrDigit() && !isCjk(str[e - 1]) && !isCjk(str[e]))
                            out += Problem(where, "word split in '${text.take(60)}'")
                    }
                }
            }
            n.children.forEachIndexed { i, c -> walk(c, path + i, under) }
        }
        walk(root, emptyList(), false)
        for (i in texts.indices) for (j in i + 1 until texts.size) {
            val a = texts[i]; val b = texts[j]
            val lca = commonPrefix(a.path, b.path)
            if (a.path.size - lca > overlapDepth || b.path.size - lca > overlapDepth) continue
            if (a.path.size == lca || b.path.size == lca) continue // ancestor / descendant: same text twice
            val ix = a.bounds.intersect(b.bounds)
            if (ix.width > 1.5f && ix.height > 1.5f) out += Problem(where, "'${a.text.take(40)}' overlaps '${b.text.take(40)}'")
        }
        return out
    }

    private fun isCjk(c: Char) = Character.UnicodeScript.of(c.code).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA }

    private fun commonPrefix(a: List<Int>, b: List<Int>): Int { var i = 0; while (i < a.size && i < b.size && a[i] == b[i]) i++; return i }

    /** Where screenshots go: LW_FOUNDATION_SHOTS=/dir (off by default, so CI never writes files). */
    val shotsDir: File? get() = System.getenv("LW_FOUNDATION_SHOTS")?.takeIf { it.isNotBlank() }?.let(::File)
}
