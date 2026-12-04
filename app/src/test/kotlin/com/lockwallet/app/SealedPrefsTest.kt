package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.custody.local.keystore.AppDataException
import com.lockwallet.custody.local.keystore.AppDataKeys
import com.lockwallet.custody.local.keystore.SealedRecords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Software stand-in for the Keystore data key; models a key that can disappear and a marker that survives. */
private class FakeAppDataKeys : AppDataKeys {
    var key: ByteArray? = ByteArray(32).also(SecureRandom()::nextBytes)
    var marker = false
    var failSeal = false
    override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray {
        if (failSeal) throw AppDataException("sealing unavailable")
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key!!, "AES"))
        c.updateAAD(aad); return c.iv + c.doFinal(plaintext)
    }
    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key ?: throw AppDataException("missing"), "AES"), GCMParameterSpec(128, sealed, 0, 12))
        c.updateAAD(aad); c.doFinal(sealed, 12, sealed.size - 12)
    } catch (e: AppDataException) { throw e } catch (e: Exception) { throw AppDataException("open", e) }
    override fun markerPresent() = marker
    override fun createMarker() { marker = true }
}

@RunWith(RobolectricTestRunner::class)
class SealedPrefsTest {
    private lateinit var ctx: Context
    private val keys = FakeAppDataKeys()
    private val records get() = SealedRecords(keys)
    private val raw get() = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); raw.edit().clear().commit() }

    private fun legacySeed() {
        raw.edit()
            .putString("sp.limit", "5000000000")
            .putString("sp.allow", "1")
            .putString("sp.book", """[{"a":"Addr1","n":"Ana","t":1}]""")
            .putStringSet("recipients", setOf("DestA", "DestB"))
            .commit()
    }

    @Test fun plaintextFromFiveTenIsSealedInOneStepAndStillReadable() {
        legacySeed()
        val p = Prefs(ctx, records)
        assertTrue(keys.marker)
        for (k in listOf("sp.limit", "sp.allow", "sp.book")) assertTrue(k, raw.getString(k, null)!!.startsWith("lwkv2:"))
        assertFalse(raw.all.values.any { it is String && (it.contains("Addr1") || it == "5000000000") })
        assertFalse("legacy set removed", raw.contains("recipients"))
        assertEquals(5_000_000_000L, p.sendPolicy.dailyLimitLamports)
        assertTrue(p.sendPolicy.allowlistOnly)
        assertEquals(setOf("DestA", "DestB"), p.recipients)
        assertEquals("Ana", p.sendPolicy.contacts().single().name)
    }

    @Test fun sealedValuesSurviveRestartAndNewValuesAreWrittenSealed() {
        Prefs(ctx, records).recipients = setOf("X1")
        val again = Prefs(ctx, records)
        assertEquals(setOf("X1"), again.recipients)
        again.recipients = again.recipients + "X2"
        assertEquals(setOf("X1", "X2"), Prefs(ctx, records).recipients)
        assertTrue(raw.getString("recipients.s", null)!!.startsWith("lwkv2:"))
        assertFalse(raw.contains("recipients"))
        Prefs(ctx, records).sendPolicy.enableAllowlist()
        assertTrue(raw.getString("sp.allow", null)!!.startsWith("lwkv2:"))
        assertTrue(Prefs(ctx, records).sendPolicy.allowlistOnly)
    }

    @Test fun plaintextAppearingAfterMigrationIsTreatedAsDamagedNeverAsSettings() {
        Prefs(ctx, records)                 // first start: nothing to migrate, marker created
        raw.edit().putString("sp.limit", "99999999999999").putString("sp.confirmNew", "0").putStringSet("recipients", setOf("Evil")).commit()
        val p = Prefs(ctx, records)
        // Forged plaintext fails closed: the limit becomes 1 lamport, "confirm new address" stays on, the history is empty.
        assertEquals(1L, p.sendPolicy.dailyLimitLamports)
        assertTrue(p.sendPolicy.confirmNewAddress)
        assertTrue(p.recipients.isEmpty())
    }

    @Test fun aFlippedByteInASealedValueFailsClosed() {
        legacySeed(); Prefs(ctx, records)
        val v = raw.getString("sp.limit", null)!!
        val i = v.length - 3
        raw.edit().putString("sp.limit", v.substring(0, i) + (if (v[i] == 'A') 'B' else 'A') + v.substring(i + 1)).commit()
        assertEquals(1L, Prefs(ctx, records).sendPolicy.dailyLimitLamports)
    }

    @Test fun aLostDataKeyFailsClosedAndNeverRestoresPlaintext() {
        legacySeed(); Prefs(ctx, records)
        keys.key = null
        val p = Prefs(ctx, records)
        assertEquals(1L, p.sendPolicy.dailyLimitLamports)
        assertTrue(p.recipients.isEmpty())
        assertTrue(p.sendPolicy.contacts().isEmpty())
    }

    @Test fun theMigrationMarkerLivesInTheKeyStoreNotInThePreferenceFile() {
        legacySeed(); Prefs(ctx, records)
        raw.edit().remove("sealed").putString("sp.limit", "7").commit()
        assertEquals(1L, Prefs(ctx, records).sendPolicy.dailyLimitLamports)
    }

    @Test fun ifSealingBreaksAfterMigrationWritesFailClosedInsteadOfPlaintext() {
        Prefs(ctx, records)
        keys.failSeal = true
        val p = Prefs(ctx, records)
        p.sendPolicy.enableAllowlist()
        assertEquals("lwkv2:!", raw.getString("sp.allow", null))
        assertTrue(p.sendPolicy.allowlistOnly)
    }

    @Test fun beforeAnyMigrationAFailingKeystoreKeepsTheFiveTenBehaviourAndRetriesLater() {
        legacySeed(); keys.failSeal = true
        val p = Prefs(ctx, records)
        assertFalse(keys.marker)
        assertEquals("5000000000", raw.getString("sp.limit", null))
        assertEquals(setOf("DestA", "DestB"), raw.getStringSet("recipients", null))
        assertEquals(5_000_000_000L, p.sendPolicy.dailyLimitLamports)
        keys.failSeal = false
        Prefs(ctx, records)
        assertTrue(keys.marker)
        assertTrue(raw.getString("sp.limit", null)!!.startsWith("lwkv2:"))
    }

    @Test fun interruptedMigrationConverges() {
        legacySeed()
        Prefs(ctx, records); keys.marker = false   // death after the single preference commit, before the marker
        val p = Prefs(ctx, records)
        assertTrue(keys.marker)
        assertEquals(setOf("DestA", "DestB"), p.recipients)
        assertEquals("Ana", p.sendPolicy.contacts().single().name)
        assertEquals(5_000_000_000L, p.sendPolicy.dailyLimitLamports)
    }

    @Test fun withoutRecordsThePlainFiveTenBehaviourIsUnchanged() {
        legacySeed()
        val p = Prefs(ctx)
        assertEquals(setOf("DestA", "DestB"), p.recipients)
        assertEquals("5000000000", raw.getString("sp.limit", null))
        assertNull(raw.getString("recipients.s", null))
    }
}
