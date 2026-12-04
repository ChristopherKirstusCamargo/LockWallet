package com.lockwallet.app.ui

import com.lockwallet.core.solana.Amounts

/** Locale-aware display of on-chain amounts, matching the decimal convention accepted by [com.lockwallet.app.UserAmount]. */
object Fmt {
    private fun sep(s: String): String = if (I18n.lang.usesCommaDecimal) s.replace('.', ',') else s
    private fun groupSep(): String = if (I18n.lang.usesCommaDecimal) "." else ","

    fun sol(lamports: Long): String = sep(Amounts.sol(lamports))
    /** Display only (never fed back into an input): exact SOL with regional thousands grouping, 4199999999.87 → "4.199.999.999,87". */
    fun solGrouped(lamports: Long): String {
        val raw = Amounts.sol(lamports)
        val neg = raw.startsWith("-")
        val body = raw.removePrefix("-")
        val int = body.substringBefore('.'); val frac = body.substringAfter('.', "")
        val grouped = int.reversed().chunked(3).joinToString(groupSep()).reversed()
        return (if (neg) "-" else "") + grouped + if (frac.isEmpty()) "" else (if (I18n.lang.usesCommaDecimal) "," else ".") + frac
    }
    /** Whole SOL with regional thousands separator (validator stake): 1381585123456789 → "1.381.585" or "1,381,585". */
    fun solWhole(lamports: Long): String =
        (lamports / 1_000_000_000L).toString().reversed().chunked(3).joinToString(groupSep()).reversed()
    /** Ratio 0..1 as a regional percentage with one decimal: 0.9984 → "99,8%" or "99.8%". */
    fun pct1(r: Double): String =
        sep(java.math.BigDecimal(r * 100).setScale(1, java.math.RoundingMode.DOWN).toPlainString()) + "%"
    /** Basis points as a percentage: 500 → "5%", 250 → "2,5%" or "2.5%". */
    fun bps(b: Int): String =
        sep(java.math.BigDecimal(b).movePointLeft(2).stripTrailingZeros().toPlainString()) + "%"
    fun units(units: Long, decimals: Int): String = sep(Amounts.format(units, decimals))
}
