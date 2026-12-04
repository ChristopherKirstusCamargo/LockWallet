package com.lockwallet.custody.local

import com.lockwallet.custody.local.keystore.AppDataException
import com.lockwallet.custody.local.keystore.AppDataKeys
import com.lockwallet.custody.local.keystore.SealedRecords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SealedRecordsTest {
    private class Keys : AppDataKeys {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        var marker = false
        override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            c.updateAAD(aad); return c.iv + c.doFinal(plaintext)
        }
        override fun open(aad: ByteArray, sealed: ByteArray): ByteArray = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            c.updateAAD(aad); c.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: Exception) { throw AppDataException("open", e) }
        override fun markerPresent() = marker
        override fun createMarker() { marker = true }
    }

    private val r = SealedRecords(Keys())

    @Test fun roundTripIncludingUnicodeAndEmpty() {
        for (v in listOf("", "5000000000", "Ação – 名前 \u0001", "x".repeat(20_000))) assertEquals(v, r.open("sp.book", r.seal("sp.book", v)))
    }

    @Test fun everyValueIsSealedWithAFreshIv() {
        assertFalse(r.seal("sp.book", "same") == r.seal("sp.book", "same"))
    }

    @Test fun aSealedValueIsBoundToItsRecordName() {
        val s = r.seal("sp.limit", "1")
        try { r.open("sp.allow", s); fail() } catch (_: AppDataException) {}
    }

    @Test fun anyAlteredCharacterIsRejected() {
        val s = r.seal("sp.limit", "123456")
        for (i in SealedRecords.PREFIX.length until s.length) {
            val bad = s.substring(0, i) + (if (s[i] == 'A') 'B' else 'A') + s.substring(i + 1)
            assertTrue("char $i", runCatching { r.open("sp.limit", bad) }.isFailure)
        }
    }

    @Test fun malformedInputIsAnErrorNeverADefault() {
        for (bad in listOf("", "lwkv2:", "lwkv2:!", SealedRecords.UNREADABLE, "lwkv2:AAAA", "plain", "lwkv2:" + "A".repeat(10), "lwkv2:" + "A".repeat(60))) {
            assertTrue(bad, runCatching { r.open("k", bad) }.isFailure)
        }
        assertTrue(r.isSealed(r.seal("k", "v"))); assertFalse(r.isSealed("{}"))
    }

    @Test fun markerStartsAbsentAndStaysOnce() {
        val k = Keys(); val rec = SealedRecords(k)
        assertFalse(rec.migrated); rec.markMigrated(); assertTrue(rec.migrated)
    }
}
