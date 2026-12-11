package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.BackupPasswordPolicy
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.CUSTOM_STRONG
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.GENERATED
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.INVALID_UNICODE
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.ONLY_DIGITS
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.PREDICTABLE
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.REPEATED_BLOCK
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.TOO_FEW_DISTINCT
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.TOO_LONG
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict.TOO_SHORT
import com.lockwallet.core.crypto.lwrp.LwrpCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class BackupPasswordPolicyTest {
    private fun v(s: String): BackupPasswordVerdict = BackupPasswordPolicy.evaluate(s.toCharArray())

    @Test fun generatorOutputIsAlwaysAccepted() {
        val r = SecureRandom()
        repeat(500) {
            val pw = LwrpCipher.generatePassword(r)
            try { assertEquals(String(pw), GENERATED, BackupPasswordPolicy.evaluate(pw)) } finally { pw.fill('\u0000') }
        }
    }

    @Test fun generatorShapeIsExact() {
        // 7 words, 9 words, double space, uppercase and a non-wordlist token are not the generator shape.
        assertFalse(v("abandon ability able about above absent absorb").accepted)
        // Nine wordlist words score 99 bits: accepted as a custom password, never reported as the generator.
        assertEquals(CUSTOM_STRONG, v("abandon ability able about above absent absorb abstract absurd"))
        assertFalse(v("abandon  ability able about above absent absorb abstract") == GENERATED)
        assertFalse(v("Abandon ability able about above absent absorb abstract") == GENERATED)
        assertFalse(v("abandon ability able about above absent absorb zzzzzzzz") == GENERATED)
    }

    @Test fun lengthAndUnicodeLimitsMatchExportRule() {
        assertEquals(TOO_SHORT, v("Xk#9q!vB2&mZ"))
        assertEquals(TOO_LONG, v("a".repeat(257)))
        assertEquals(INVALID_UNICODE, BackupPasswordPolicy.evaluate(charArrayOf('a', '\uD800') + "bcdefghijklmnopqrstuvwxyz".toCharArray()))
    }

    @Test fun pinShapedSecretsAreRefusedAtAnyLength() {
        assertEquals(ONLY_DIGITS, v("83591742083591742066"))
        assertEquals(ONLY_DIGITS, v("1234 5678 9012 3456 7890"))
        assertEquals(ONLY_DIGITS, v("9".repeat(40)))
    }

    @Test fun repetitionsAndTinyAlphabetsAreRefused() {
        assertEquals(TOO_FEW_DISTINCT, v("aaaaaaaaaaaaaaaaaaaaaaaa"))
        assertEquals(TOO_FEW_DISTINCT, v("abababababababababababab"))
        assertEquals(REPEATED_BLOCK, v("Xk#9q!vB2Xk#9q!vB2Xk#9q!vB2"))
    }

    @Test fun predictablePatternsAreRefused() {
        listOf(
            "Password1234567890!!",
            "qwertyuiopasdfghjklzxcvbnm",
            "abcdefghijklmnopqrstuvwxyz",
            "zyxwvutsrqponmlkjihgfedcba",
            "1qaz2wsx3edc4rfv5tgb",
            "lockwallet solana 25121990",
            "senha123senhadobanco2024",
            "flamengo10corinthians2024",
            "MinhaSenha@19900101!",
            "abandon ability able about above",
            "correct horse battery staple",
        ).forEach { assertEquals(it, PREDICTABLE, v(it)) }
    }

    @Test fun strongCustomPasswordsAreAccepted() {
        listOf(
            "T7#qL9!vZ2@pX5&mW8\$rK3",
            "gV9}kq2;Rz7^wL4)bN6%tY1",
            "Lâmpada-vermelha_ônibus 7 Trovão quieto#47 Zeca",
        ).forEach { assertEquals(it, CUSTOM_STRONG, v(it)) }
        assertTrue(BackupPasswordPolicy.estimateBits("T7#qL9!vZ2@pX5&mW8\$rK3".toCharArray()) >= BackupPasswordPolicy.MIN_CUSTOM_BITS)
    }

    @Test fun estimateNeverExceedsBruteForceAndDictionaryWordsCostElevenBits() {
        val eightWords = "abandon ability able about above absent absorb abstract".toCharArray()
        val bits = BackupPasswordPolicy.estimateBits(eightWords)
        assertTrue("got $bits", bits in 88.0..96.0)
        val random = "T7#qL9!vZ2@pX5&mW8\$rK3".toCharArray()
        assertTrue(BackupPasswordPolicy.estimateBits(random) <= random.size * (Math.log(95.0) / Math.log(2.0)) + 1e-9)
    }

    @Test fun callerBufferIsLeftUntouched() {
        val pw = "T7#qL9!vZ2@pX5&mW8\$rK3".toCharArray()
        val copy = pw.copyOf()
        BackupPasswordPolicy.evaluate(pw)
        assertTrue(pw.contentEquals(copy))
    }

    @Test fun decomposedUnicodeIsScoredAsTheNfcFormTheKdfReceives() {
        // Phase 6: combining marks of an NFD spelling vanish under NFC before Argon2id; they must earn no credit.
        val nfc = "coração ação paixão maçã"
        val nfd = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD)
        assertFalse(nfc == nfd)
        assertEquals(PREDICTABLE, v(nfc))
        assertEquals(PREDICTABLE, v(nfd))
        assertEquals(BackupPasswordPolicy.estimateBits(nfc.toCharArray()), BackupPasswordPolicy.estimateBits(nfd.toCharArray()), 1e-9)
        val buf = nfd.toCharArray()
        BackupPasswordPolicy.evaluate(buf)
        assertTrue(buf.contentEquals(nfd.toCharArray()))
    }

    @Test fun zigZagKeyboardWalksAndInterleavedSequencesAreRefused() {
        listOf(
            "1q2w3e4r5t6y7u8i9o0p!",
            "Q1W2E3R4T5Y6U7I8O9P0",
            "a1b2c3d4e5f6g7h8i9j0",
            "1a2b3c4d5e6f7g8h9i0j#",
        ).forEach { assertEquals(it, PREDICTABLE, v(it)) }
    }
}
