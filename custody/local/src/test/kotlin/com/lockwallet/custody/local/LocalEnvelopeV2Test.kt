package com.lockwallet.custody.local

import com.google.gson.JsonObject
import com.lockwallet.core.crypto.Argon2Params
import com.lockwallet.core.crypto.Argon2id
import com.lockwallet.core.crypto.SecretBytes
import com.lockwallet.custody.local.envelope.EnvelopeAuthException
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.envelope.EnvelopeError
import com.lockwallet.custody.local.envelope.EnvelopeFormatException
import com.lockwallet.custody.local.envelope.LocalEnvelope
import com.lockwallet.custody.local.envelope.LocalEnvelopeV2
import com.lockwallet.custody.local.envelope.SealRandomnessV2
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.pin.Pin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LWLE v2 against an independent oracle (tools/oracle/generate_lwle_v2.py): layout, key schedule, strict parsing. */
class LocalEnvelopeV2Test {
    private val fx = Fixtures.json("lwle-v2.json")
    private val pos = fx.getAsJsonArray("positive").map { it.asJsonObject }
    private val neg = fx.getAsJsonArray("negative").map { it.asJsonObject }

    private fun kekFor(o: JsonObject) = FakeKekStore().apply {
        put(o["alias_id"].asString.hex(), o["kek"].asString.hex(), AuthMode.ofId(o["mode"].asInt)!!)
        biometricsPresented = 100_000
    }

    private fun secret(hex: String) = SecretBytes.copyOf(hex.hex())

    private fun openWithMaster(o: JsonObject, bytes: ByteArray, master: SecretBytes): SecretBytes {
        val env = EnvelopeCodec.parse(bytes)
        val kek = kekFor(o)
        val dekPin = EnvelopeCrypto.unwrapHardware(env, kek.decryptor(env.aliasId(), env.hwIv()))
        return EnvelopeCrypto.openWithPinKey(env, dekPin, master)
    }

    @Test fun oracleEnvelopesParseReencodeDeriveAndOpen() {
        assertEquals(4, pos.size)
        for (o in pos) {
            val bytes = o["envelope_hex"].asString.hex()
            val env = EnvelopeCodec.parse(bytes)
            assertEquals(2, env.version); assertTrue(env.isCurrent)
            assertEquals(o["kek_gen"].asInt, (env as LocalEnvelopeV2).kekGeneration)
            assertEquals(o["memory_kib"].asInt, env.kdfParams.memoryKiB)
            assertEquals(o["iterations"].asInt, env.kdfParams.iterations)
            assertEquals(o["parallelism"].asInt, env.kdfParams.parallelism)
            assertArrayEquals(o["vault_id"].asString.hex(), env.vaultId())
            assertArrayEquals(o["pin_salt"].asString.hex(), env.pinSalt())
            assertEquals(bytes.size, o["material"].asString.length / 2 + 259)
            assertArrayEquals("re-encode is byte-identical", bytes, env.encode())
            // Argon2id master and HKDF wrap key must equal the independent implementation's.
            val master = Pin.encode(o["pin"].asString.toCharArray()).use { EnvelopeCrypto.deriveMasterFor(env, it) }
            master.use { m ->
                assertEquals(o["master"].asString, m.withBytes { it.hex() })
                EnvelopeCrypto.wrapKey(env, m).use { w -> assertEquals(o["pin_wrap"].asString, w.withBytes { it.hex() }) }
                openWithMaster(o, bytes, m).use { opened ->
                    assertEquals(o["material"].asString, opened.withBytes { it.hex() })
                }
            }
        }
    }

    @Test fun sealV2ReproducesTheOracleBytesExactly() {
        for (o in pos) {
            val kek = kekFor(o); kek.fixedIv = o["hw_iv"].asString.hex()
            val src = EnvelopeCodec.parse(o["envelope_hex"].asString.hex())
            val rnd = SealRandomnessV2(o["dek"].asString.hex(), o["seed_nonce"].asString.hex(), o["dekpin_nonce"].asString.hex(), o["wrap_salt"].asString.hex())
            secret(o["material"].asString).use { material ->
                secret(o["master"].asString).use { master ->
                    val env = EnvelopeCrypto.sealV2(
                        src.vaultId(), src.materialId(), src.materialKind, src.derivationProfile, src.accountIndex, src.expectedPubkey(),
                        src.kdfParams, src.pinSalt(), src.aliasId(), src.authMode, material, master, rnd, kek.encryptor(src.aliasId()),
                        kekGen = (src as LocalEnvelopeV2).kekGeneration,
                    )
                    assertEquals(o["id"].asString, o["envelope_hex"].asString, env.encode().hex())
                }
            }
        }
    }

    @Test fun oracleNegativesAreRejectedWithTheExpectedError() {
        assertTrue(neg.size >= 25)
        for (n in neg) {
            val expected = EnvelopeError.valueOf(n["expected_error"].asString)
            val r = runCatching { EnvelopeCodec.parse(n["envelope_hex"].asString.hex()) }.exceptionOrNull()
            assertTrue("${n["id"].asString} -> $r", r is EnvelopeFormatException)
            assertEquals(n["id"].asString, expected, (r as EnvelopeFormatException).error)
        }
    }

    @Test fun v1ParserKeepsRefusingNewerVersionsAndV2ParserRefusesV1() {
        val v2 = pos[0]["envelope_hex"].asString.hex()
        assertEquals(EnvelopeError.UNSUPPORTED_VERSION, (runCatching { LocalEnvelope.parse(v2) }.exceptionOrNull() as EnvelopeFormatException).error)
        val v1 = Fixtures.json("lwle-v1.json").getAsJsonArray("positive")[0].asJsonObject["envelope_hex"].asString.hex()
        assertEquals(1, EnvelopeCodec.parse(v1).version)
        assertTrue(runCatching { LocalEnvelopeV2.parse(v1) }.exceptionOrNull() is EnvelopeFormatException)
    }

    @Test fun everySingleByteFlipOfAnEnvelopeIsRejected() {
        for (o in pos) {
            val good = o["envelope_hex"].asString.hex()
            secret(o["master"].asString).use { master ->
                // Baseline really opens.
                openWithMaster(o, good, master).close()
                for (i in good.indices) {
                    val bad = good.copyOf(); bad[i] = (bad[i].toInt() xor 0x01).toByte()
                    val outcome = runCatching { openWithMaster(o, bad, master).close() }.exceptionOrNull()
                    assertTrue("${o["id"].asString} byte $i must not open (got $outcome)",
                        outcome is EnvelopeFormatException || outcome is KekException || outcome is EnvelopeAuthException)
                }
            }
        }
    }

    @Test fun ciphertextsCannotBeGraftedBetweenEnvelopesOrAcrossVersions() {
        val a = EnvelopeCodec.parse(pos[0]["envelope_hex"].asString.hex()) as LocalEnvelopeV2
        val b = EnvelopeCodec.parse(pos[1]["envelope_hex"].asString.hex()) as LocalEnvelopeV2
        // Inner layers: a's PIN layer cannot be opened with b's AAD context, and v1 and v2 AAD never coincide.
        val aadA = a.aad(com.lockwallet.custody.local.envelope.EnvelopePurpose.SEED)
        val aadB = b.aad(com.lockwallet.custody.local.envelope.EnvelopePurpose.SEED)
        assertFalse(aadA.contentEquals(aadB))
        assertNotEquals(LocalEnvelope.aad(LocalEnvelope.DOMAIN_SEED, a.header()).hex(), aadA.hex())
        val domains = listOf(LocalEnvelopeV2.DOMAIN_SEED, LocalEnvelopeV2.DOMAIN_PIN, LocalEnvelopeV2.DOMAIN_HW,
            LocalEnvelope.DOMAIN_SEED, LocalEnvelope.DOMAIN_PIN, LocalEnvelope.DOMAIN_HW).map { it.hex() }
        assertEquals("six distinct AAD domains", 6, domains.toSet().size)
        // Whole-file graft: b's seed ciphertext inside a's file must fail.
        val grafted = a.encode(); val bBytes = b.encode()
        if (a.materialLength == b.materialLength) {
            bBytes.copyInto(grafted, 153, 153, 153 + b.materialLength + 16)
            assertTrue(runCatching { openWithMaster(pos[0], grafted, secret(pos[0]["master"].asString)) }.isFailure)
        }
    }

    @Test fun everyEnvelopeInstanceGetsItsOwnPinLayerKey() {
        val o = pos[0]
        val env = EnvelopeCodec.parse(o["envelope_hex"].asString.hex()) as LocalEnvelopeV2
        secret(o["master"].asString).use { master ->
            val k1 = EnvelopeCrypto.wrapKey(env, master).use { it.withBytes { b -> b.hex() } }
            // Same master and same wrap salt, different header (other wallet) ⇒ different key.
            val other = EnvelopeCodec.parse(o["envelope_hex"].asString.hex().also { it[6] = (it[6].toInt() xor 1).toByte() })
            val k2 = EnvelopeCrypto.wrapKey(other, master).use { it.withBytes { b -> b.hex() } }
            assertNotEquals(k1, k2)
            // The wrap key is never the Argon2id output itself.
            assertNotEquals(o["master"].asString, k1)
        }
    }

    @Test fun costParametersAreAuthenticatedAndBounded() {
        val o = pos[0]
        val good = o["envelope_hex"].asString.hex()
        // Raising m in the header to another acceptable value is not a format error, but the file no longer opens.
        val bumped = good.copyOf(); bumped[80] = 0x03 // memory_kib 65536 -> 65536 + 0x0300 region still within bounds
        val parsed = runCatching { EnvelopeCodec.parse(bumped) }.getOrNull()
        if (parsed != null) assertTrue(runCatching { openWithMaster(o, bumped, secret(o["master"].asString)) }.isFailure)
        assertFalse(Argon2Params.isAcceptable(Int.MAX_VALUE, 3, 1))
        assertFalse(Argon2Params.isAcceptable(65536, 0, 1))
        assertTrue(Argon2Params.isAcceptable(65536, 3, 1))
        assertEquals(Argon2Params.STRONG, Argon2Params(65536, 3, 1))
    }

    @Test fun argon2ExplicitParametersMatchTheIndependentLibsodiumResult() {
        for (o in pos) {
            val params = Argon2Params(o["memory_kib"].asInt, o["iterations"].asInt, o["parallelism"].asInt)
            Pin.encode(o["pin"].asString.toCharArray()).use { pin ->
                pin.withBytes { Argon2id.derive(it, o["pin_salt"].asString.hex(), params) }.use { m ->
                    assertEquals(o["master"].asString, m.withBytes { it.hex() })
                }
            }
        }
    }

    @Test fun parseRejectsEverySizeOutsideTheExactWindow() {
        val good = pos[0]["envelope_hex"].asString.hex()
        for (n in listOf(0, 1, 5, 137, 274, good.size - 1)) {
            try { EnvelopeCodec.parse(good.copyOf(n)); fail("size $n") } catch (_: EnvelopeFormatException) {}
        }
        assertTrue(runCatching { EnvelopeCodec.parse(good + ByteArray(1)) }.isFailure)
        assertTrue(runCatching { EnvelopeCodec.parse(ByteArray(4096)) }.isFailure)
    }
}
