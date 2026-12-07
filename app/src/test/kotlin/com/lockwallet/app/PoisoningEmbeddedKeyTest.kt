package com.lockwallet.app

import com.lockwallet.app.policy.Lookalike
import com.lockwallet.app.policy.knownWithEmbedded
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.ParsedShieldedAddress
import com.lockwallet.core.solana.SolanaPublicKey
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** T7 / L-45: the lookalike detector must also cover the key embedded in a shielded contact. */
@RunWith(RobolectricTestRunner::class)
class PoisoningEmbeddedKeyTest {
    @Test fun imitatorOfEmbeddedKeyWarnsOnceKnownSetIsExpanded() {
        val embedded = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
        val shielded = Base58.encode(
            byteArrayOf(0) + embedded.toByteArray() + ByteArray(32) { 0x11 } + ByteArray(32) { 0x22 })
        assertNotNull(ParsedShieldedAddress.parseOrNull(shielded))
        val imitator = grindImitator(embedded.toBase58())
        // The gap: the 97-byte form alone shares no prefix/suffix with the imitator.
        assertFalse("imitator must not match the 97-byte shielded form", Lookalike.similar(imitator, shielded))
        // The fix: the expanded known set contains the embedded key, so the warning fires.
        val known = knownWithEmbedded(listOf(shielded))
        assertTrue(known.contains(embedded.toBase58()))
        assertEquals(embedded.toBase58(), Lookalike.find(imitator, known))
    }

    @Test fun plainAddressesAreUnchangedByTheExpansion() {
        val a = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        assertEquals(setOf(a), knownWithEmbedded(listOf(a)))
        assertEquals(emptySet<String>(), knownWithEmbedded(emptyList()))
    }

    /**
     * Deterministic imitator: V + k·58⁴ keeps the last 4 Base58 digits exactly (it is a multiple
     * of 58⁴) and, for small k, the first 4 as well (the change is tiny next to a 58⁴⁰ bucket).
     */
    private fun grindImitator(address: String): String {
        val v = BigInteger(1, SolanaPublicKey.fromBase58(address).toByteArray())
        val step = BigInteger.valueOf(58).pow(4)
        for (k in 1..20) {
            val cand = to32Bytes(v.add(step.multiply(BigInteger.valueOf(k.toLong()))))
            val b58 = SolanaPublicKey.of(cand).toBase58()
            if (b58 != address && Lookalike.commonPrefix(b58, address) >= 4 &&
                Lookalike.commonSuffix(b58, address) >= 4
            ) return b58
        }
        throw AssertionError("no imitator found for $address")
    }

    private fun to32Bytes(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32 - raw.size) + raw
            else -> throw AssertionError("overflow")
        }
    }
}
