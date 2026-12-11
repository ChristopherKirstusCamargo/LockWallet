package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.BackupPasswordPolicy
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict
import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpFormatException
import com.lockwallet.core.crypto.lwrp.LwrpHeader
import com.lockwallet.core.crypto.lwrp.LwrpKdfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import kotlin.random.Random

/**
 * Deterministic fuzzing (fixed seeds) for the cloud-backup password policy and the LWRP v2 header gate.
 * Each target asserts its exact sample count and prints it, so the totals are visible in the test output.
 */
class CloudBackupFuzzTest {
    private fun report(target: String, n: Int) = println("FUZZ core:crypto $target samples=$n")

    private val alphabets = listOf(
        "abcdefghijklmnopqrstuvwxyz", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", "0123456789", " \t\n\r-_.,;:!?@#\$%&*()[]{}",
        "\u0000\u0001\u0007\u001b\u007f\u00a0\u200b\u200d\ufeff", "çãéüñßøåœ", "中文密码测试", "аБвГдЕ", "مرحبا", "😀🔐🗝",
        "\ud800\udc00\udbff\udfff", "\ud800", "\udfff",
    )

    private fun randomPassword(r: Random): CharArray {
        val len = when (r.nextInt(10)) { 0 -> 0; 1 -> r.nextInt(1, 8); 2 -> r.nextInt(250, 600); else -> r.nextInt(8, 80) }
        val out = CharArray(len)
        var i = 0
        while (i < len) {
            when (r.nextInt(12)) {
                0 -> { val c = if (i > 0) out[i - 1] else 'a'; val n = minOf(len - i, r.nextInt(1, 30)); repeat(n) { out[i++] = c } }
                1 -> { val s = "abandonabilityqwerty123456789012342024-01-01passwordsenha"; val st = r.nextInt(s.length); var k = st
                       while (i < len && k < s.length) out[i++] = s[k++] }
                else -> { val a = alphabets[r.nextInt(alphabets.size)]; out[i++] = a[r.nextInt(a.length)] }
            }
        }
        return out
    }

    @Test fun passwordPolicyNeverThrowsNeverMutatesAndStaysConsistent() {
        val r = Random(0x5EED_0001)
        var n = 0
        repeat(30_000) {
            val pw = randomPassword(r)
            val before = pw.copyOf()
            val v = BackupPasswordPolicy.evaluate(pw)
            assertTrue("policy mutated its input", pw.contentEquals(before))
            assertEquals("non-deterministic verdict", v, BackupPasswordPolicy.evaluate(pw))
            if (v == BackupPasswordVerdict.CUSTOM_STRONG) assertTrue(BackupPasswordPolicy.estimateBits(pw) >= BackupPasswordPolicy.MIN_CUSTOM_BITS)
            if (pw.isEmpty()) assertEquals(BackupPasswordVerdict.TOO_SHORT, v)
            pw.fill('\u0000'); assertTrue(pw.all { it == '\u0000' })
            n++
        }
        assertEquals(30_000, n); report("BackupPasswordPolicy.random", n)
    }

    @Test fun generatedPasswordsAreAlwaysAcceptedAsGenerated() {
        val sr = SecureRandom.getInstance("SHA1PRNG").apply { setSeed(0x5EED_0002L) }
        var n = 0
        repeat(2_000) {
            val pw = LwrpCipher.generatePassword(sr)
            assertEquals(BackupPasswordVerdict.GENERATED, BackupPasswordPolicy.evaluate(pw))
            pw.fill('\u0000'); n++
        }
        assertEquals(2_000, n); report("BackupPasswordPolicy.generated", n)
    }

    private fun validHeaderFile(r: Random, size: Int): ByteArray {
        val f = r.nextBytes(size)
        LwrpHeader.MAGIC.copyInto(f, 0); f[4] = 0x02; f[5] = LwrpHeader.KDF_ARGON2ID_V13
        fun u32(off: Int, l: Long) { val v = l.toInt(); f[off] = (v ushr 24).toByte(); f[off + 1] = (v ushr 16).toByte(); f[off + 2] = (v ushr 8).toByte(); f[off + 3] = v.toByte() }
        u32(22, LwrpKdfProfile.STRONG_V2.memoryKiB); u32(26, LwrpKdfProfile.STRONG_V2.iterations); u32(30, LwrpKdfProfile.STRONG_V2.parallelism)
        return f
    }

    @Test fun lwrpHeaderGateRejectsEveryMutationOutsideTheOpaqueFields() {
        val r = Random(0x5EED_0003)
        val sizes = LwrpHeader.VALID_FILE_SIZES.toList()
        var n = 0
        repeat(20_000) { i ->
            val base = validHeaderFile(r, sizes[r.nextInt(sizes.size)])
            assertEquals(2.toByte(), LwrpHeader.parseFile(base).version)
            val m = base.copyOf()
            val mode = i % 4
            val f = when (mode) {
                0 -> { val pos = r.nextInt(0, 6); m[pos] = (m[pos].toInt() xor (1 shl r.nextInt(8))).toByte(); m }
                1 -> { val pos = r.nextInt(22, 34); m[pos] = (m[pos].toInt() xor (1 shl r.nextInt(8))).toByte(); m }
                2 -> m.copyOf(r.nextInt(0, 400).let { if (it in LwrpHeader.VALID_FILE_SIZES) it + 1 else it })
                else -> { m[4] = 0x01; m } // v1 header with a v2 profile is refused; cloud also requires v2 (custody test)
            }
            try { LwrpHeader.parseFile(f); throw AssertionError("mutation $mode accepted") } catch (_: LwrpFormatException) {}
            n++
        }
        assertEquals(20_000, n); report("LwrpHeader.parseFile.mutations", n)
    }
}
