package com.lockwallet.core.crypto.lwrp

import com.lockwallet.core.crypto.Bip39Wordlist
import com.lockwallet.core.crypto.wipe
import java.nio.CharBuffer
import java.text.Normalizer
import kotlin.math.ln

/** Outcome of the cloud-backup password policy. Only [GENERATED] and [CUSTOM_STRONG] may seal a package. */
enum class BackupPasswordVerdict(val accepted: Boolean) {
    /** Exactly the 8-word generator shape (8 × 11 bits = 88 bits). */
    GENERATED(true),
    /** A custom password whose conservative estimate reaches [BackupPasswordPolicy.MIN_CUSTOM_BITS]. */
    CUSTOM_STRONG(true),
    TOO_SHORT(false),
    TOO_LONG(false),
    INVALID_UNICODE(false),
    /** Only digits: a PIN-shaped secret, whatever its length. */
    ONLY_DIGITS(false),
    /** Too few distinct characters. */
    TOO_FEW_DISTINCT(false),
    /** The whole password is one shorter block repeated. */
    REPEATED_BLOCK(false),
    /** Built from predictable parts (sequences, keyboard walks, dates, common words, dictionary words). */
    PREDICTABLE(false),
}

/**
 * Offline-attack resistance policy for passwords that seal a package destined for a cloud provider.
 *
 * A cloud copy can be downloaded by anyone who controls the provider account (or the provider itself), so the
 * only barrier is the password under Argon2id STRONG_V2. The policy is 100 % local, never calls any service and
 * works on `CharArray` only (no immutable String copies of the password; the working buffers are wiped).
 *
 * Custom passwords are scored with a conservative minimum-description estimate: the password is split into the
 * cheapest sequence of predictable tokens (BIP-39 words, common weak words, character runs, alphabetic/numeric
 * sequences, keyboard walks, dates, digit runs) and brute-force characters; the attacker is assumed to know the
 * patterns. The estimate is a heuristic lower bound, not a proof of entropy. The generator remains the
 * recommended default.
 *
 * Manual SAF exports keep their existing rule (UTF-8 length 20–256 bytes) so existing behaviour does not regress.
 */
object BackupPasswordPolicy {
    /** Minimum conservative estimate for custom passwords (the generator yields 88 bits). */
    const val MIN_CUSTOM_BITS = 80.0
    const val MIN_DISTINCT_CHARS = 8

    private const val WORD_BITS = 11.0 // log2(2048)
    private const val COMMON_BITS = 4.0
    private const val SEPARATOR_BITS = 0.0 // the attacker is assumed to know the separator
    /** Upper bound charged for any alphabetic run: an attacker dictionary of ~2^18 words covers real words. */
    private const val DICTIONARY_BITS = 18.0
    private val log2 = ln(2.0)
    private fun lg(x: Double) = ln(x) / log2

    private val keyboardRows = listOf(
        "1234567890-=", "qwertyuiop[]", "asdfghjkl;'", "zxcvbnm,./",
        "azertyuiop", "qsdfghjklm", "wxcvbn", "qwertzuiop", "yxcvbnm",
        "1qaz2wsx3edc4rfv5tgb6yhn7ujm8ik9ol0p", "zaq1xsw2cde3vfr4bgt5nhy6mju7",
        // Zig-zag walks across the digit and letter rows, and interleaved letter/digit sequences.
        "1q2w3e4r5t6y7u8i9o0p", "q1w2e3r4t5y6u7i8o9p0", "a1b2c3d4e5f6g7h8i9j0", "1a2b3c4d5e6f7g8h9i0j",
    )

    /** Frequent password fragments (pt-BR and English) plus the project's own names. Lowercase ASCII. */
    private val commonTokens = listOf(
        "password", "passw0rd", "senha", "segredo", "secret", "admin", "login", "welcome", "bemvindo",
        "letmein", "iloveyou", "teamo", "monkey", "dragon", "master", "shadow", "sunshine", "princess",
        "football", "futebol", "flamengo", "corinthians", "palmeiras", "brasil", "brazil", "qwerty", "abc",
        "lockwallet", "lock", "wallet", "carteira", "solana", "bitcoin", "crypto", "cripto", "phantom",
        "backup", "recovery", "google", "github", "microsoft", "onedrive", "drive", "trustno1", "changeme",
    )

    private class Trie {
        val next = HashMap<Char, Trie>()
        var terminal = false
    }

    private val wordTrie: Trie = buildTrie(Bip39Wordlist.words)
    private val commonTrie: Trie = buildTrie(commonTokens)

    private fun buildTrie(words: List<String>): Trie {
        val root = Trie()
        for (w in words) {
            var n = root
            for (c in w) n = n.next.getOrPut(c) { Trie() }
            n.terminal = true
        }
        return root
    }

    /** Evaluates [password] without keeping or copying it beyond wiped working buffers. */
    fun evaluate(password: CharArray): BackupPasswordVerdict {
        try {
            LwrpCipher.encodePassword(password, LwrpCipher.MIN_EXPORT_PASSWORD_BYTES).close()
        } catch (e: LwrpPasswordException) {
            return when (e.error) {
                LwrpPasswordError.TOO_SHORT -> BackupPasswordVerdict.TOO_SHORT
                LwrpPasswordError.TOO_LONG -> BackupPasswordVerdict.TOO_LONG
                LwrpPasswordError.INVALID_UNICODE -> BackupPasswordVerdict.INVALID_UNICODE
            }
        }
        // Score exactly what the KDF receives: encodePassword hashes the NFC form, so a decomposed (NFD) spelling
        // must not earn extra credit for combining marks that disappear before Argon2id.
        val pw = nfc(password)
        val lower = CharArray(pw.size) { pw[it].lowercaseChar() }
        try {
            if (isGeneratedShape(lower) && pw.contentEquals(lower)) return BackupPasswordVerdict.GENERATED
            if (pw.all { it in '0'..'9' || it.isWhitespace() }) return BackupPasswordVerdict.ONLY_DIGITS
            if (distinctCount(lower) < MIN_DISTINCT_CHARS) return BackupPasswordVerdict.TOO_FEW_DISTINCT
            if (isRepeatedBlock(lower)) return BackupPasswordVerdict.REPEATED_BLOCK
            return if (estimateBits(pw, lower) >= MIN_CUSTOM_BITS) BackupPasswordVerdict.CUSTOM_STRONG
            else BackupPasswordVerdict.PREDICTABLE
        } finally {
            lower.wipe()
            if (pw !== password) pw.wipe()
        }
    }

    /** Conservative estimate in bits (exposed for tests and for a strength hint in the UI). Scores the NFC form. */
    fun estimateBits(password: CharArray): Double {
        val pw = nfc(password)
        val lower = CharArray(pw.size) { pw[it].lowercaseChar() }
        try { return estimateBits(pw, lower) } finally { lower.wipe(); if (pw !== password) pw.wipe() }
    }

    /** [password] itself when already NFC (the common case), otherwise a normalized copy the caller wipes. */
    private fun nfc(password: CharArray): CharArray {
        val cs = CharBuffer.wrap(password)
        return if (Normalizer.isNormalized(cs, Normalizer.Form.NFC)) password
        else Normalizer.normalize(cs, Normalizer.Form.NFC).toCharArray()
    }

    private fun distinctCount(s: CharArray): Int {
        val seen = HashSet<Char>()
        for (c in s) seen.add(c)
        val n = seen.size
        seen.clear()
        return n
    }

    private fun isRepeatedBlock(s: CharArray): Boolean {
        val n = s.size
        for (len in 1..n / 2) {
            if (n % len != 0) continue
            var ok = true
            for (i in len until n) if (s[i] != s[i - len]) { ok = false; break }
            if (ok) return true
        }
        return false
    }

    /** 8 lowercase BIP-39 words separated by exactly one ASCII space, nothing else. */
    private fun isGeneratedShape(s: CharArray): Boolean {
        var words = 0
        var i = 0
        while (i < s.size) {
            var n: Trie? = wordTrie
            val start = i
            while (i < s.size && s[i] != ' ') { n = n?.next?.get(s[i]); i++ }
            if (i == start || n == null || !n.terminal) return false
            words++
            if (i < s.size) { i++; if (i == s.size) return false }
        }
        return words == LwrpCipher.GENERATED_WORDS
    }

    private fun charsetBits(s: CharArray): Double {
        var lower = false; var upper = false; var digit = false; var symbol = false; var other = false
        for (c in s) when {
            c in 'a'..'z' -> lower = true
            c in 'A'..'Z' -> upper = true
            c in '0'..'9' -> digit = true
            c.code in 0x20..0x7e -> symbol = true
            else -> other = true
        }
        var size = 0
        if (lower) size += 26
        if (upper) size += 26
        if (digit) size += 10
        if (symbol) size += 33
        if (other) size += 100
        return lg(size.coerceAtLeast(2).toDouble())
    }

    /**
     * Minimum-cost segmentation (dynamic programming over end positions). Each predictable token found in the
     * lowercase copy is charged its pattern cost; uppercase variation inside a token adds one bit.
     */
    private fun estimateBits(original: CharArray, s: CharArray): Double {
        val n = s.size
        if (n == 0) return 0.0
        val bruteChar = charsetBits(original)
        val best = DoubleArray(n + 1) { Double.MAX_VALUE }
        best[0] = 0.0
        fun relax(start: Int, end: Int, cost: Double, pattern: Boolean = true) {
            if (best[start] == Double.MAX_VALUE) return
            val caseBits = if (pattern && (start until end).any { original[it] != s[it] }) 1.0 else 0.0
            val v = best[start] + cost + caseBits
            if (v < best[end]) best[end] = v
        }
        for (i in 0 until n) {
            if (best[i] == Double.MAX_VALUE) continue
            relax(i, i + 1, if (s[i] == ' ' || s[i] == '-' || s[i] == '_' || s[i] == '.') minOf(SEPARATOR_BITS, bruteChar) else bruteChar, pattern = false)
            // Any alphabetic run may be a dictionary word in some language.
            var a = i
            while (a < n && s[a].isLetter()) a++
            for (end in i + 4..a) relax(i, end, minOf(DICTIONARY_BITS, (end - i) * bruteChar))
            trieMatches(wordTrie, s, i) { end -> if (end - i >= 3) relax(i, end, WORD_BITS) }
            trieMatches(commonTrie, s, i) { end -> relax(i, end, COMMON_BITS) }
            // Runs of one character.
            var j = i + 1
            while (j < n && s[j] == s[i]) j++
            for (end in i + 3..j) relax(i, end, bruteChar + lg((end - i).toDouble()))
            // Ascending / descending sequences of letters or digits.
            for (dir in intArrayOf(1, -1)) {
                var k = i + 1
                while (k < n && sameClass(s[i], s[k]) && s[k].code - s[k - 1].code == dir) k++
                for (end in i + 3..k) relax(i, end, 5.0 + lg((end - i).toDouble()))
            }
            // Keyboard walks (forward or backward along a row).
            for (row in keyboardRows) {
                val len = longestRowWalk(row, s, i)
                for (end in i + 4..i + len) relax(i, end, 6.0 + lg((end - i).toDouble()))
            }
            // Digit runs and dates.
            var d = i
            while (d < n && s[d] in '0'..'9') d++
            for (end in i + 2..d) {
                val len = end - i
                relax(i, end, len * lg(10.0))
                if ((len == 6 || len == 8) && looksLikeDate(s, i, len)) relax(i, end, 16.0)
                if (len == 4 && year(s, i) in 1900..2099) relax(i, end, 7.0)
            }
        }
        return best[n]
    }

    private fun sameClass(a: Char, b: Char) =
        (a in 'a'..'z' && b in 'a'..'z') || (a in '0'..'9' && b in '0'..'9')

    private inline fun trieMatches(root: Trie, s: CharArray, start: Int, onMatch: (Int) -> Unit) {
        var node: Trie = root
        var i = start
        while (i < s.size) {
            node = node.next[s[i]] ?: return
            i++
            if (node.terminal) onMatch(i)
        }
    }

    private fun longestRowWalk(row: String, s: CharArray, start: Int): Int {
        var best = 0
        for (p in row.indices) {
            if (row[p] != s[start]) continue
            for (dir in intArrayOf(1, -1)) {
                var len = 1
                while (start + len < s.size) {
                    val q = p + dir * len
                    if (q !in row.indices || row[q] != s[start + len]) break
                    len++
                }
                if (len > best) best = len
            }
        }
        return best
    }

    private fun num(s: CharArray, off: Int, len: Int): Int {
        var v = 0
        for (k in off until off + len) v = v * 10 + (s[k] - '0')
        return v
    }

    private fun year(s: CharArray, off: Int) = num(s, off, 4)

    private fun validDay(d: Int, m: Int) = m in 1..12 && d in 1..31

    private fun looksLikeDate(s: CharArray, off: Int, len: Int): Boolean = if (len == 8) {
        (validDay(num(s, off, 2), num(s, off + 2, 2)) && year(s, off + 4) in 1900..2099) || // ddmmyyyy
            (validDay(num(s, off + 2, 2), num(s, off, 2)) && year(s, off + 4) in 1900..2099) || // mmddyyyy
            (year(s, off) in 1900..2099 && validDay(num(s, off + 6, 2), num(s, off + 4, 2))) // yyyymmdd
    } else {
        validDay(num(s, off, 2), num(s, off + 2, 2)) || validDay(num(s, off + 2, 2), num(s, off, 2)) ||
            validDay(num(s, off + 4, 2), num(s, off + 2, 2))
    }
}
