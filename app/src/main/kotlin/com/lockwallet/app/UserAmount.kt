package com.lockwallet.app

import com.lockwallet.app.ui.S
import com.lockwallet.core.solana.Amounts

/**
 * Amounts typed by the user (pt-BR). On top of the strict core parser:
 *  - "1.000" / "12.500" (dot + exactly 3 digits, non-zero integer part, no comma) is refused as ambiguous: in pt-BR
 *    it reads as one thousand, while the parser would read one. Comma is the decimal separator. The same applies
 *    to any integer part with a ".000" fraction ("1000.000", L-83): a trailing ".000" adds nothing to a decimal.
 *  - SOL is capped far below Long.MAX_VALUE so every later sum (amount + rent + fee) is overflow-free.
 */
object UserAmount {
    /** 10^9 SOL in lamports — above the whole supply, ~9 000× below Long.MAX_VALUE. */
    const val MAX_SOL_LAMPORTS = 1_000_000_000L * 1_000_000_000L
    private val AMBIGUOUS_DOT = Regex("^0*[1-9][0-9]{0,2}\\.[0-9]{3}$")
    private val AMBIGUOUS_COMMA = Regex("^0*[1-9][0-9]{0,2},[0-9]{3}$")
    /**
     * L-83: the 1–3-digit rule above misses "1000.000" (pt-BR grouping for one million, parsed as 1000 — a
     * silent 1000x error in intent). A trailing ".000" adds nothing to a decimal, so any integer part with a
     * ".000"/",000" fraction is refused as ambiguous. A non-zero fraction ("1234.567") stays a valid decimal:
     * pt-BR grouping of 1.234.567 is written "1.234.567" (two separators), never with a single dot.
     */
    private val AMBIGUOUS_DOT_ZEROS = Regex("^0*[1-9][0-9]{3,}\\.000$")
    private val AMBIGUOUS_COMMA_ZEROS = Regex("^0*[1-9][0-9]{3,},000$")

    fun ambiguous(text: String): Boolean {
        val t = text.trim()
        return if (com.lockwallet.app.ui.I18n.lang.usesCommaDecimal) {
            !t.contains(',') && (AMBIGUOUS_DOT.matches(t) || AMBIGUOUS_DOT_ZEROS.matches(t))
        } else {
            !t.contains('.') && (AMBIGUOUS_COMMA.matches(t) || AMBIGUOUS_COMMA_ZEROS.matches(t))
        }
    }

    fun units(text: String, decimals: Int): Long {
        if (ambiguous(text)) throw ChainModel.UserError(S.AMBIGUOUS_AMOUNT)
        return Amounts.parse(text, decimals) ?: throw ChainModel.UserError(S.BAD_AMOUNT)
    }

    fun sol(text: String): Long = units(text, 9).also { if (it > MAX_SOL_LAMPORTS) throw ChainModel.UserError(S.BAD_AMOUNT) }

    /** Same rules, no exception (for live hints). */
    fun solOrNull(text: String): Long? = runCatching { sol(text) }.getOrNull()
}
