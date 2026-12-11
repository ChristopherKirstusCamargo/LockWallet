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

    /** Rejects trivial runs, repeated blocks, paired sequences and six-digit calendar dates. */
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
        if (pin.size == 6) {
            fun samePair(at: Int) = pin[at] == pin[at + 1]
            val pairedRun = (0..2).all { samePair(it * 2) } &&
                (1..2).all { i ->
                    val d = pin[i * 2].code - pin[(i - 1) * 2].code
                    d == 1 || d == -1 || d == 9 || d == -9
                }
            if (pairedRun) return true

            fun twoDigits(at: Int) = (pin[at].code - '0'.code) * 10 + (pin[at + 1].code - '0'.code)
            fun validDayMonth(dayAt: Int, monthAt: Int): Boolean {
                val day = twoDigits(dayAt)
                val month = twoDigits(monthAt)
                return day in 1..31 && month in 1..12
            }
            if (validDayMonth(0, 2) || validDayMonth(2, 0) || validDayMonth(4, 2)) return true
        }
        if (pin.size == 8 && isCalendarDate8(pin)) return true
        return false
    }

    /** LW-26: eight-digit calendar dates (DDMMYYYY, MMDDYYYY, YYYYMMDD; years 1900–2099) are guessable. */
    private fun isCalendarDate8(pin: CharArray): Boolean {
        fun num(from: Int, len: Int) = (from until from + len).fold(0) { acc, i -> acc * 10 + (pin[i].code - '0'.code) }
        fun date(day: Int, month: Int, year: Int) = year in 1900..2099 && month in 1..12 && day in 1..31
        return date(num(0, 2), num(2, 2), num(4, 4)) || date(num(2, 2), num(0, 2), num(4, 4)) ||
            date(num(6, 2), num(4, 2), num(0, 4))
    }
}
