package com.lockwallet.custody.local.pin

import com.lockwallet.core.crypto.SecretBytes

/** PIN encoding (ADR 0002): only ASCII '0'..'9'; other Unicode digits are rejected, never converted. */
object Pin {
    const val LENGTH = 6
    const val MIN = 6
    const val MAX = 12

    fun isValid(pin: CharArray): Boolean = pin.size in MIN..MAX && pin.all { it in '0'..'9' }

    /** ASCII bytes of a valid PIN as an owned secret. Throws IllegalArgumentException otherwise. */
    fun encode(pin: CharArray): SecretBytes {
        require(isValid(pin)) { "invalid PIN" }
        return SecretBytes.adopt(ByteArray(pin.size) { pin[it].code.toByte() })
    }

    /** Rejects trivial runs, repeated blocks, paired sequences, palindromes, calendar dates and well-known common PINs. */
    fun isTrivial(pin: CharArray): Boolean {
        if (pin.isEmpty()) return true
        if (pin.all { it == pin[0] }) return true
        val asc = (1 until pin.size).all {
            val d = pin[it].code - pin[it - 1].code
            d == 1 || d == -9
        }
        val desc = (1 until pin.size).all {
            val d = pin[it - 1].code - pin[it].code
            d == 1 || d == -9
        }
        if (asc || desc) return true

        if (pin.size % 2 == 0) {
            val half = pin.size / 2
            if ((0 until half).all { pin[it] == pin[it + half] }) return true
        }
        // Palindrome: half the entropy of its length (123321, 122221).
        if ((0 until pin.size / 2).all { pin[it] == pin[pin.size - 1 - it] }) return true
        // Paired sequences (112233), any even length — not just six digits (11223344).
        if (pin.size % 2 == 0) {
            fun samePair(at: Int) = pin[at] == pin[at + 1]
            val pairs = pin.size / 2
            val pairedRun = (0 until pairs).all { samePair(it * 2) } &&
                (1 until pairs).all { i ->
                    val d = pin[i * 2].code - pin[(i - 1) * 2].code
                    d == 1 || d == -1 || d == 9 || d == -9
                }
            if (pairedRun) return true
        }
        // A few long runs (11112222, 111222333): at most three runs, each at least two digits.
        run {
            var runs = 1
            var runLen = 1
            var ok = true
            for (i in 1 until pin.size) {
                if (pin[i] == pin[i - 1]) runLen++
                else {
                    if (runLen < 2) { ok = false; break }
                    runs++; runLen = 1
                }
            }
            if (ok && runLen >= 2 && runs <= 3) return true
        }
        fun twoDigits(at: Int) = (pin[at].code - '0'.code) * 10 + (pin[at + 1].code - '0'.code)
        fun validDayMonth(dayAt: Int, monthAt: Int): Boolean {
            val day = twoDigits(dayAt)
            val month = twoDigits(monthAt)
            return day in 1..31 && month in 1..12
        }
        fun year(at: Int): Int {
            var y = 0
            for (i in 0..3) y = y * 10 + (pin[at + i].code - '0'.code)
            return y
        }
        if (pin.size == 6) {
            if (validDayMonth(0, 2) || validDayMonth(2, 0) || validDayMonth(4, 2)) return true
            // YYYYMM / MMYYYY (199001 = January 1990).
            if (year(0) in 1900..2099 && twoDigits(4) in 1..12) return true
            if (twoDigits(0) in 1..12 && year(2) in 1900..2099) return true
        }
        if (pin.size == 8) {
            // DDMMYYYY / MMDDYYYY / YYYYMMDD (01011990).
            if (validDayMonth(0, 2) && year(4) in 1900..2099) return true
            if (validDayMonth(2, 0) && year(4) in 1900..2099) return true
            if (year(0) in 1900..2099 && validDayMonth(6, 4)) return true
        }
        // Well-known common / keypad-pattern PINs no structural rule above covers (159753, 123789, ...).
        if (BLOCKLIST.any { it.size == pin.size && it.contentEquals(pin) }) return true
        return false
    }

    /** Well-known common / keypad-pattern PINs (public most-common-PIN lists). Compared as CharArrays: no String copy of a PIN. */
    private val BLOCKLIST = listOf(
        "159753", "753951", // keypad diagonals
        "159357", "357951", // diagonal zig-zag
        "123789", "987321", // keypad rows
        "123654", "456321", // keypad row reversals
        "135790", "102030", // odd digits / alternating
        "1478963", "12369874", // keypad column walks
    ).map { it.toCharArray() }
}
