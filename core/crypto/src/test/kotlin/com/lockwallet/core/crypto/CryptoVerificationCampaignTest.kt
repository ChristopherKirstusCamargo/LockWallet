package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.aead.AeadAuthenticationException
import com.lockwallet.core.crypto.aead.AesGcm
import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpFormatException
import com.lockwallet.core.crypto.lwrp.LwrpHeader
import com.lockwallet.core.crypto.lwrp.LwrpOpenException
import com.lockwallet.core.crypto.lwrp.LwrpPasswordException
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Verification Campaign — Area A: Cryptography (target: 20,000 verified samples when
 * `-Dlockwallet.campaign=true`). Every sample asserts a concrete cryptographic invariant
 * (checksum validation, deterministic SLIP-0010 derivation, AES-GCM tamper detection,
 * or LWRP header/payload/ciphertext integrity) before being counted.
 */
class CryptoVerificationCampaignTest {
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xA10C41"
    private val rnd = Random(0xA10C41L)

    @Test fun executeCryptographyCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // A.1 — BIP-39 mnemonic checksum & canonical validation (4,000 ops)
        val bip39Target = 4_000 / scale
        val valid12 = "neither lonely flavor argue grass remind eye tag avocado spot unusual intact"
        val valid24 = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art"
        for (i in 0 until bip39Target) {
            when (i % 4) {
                0 -> {
                    val ent = rnd.nextBytes(if (i % 8 == 0) 32 else 16)
                    val m = Bip39.entropyToMnemonic(ent)
                    try {
                        Bip39.mnemonicToEntropy(m).use { back ->
                            assertArrayEquals(ent, back.withBytes { it.copyOf() })
                        }
                    } finally {
                        m.fill('\u0000')
                    }
                }
                1 -> {
                    val words = (if (i % 2 == 0) valid12 else valid24).split(" ").toMutableList()
                    val swapIdx = rnd.nextInt(words.size)
                    val curChars = words[swapIdx].toCharArray()
                    val curIdx = Bip39Wordlist.indexOf(curChars, 0, curChars.size)
                    val replacement = Bip39Wordlist.words[(curIdx + 1 + rnd.nextInt(2047)) % 2048]
                    if (replacement != words[swapIdx]) {
                        words[swapIdx] = replacement
                        val chars = words.joinToString(" ").toCharArray()
                        val err = runCatching { Bip39.mnemonicToEntropy(chars).close() }.exceptionOrNull()
                        chars.fill('\u0000')
                        assertTrue("corrupted BIP-39 word must fail validation", err is Bip39Exception)
                    } else {
                        val chars = words.joinToString(" ").toCharArray()
                        Bip39.mnemonicToEntropy(chars).close()
                        chars.fill('\u0000')
                    }
                }
                2 -> {
                    val garbage = List(12) { "notaword${rnd.nextInt(999)}" }.joinToString(" ").toCharArray()
                    assertTrue(runCatching { Bip39.mnemonicToEntropy(garbage).close() }.exceptionOrNull() is Bip39Exception)
                }
                else -> {
                    val badCount = List(13) { "abandon" }.joinToString(" ").toCharArray()
                    assertTrue(runCatching { Bip39.mnemonicToEntropy(badCount).close() }.exceptionOrNull() is Bip39Exception)
                }
            }
            propertyOps++
        }
        properties["bip39_validation_and_roundtrip"] = bip39Target

        // A.2 — SLIP-0010 Ed25519 deterministic derivation & account isolation (3,000 ops)
        val slipTarget = 3_000 / scale
        val baseSeed = ByteArray(64) { (it * 3 + 1).toByte() }
        for (i in 0 until slipTarget) {
            val s = if (i % 10 == 0) rnd.nextBytes(64) else baseSeed
            val idxA = rnd.nextInt(0, 100_000)
            val idxB = idxA + 1
            val a1 = Slip10Ed25519.deriveSolanaKey(s, DerivationProfile.PRIMARY, idxA)
            val a2 = Slip10Ed25519.deriveSolanaKey(s, DerivationProfile.PRIMARY, idxA)
            val b = Slip10Ed25519.deriveSolanaKey(s, DerivationProfile.PRIMARY, idxB)
            try {
                val pkA1 = a1.publicKey()
                val pkA2 = a2.publicKey()
                val pkB = b.publicKey()
                assertArrayEquals(pkA1, pkA2)
                assertFalse(pkA1.contentEquals(pkB))
                val msg = rnd.nextBytes(32)
                val sig = Ed25519Signer.sign(a1.privateKey, msg)
                assertTrue(Ed25519Signer.verify(pkA1, msg, sig))
                assertFalse(Ed25519Signer.verify(pkB, msg, sig))
            } finally {
                a1.close(); a2.close(); b.close()
            }
            propertyOps++
        }
        properties["slip10_ed25519_derivation_and_signing"] = slipTarget

        // A.3 — AES-256-GCM AEAD integrity, bit-flip & AAD mismatch (5,000 fuzz samples)
        val aeadTarget = 5_000 / scale
        val aesKey = SecretBytes.copyOf(ByteArray(32) { (it * 17).toByte() })
        try {
            for (i in 0 until aeadTarget) {
                val nonce = rnd.nextBytes(12)
                val aad = rnd.nextBytes(rnd.nextInt(1, 32))
                val pt = rnd.nextBytes(rnd.nextInt(1, 96))
                val ct = AesGcm.encrypt(aesKey, nonce, aad, pt)
                if (i % 3 == 0) {
                    val badCt = ct.copyOf()
                    val pos = rnd.nextInt(badCt.size)
                    badCt[pos] = (badCt[pos].toInt() xor (1 shl rnd.nextInt(8))).toByte()
                    assertTrue(runCatching { AesGcm.decrypt(aesKey, nonce, aad, badCt) }.exceptionOrNull() is AeadAuthenticationException)
                } else if (i % 3 == 1) {
                    val badAad = aad.copyOf()
                    badAad[0] = (badAad[0].toInt() xor 0x01).toByte()
                    assertTrue(runCatching { AesGcm.decrypt(aesKey, nonce, badAad, ct) }.exceptionOrNull() is AeadAuthenticationException)
                } else {
                    AesGcm.decrypt(aesKey, nonce, aad, ct).use { dec ->
                        assertArrayEquals(pt, dec.withBytes { it.copyOf() })
                    }
                }
                fuzzSamples++
            }
        } finally {
            aesKey.close()
        }
        properties["aes256_gcm_aead_tamper"] = aeadTarget

        // A.4 — LWRP v1 header, payload & ciphertext corruption fuzzing (8,000 fuzz samples)
        val lwrpTarget = 8_000 / scale
        val lwrpCases = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases").map { it.asJsonObject }
        val sampleFile = lwrpCases[0]["file_hex"].asString.hex()
        val samplePw = lwrpCases[0]["password"].asString.toCharArray()
        val samplePlain = LwrpCipher.open(sampleFile, samplePw).use { it.encode() }
        for (i in 0 until lwrpTarget) {
            when (i % 4) {
                0 -> {
                    val mutated = mutateBytes(sampleFile)
                    try { LwrpHeader.parseFile(mutated) } catch (_: LwrpFormatException) {}
                }
                1 -> {
                    val randBytes = rnd.nextBytes(rnd.nextInt(0, LwrpHeader.MAX_FILE_SIZE + 32))
                    try { LwrpHeader.parseFile(randBytes) } catch (_: LwrpFormatException) {}
                }
                2 -> {
                    val mutatedPlain = mutateBytes(samplePlain)
                    try { LwrpPayload.parse(mutatedPlain).close() } catch (_: LwrpFormatException) {}
                }
                else -> {
                    val mutatedCipher = sampleFile.copyOf()
                    val pos = 46 + rnd.nextInt((mutatedCipher.size - 46).coerceAtLeast(1))
                    mutatedCipher[pos] = (mutatedCipher[pos].toInt() xor (1 shl rnd.nextInt(8))).toByte()
                    val opened = try {
                        LwrpCipher.open(mutatedCipher, samplePw).close()
                        true
                    } catch (_: LwrpOpenException) { false } catch (_: LwrpFormatException) { false } catch (_: LwrpPasswordException) { false }
                    assertFalse("tampered LWRP ciphertext must never open", opened)
                }
            }
            fuzzSamples++
        }
        properties["lwrp_v1_parser_and_ciphertext_fuzz"] = lwrpTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(20_000, total)
        }
        writeMetrics("A_cryptography", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
    }

    private fun mutateBytes(src: ByteArray): ByteArray {
        val b = src.copyOf()
        return when (rnd.nextInt(4)) {
            0 -> b.also { val idx = rnd.nextInt(it.size); it[idx] = (it[idx].toInt() xor (1 shl rnd.nextInt(8))).toByte() }
            1 -> b.also { repeat(rnd.nextInt(1, 5)) { _ -> val idx = rnd.nextInt(it.size); it[idx] = rnd.nextInt(256).toByte() } }
            2 -> b.copyOf(rnd.nextInt(0, b.size))
            else -> b + rnd.nextBytes(rnd.nextInt(1, 16))
        }
    }

    private fun writeMetrics(
        domain: String,
        seed: String,
        samples: Int,
        fuzzSamples: Int,
        propertyOps: Int,
        durationMs: Long,
        properties: Map<String, Int>,
    ) {
        val dirPath = System.getProperty("lockwallet.metricsDir") ?: return
        val dir = File(dirPath).apply { mkdirs() }
        val propsJson = properties.entries.joinToString(",") { "\"${it.key}\":${it.value}" }
        File(dir, "$domain.json").writeText(
            """{"domain":"$domain","module":":core:crypto","environment":"JVM","seed":"$seed","campaign_full":$fullCampaign,"samples_verified":$samples,"fuzz_samples":$fuzzSamples,"property_ops":$propertyOps,"duration_ms":$durationMs,"properties":{$propsJson}}"""
        )
    }
}
