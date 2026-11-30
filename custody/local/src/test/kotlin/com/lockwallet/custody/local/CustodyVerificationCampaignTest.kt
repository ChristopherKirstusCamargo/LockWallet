package com.lockwallet.custody.local

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.ComputeBudgetIx
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.custody.local.bio.BioGate
import com.lockwallet.custody.local.bio.BioVault
import com.lockwallet.custody.local.envelope.EnvelopeFormatException
import com.lockwallet.custody.local.envelope.LocalEnvelope
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.AttemptGate
import com.lockwallet.custody.local.pin.PinAttemptLimiter
import com.lockwallet.custody.local.storage.AtomicFiles
import com.lockwallet.custody.local.storage.RegistryFormatException
import com.lockwallet.custody.local.storage.WalletRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Verification Campaign — Area B: Custody & Authentication (target: 20,000 verified samples
 * when `-Dlockwallet.campaign=true`). Covers LWLE envelope canonical parsing, PinAttemptLimiter
 * adversarial brute-force/rollback/corruption sequences, BioVault HMAC/window tamper,
 * WalletRegistry fuzzing, and scoped Lightning signing invariants.
 */
class CustodyVerificationCampaignTest {
    /**
     * Explicit test-only deterministic byte source isolated from production cryptography (§3.7).
     * Avoids `SecureRandom(byte[])` constructor seeding (whose behavior varies by JCA provider and triggers SAST).
     */
    private class DeterministicTestRandom(seed: Long) : SecureRandom() {
        private val prng = Random(seed)
        override fun nextBytes(bytes: ByteArray) {
            val generated = prng.nextBytes(bytes.size)
            generated.copyInto(bytes)
        }
    }

    @get:Rule val tmp = TemporaryFolder()
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xB20C42"
    private val rnd = Random(0xB20C42L)
    private val hmacKey = ByteArray(32) { (it * 7 + 3).toByte() }

    private fun mac(data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hmacKey, "HmacSHA256")) }.doFinal(data)

    @Test fun executeCustodyCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // B.1 — LWLE v1 envelope parser strictness & canonical fuzzing (6,000 samples)
        val envTarget = 6_000 / scale
        val validEnvs = Fixtures.json("lwle-v1.json").getAsJsonArray("positive").map { it.asJsonObject["envelope_hex"].asString.hex() }
        for (i in 0 until envTarget) {
            val input = if (i % 2 == 0) mutateBytes(validEnvs[i % validEnvs.size]) else rnd.nextBytes(rnd.nextInt(0, 600))
            try {
                val env = LocalEnvelope.parse(input)
                assertArrayEquals(input, env.encode())
            } catch (_: EnvelopeFormatException) {
            }
            fuzzSamples++
        }
        properties["lwle_envelope_canonical_fuzz"] = envTarget

        // B.2 — PinAttemptLimiter stateful attack sequences (6,000 ops across 60 seeds x 100 steps)
        val pinTarget = 6_000 / scale
        val seedsCount = (60 / scale).coerceAtLeast(1)
        val stepsPerSeed = pinTarget / seedsCount
        for (s in 0 until seedsCount) {
            val r = Random(0xB20C42L + s * 131L)
            val clock = FakeClock(1_000_000L, 1)
            val dir = tmp.newFolder("pin-$s")
            val a = File(dir, "a.bin")
            val b = File(dir, "a.mirror")
            fun limiter() = PinAttemptLimiter(a, b, clock, AtomicFiles(), { true }, ::mac)
            PinAttemptLimiter(a, b, clock, AtomicFiles(), { false }, ::mac).recordSuccess()
            var realElapsed = 0L
            var granted = 0
            var lastGrantReal = 0L
            val snapshots = ArrayList<Pair<ByteArray?, ByteArray?>>()
            repeat(stepsPerSeed) {
                when (r.nextInt(10)) {
                    0, 1, 2, 3 -> {
                        val g = limiter().gate()
                        if (g is AttemptGate.Allowed) {
                            if (granted >= PinAttemptLimiter.FREE_ATTEMPTS) {
                                val need = PinAttemptLimiter.lockoutFor(granted)
                                assertTrue(realElapsed - lastGrantReal >= need)
                            }
                            granted++; lastGrantReal = realElapsed
                        } else {
                            assertTrue((g as AttemptGate.LockedOut).remainingMs in 1..PinAttemptLimiter.MAX_LOCK)
                        }
                    }
                    4 -> { val d = r.nextInt(28) * PinAttemptLimiter.HOUR / 4; clock.elapsed += d; realElapsed += d }
                    5 -> { clock.boot++; clock.elapsed = 1_000L + r.nextInt(50_000); realElapsed += 15_000L }
                    6 -> { clock.elapsed = (clock.elapsed - r.nextInt(3_600_000)).coerceAtLeast(0L) }
                    7 -> if (r.nextBoolean()) a.delete() else b.delete()
                    8 -> {
                        val f = if (r.nextBoolean()) a else b
                        if (f.exists() && f.length() > 0) {
                            val bytes = f.readBytes()
                            bytes[r.nextInt(bytes.size)] = (bytes[r.nextInt(bytes.size)].toInt() xor 0x55).toByte()
                            f.writeBytes(bytes)
                        }
                    }
                    else -> {
                        snapshots += (if (a.exists()) a.readBytes() else null) to (if (b.exists()) b.readBytes() else null)
                        if (snapshots.size > 1 && r.nextBoolean()) snapshots[r.nextInt(snapshots.size)].first?.let { a.writeBytes(it) }
                    }
                }
                propertyOps++
            }
        }
        val pinActual = seedsCount * stepsPerSeed
        properties["pin_limiter_adversarial_sequences"] = pinActual

        // B.3 — BioVault state HMAC tamper & reboot/rollback checks (4,000 samples)
        val bioTarget = 4_000 / scale
        val bioDir = tmp.newFolder("bio-camp")
        val bioKeys = FakeBioKeyStore()
        val bioClock = FakeClock(500_000L, 4)
        val bioVault = BioVault(bioDir, bioKeys, bioClock, AtomicFiles(), DeterministicTestRandom(0xB10FA017L))
        bioVault.enable()
        val goodBioState = File(bioDir, "state.lwbs").readBytes()
        for (i in 0 until bioTarget) {
            when (i % 3) {
                0 -> {
                    val bad = mutateBytes(goodBioState)
                    File(bioDir, "state.lwbs").writeBytes(bad)
                    if (!bad.contentEquals(goodBioState)) {
                        assertFalse(bioVault.gate(0, 0L) == BioGate.READY)
                    }
                }
                1 -> {
                    File(bioDir, "state.lwbs").writeBytes(goodBioState)
                    bioClock.boot = -1
                    assertEquals(BioGate.PIN_AFTER_RESTART, bioVault.gate(0, 0L))
                    bioClock.boot = 4
                }
                else -> {
                    File(bioDir, "state.lwbs").writeBytes(goodBioState)
                    val blocked = runCatching { bioVault.setWindow(72, viaPin = false) }.isFailure
                    assertTrue(blocked)
                }
            }
            if (i % 3 == 0) fuzzSamples++ else propertyOps++
        }
        properties["biovault_hmac_and_policy_tamper"] = bioTarget

        // B.4 — WalletRegistry fuzzing & Scoped Lightning signing invariants (4,000 samples)
        val regAndLightTarget = 4_000 / scale
        val regTarget = regAndLightTarget / 2
        val lightTarget = regAndLightTarget - regTarget
        for (i in 0 until regTarget) {
            val b = rnd.nextBytes(rnd.nextInt(0, 350))
            try { WalletRegistry.decode(b) } catch (_: RegistryFormatException) {}
            try { WalletRegistry.decode(("LWREG 1\n" + String(b, Charsets.ISO_8859_1)).toByteArray()) } catch (_: RegistryFormatException) {}
            fuzzSamples++
        }
        val kek = FakeKekStore()
        val lProvider = LocalSecureProvider(tmp.newFolder("l-custody"), kek, FakeClock(), bioKeys = FakeBioKeyStore())
        val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString
        val wallet = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = lProvider.beginNewVault(AuthMode.PIN_AND_BIOMETRIC)
            kek.biometricsPresented = 1
            lProvider.seal(t, m, m.discover(1)[0], "Principal", newPin = "839174".toCharArray(), enableBiometric = true)
        }
        val trusted = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
        val other = SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
        val ut = lProvider.beginUnlock(wallet.id).also { kek.biometricsPresented = 1 }
        val session = (lProvider.completeUnlock(ut, "839174".toCharArray()) as UnlockResult.Success).session
        try {
            for (i in 0 until lightTarget) {
                val bh = Blockhash(rnd.nextBytes(32))
                val amount = if (i % 2 == 0) 1L + (rnd.nextLong() and Long.MAX_VALUE) % 500_000_000L else 500_000_001L + rnd.nextInt(1_000_000)
                val destKey = if (i % 3 == 0) other else trusted
                val msg = LegacyMessage.compile(
                    wallet.address,
                    bh,
                    listOf(ComputeBudgetIx.setUnitLimit(1500), ComputeBudgetIx.setUnitPrice(20_000), SystemIx.transfer(wallet.address, destKey, amount)),
                ).serialize()
                val hash = TransactionAnalyzer.analyze(msg, wallet.address).messageHash
                val shouldSucceed = (destKey == trusted) && (amount <= 500_000_000L)
                val res = runCatching { session.signLightningApproved(msg, hash, trusted, maxLamports = 500_000_000L) }
                if (shouldSucceed) {
                    assertTrue(res.isSuccess)
                    assertEquals(64, res.getOrThrow().size)
                } else {
                    assertTrue(res.exceptionOrNull() is CustodyException)
                }
                propertyOps++
            }
        } finally {
            session.close()
        }
        properties["registry_fuzz_and_lightning_signing_invariants"] = regAndLightTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(20_000, total)
        }
        writeMetrics("B_custody_auth", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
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
            """{"domain":"$domain","module":":custody:local","environment":"Robolectric","seed":"$seed","campaign_full":$fullCampaign,"samples_verified":$samples,"fuzz_samples":$fuzzSamples,"property_ops":$propertyOps,"duration_ms":$durationMs,"properties":{$propsJson}}"""
        )
    }
}
