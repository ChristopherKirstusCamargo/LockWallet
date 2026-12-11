package com.lockwallet.app.ui

/**
 * Arabic number agreement for counted nouns: 1 and 2 use the singular/dual form,
 * 3–10 take the plural, and 11 and above take the singular accusative ("12 رقمًا").
 */
internal fun arCount(n: Int, one: String, few: String, many: String): String = when {
    n in 3..10 -> "$n $few"
    n >= 11 -> "$n $many"
    else -> "$n $one"
}

/** "6 أرقام" / "12 رقمًا" for PIN lengths and digit counts. */
internal fun arDigits(n: Int): String = arCount(n, "رقم", "أرقام", "رقمًا")
