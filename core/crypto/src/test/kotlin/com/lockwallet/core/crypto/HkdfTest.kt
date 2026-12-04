package com.lockwallet.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HkdfTest {
    private fun h(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.h() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun run(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int) =
        SecretBytes.copyOf(ikm).use { k -> Hkdf.sha256(k, salt, info, len).use { it.withBytes { b -> b.h() } } }

    /** RFC 5869 Appendix A, test cases 1–3 (SHA-256). */
    @Test fun rfc5869KnownAnswers() {
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            run(ByteArray(22) { 0x0b }, h("000102030405060708090a0b0c"), h("f0f1f2f3f4f5f6f7f8f9"), 42),
        )
        assertEquals(
            "b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87",
            run(ByteArray(80) { it.toByte() }, ByteArray(80) { (0x60 + it).toByte() }, ByteArray(80) { (0xb0 + it).toByte() }, 82),
        )
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            run(ByteArray(22) { 0x0b }, ByteArray(0), ByteArray(0), 42),
        )
    }

    @Test fun contextSeparatesOutputs() {
        val ikm = ByteArray(32) { 7 }
        val a = run(ikm, ByteArray(16) { 1 }, "a".toByteArray(), 32)
        assertNotEquals(a, run(ikm, ByteArray(16) { 2 }, "a".toByteArray(), 32))
        assertNotEquals(a, run(ikm, ByteArray(16) { 1 }, "b".toByteArray(), 32))
        assertEquals(a, run(ikm, ByteArray(16) { 1 }, "a".toByteArray(), 32))
    }

    @Test fun rejectsAbsurdLengthsAndClosedSecrets() {
        val k = SecretBytes.copyOf(ByteArray(32))
        for (bad in listOf(0, -1, Hkdf.MAX_OUTPUT + 1)) {
            assertTrue(runCatching { Hkdf.sha256(k, ByteArray(0), ByteArray(0), bad) }.isFailure)
        }
        k.close()
        assertTrue(runCatching { Hkdf.sha256(k, ByteArray(0), ByteArray(0), 32) }.isFailure)
    }

    @Test fun argon2ParamsAreBoundedOnBothSides() {
        assertEquals(KdfProfile.STRONG_V2.memoryKiB, Argon2Params.STRONG.memoryKiB)
        assertEquals(KdfProfile.STRONG_V2.iterations, Argon2Params.STRONG.iterations)
        assertTrue(Argon2Params.isAcceptable(19456, 2, 1))
        assertTrue(!Argon2Params.isAcceptable(19455, 2, 1))   // floor: nothing weaker than the legacy profile
        assertTrue(!Argon2Params.isAcceptable(65536, 1, 1))
        assertTrue(!Argon2Params.isAcceptable(131073, 3, 1))  // ceiling: a hostile header cannot demand gigabytes
        assertTrue(!Argon2Params.isAcceptable(65536, 11, 1))
        assertTrue(!Argon2Params.isAcceptable(65536, 3, 0))
        assertTrue(!Argon2Params.isAcceptable(65536, 3, 5))
        assertTrue(runCatching { Argon2Params(1, 1, 1) }.isFailure)
    }

    /** The explicit-parameter overload must equal the profile overload for the same numbers. */
    @Test fun argon2ExplicitParamsEqualProfile() {
        val pw = "483917".toByteArray(); val salt = ByteArray(16) { it.toByte() }
        val a = Argon2id.derive(pw, salt, KdfProfile.OWASP_V1).withBytes { it.h() }
        val b = Argon2id.derive(pw, salt, Argon2Params(KdfProfile.OWASP_V1.memoryKiB, KdfProfile.OWASP_V1.iterations, 1)).withBytes { it.h() }
        assertEquals(a, b)
    }
}
