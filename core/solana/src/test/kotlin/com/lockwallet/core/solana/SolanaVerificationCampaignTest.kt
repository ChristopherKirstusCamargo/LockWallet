package com.lockwallet.core.solana

import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.ComputeBudgetIx
import com.lockwallet.core.solana.ix.StakeIx
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.state.StakeState
import com.lockwallet.core.solana.state.TokenState
import com.lockwallet.core.solana.tx.AccountMeta
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.FeeMath
import com.lockwallet.core.solana.tx.Instruction
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.core.solana.tx.TransactionStateMachine
import com.lockwallet.core.solana.tx.UnsupportedFormatException
import com.lockwallet.core.solana.tx.V1MessageFee
import com.lockwallet.core.solana.tx.WireTransaction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Verification Campaign — Area C: Solana & Transaction Integrity (target: 22,000 verified samples
 * when `-Dlockwallet.campaign=true`). Verifies canonical serialization, approval-hash binding,
 * mutated-byte refusal, SPL/Token-2022/Stake parsers, ComputeBudget/FeeMath/V1MessageFee, and
 * transaction state-machine transition invariants.
 */
class SolanaVerificationCampaignTest {
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xC30C43"
    private val rnd = Random(0xC30C43L)
    private val me = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val dest = SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
    private val mint = SolanaPublicKey.fromBase58("So11111111111111111111111111111111111111112")

    @Test fun executeSolanaCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // C.1 — Base58 & SolanaPublicKey canonical round-trip & malformed rejection (4,000 samples)
        val b58Target = 4_000 / scale
        for (i in 0 until b58Target) {
            if (i % 2 == 0) {
                val raw = rnd.nextBytes(32)
                val pk = SolanaPublicKey.of(raw)
                val enc = pk.toBase58()
                val back = SolanaPublicKey.fromBase58(enc)
                assertEquals(pk, back)
                assertArrayEquals(raw, Base58.decodeOrNull(enc))
            } else {
                val bad = String(rnd.nextBytes(rnd.nextInt(0, 64)), Charsets.ISO_8859_1)
                val k = SolanaPublicKey.fromBase58OrNull(bad)
                if (k != null) assertEquals(32, k.toByteArray().size)
            }
            fuzzSamples++
        }
        properties["base58_and_pubkey_canonical"] = b58Target

        // C.2 — LegacyMessage compile/parse canonical round-trip & random byte fuzzing (5,000 samples)
        val msgTarget = 5_000 / scale
        for (i in 0 until msgTarget) {
            if (i % 3 == 0) {
                val n = rnd.nextInt(1, 5)
                val bh = Blockhash(rnd.nextBytes(32))
                val ixs = List(n) {
                    val accts = List(rnd.nextInt(1, 4)) { idx ->
                        AccountMeta(if (idx == 0) me else SolanaPublicKey.of(rnd.nextBytes(32)), idx == 0, rnd.nextBoolean())
                    }
                    Instruction(SolanaPublicKey.of(rnd.nextBytes(32)), accts, rnd.nextBytes(rnd.nextInt(1, 40)))
                }
                val compiled = runCatching { LegacyMessage.compile(me, bh, ixs).serialize() }.getOrNull()
                if (compiled != null && compiled.size <= LegacyMessage.MAX_TX_SIZE) {
                    assertArrayEquals(compiled, LegacyMessage.parse(compiled).serialize())
                }
            } else {
                val raw = rnd.nextBytes(rnd.nextInt(0, 1400))
                try {
                    val parsed = LegacyMessage.parse(raw)
                    assertArrayEquals(raw, parsed.serialize())
                } catch (_: MalformedException) {
                } catch (_: UnsupportedFormatException) {
                }
                try { WireTransaction.split(raw) } catch (_: MalformedException) {} catch (_: UnsupportedFormatException) {}
            }
            fuzzSamples++
        }
        properties["legacy_message_canonical_roundtrip"] = msgTarget

        // C.3 — TransactionAnalyzer approval-hash divergence & mutated-message firewall (6,000 samples)
        val analyzerTarget = 6_000 / scale
        for (i in 0 until analyzerTarget) {
            val lamports = 1L + (rnd.nextLong() and Long.MAX_VALUE) % 100_000_000_000L
            val limit = 1_500L + rnd.nextInt(200_000)
            val price = rnd.nextInt(10_000).toLong()
            val bh = Blockhash(rnd.nextBytes(32))
            val baseMsg = LegacyMessage.compile(
                me, bh, listOf(ComputeBudgetIx.setUnitLimit(limit), ComputeBudgetIx.setUnitPrice(price), SystemIx.transfer(me, dest, lamports))
            ).serialize()
            val baseAnalysis = TransactionAnalyzer.analyze(baseMsg, me)
            assertTrue(baseAnalysis.signable)

            val mutated = mutateBytes(baseMsg)
            if (!mutated.contentEquals(baseMsg)) {
                val mAnalysis = TransactionAnalyzer.analyze(mutated, me)
                assertFalse("mutated message must never preserve approval hash", mAnalysis.messageHash.contentEquals(baseAnalysis.messageHash))
                if (mAnalysis.signable) {
                    val p = mAnalysis.message!!
                    assertArrayEquals(mutated, p.serialize())
                    assertEquals(me, p.feePayer)
                    assertEquals(1, p.numRequiredSignatures)
                    assertTrue((mAnalysis.maxFeeLamports ?: Long.MAX_VALUE) <= FeeMath.LAMPORTS_PER_SIGNATURE + TransactionAnalyzer.MAX_PRIORITY_LAMPORTS)
                }
            }
            propertyOps++
        }
        properties["analyzer_hash_divergence_and_firewall"] = analyzerTarget

        // C.4 — SPL/Token-2022/Stake parsers, ComputeBudget/FeeMath/V1MessageFee & StateMachine (7,000 samples)
        val parserTarget = 7_000 / scale
        val acctImg = ByteArray(165).also { me.toByteArray().copyInto(it, 32); mint.toByteArray().copyInto(it, 0); it[108] = 1 }
        val mintImg = ByteArray(82).also { it[44] = 6; it[45] = 1 }
        val stakeImg = ByteArray(200).also { it[0] = 2 }
        val allStates = TransactionState.entries
        for (i in 0 until parserTarget) {
            when (i % 5) {
                0 -> {
                    val mut = mutateBytes(acctImg) + rnd.nextBytes(rnd.nextInt(0, 64))
                    try { TokenState.parseAccount(if (i % 2 == 0) ProgramIds.SPL_TOKEN_LEGACY else ProgramIds.TOKEN_2022, mut) } catch (_: MalformedException) {}
                }
                1 -> {
                    val mut = mutateBytes(mintImg) + rnd.nextBytes(rnd.nextInt(0, 96))
                    try { TokenState.parseMint(ProgramIds.TOKEN_2022, mut) } catch (_: MalformedException) {}
                }
                2 -> {
                    try { StakeState.parse(mutateBytes(stakeImg)) } catch (_: MalformedException) {}
                }
                3 -> {
                    val units = 1L + rnd.nextInt(FeeMath.MAX_UNITS.toInt())
                    val price = (rnd.nextLong() and Long.MAX_VALUE) % 10_000_000L
                    val p = FeeMath.priority(units, price)
                    assertTrue(p >= 0L)
                    // V1 message fuzzing never crashes
                    val v1 = byteArrayOf(0x81.toByte()) + rnd.nextBytes(rnd.nextInt(1, 200))
                    V1MessageFee.maxFeeLamports(v1)
                }
                else -> {
                    val from = allStates[rnd.nextInt(allStates.size)]
                    val to = allStates[rnd.nextInt(allStates.size)]
                    if (from.terminal) assertFalse(TransactionStateMachine.canTransition(from, to))
                    if (to == TransactionState.EXPIRED && TransactionStateMachine.canTransition(from, to)) {
                        assertTrue(runCatching { TransactionStateMachine.transition(from, to, null) }.isFailure)
                    }
                }
            }
            if (i % 5 < 3) fuzzSamples++ else propertyOps++
        }
        properties["parsers_feemath_v1_statemachine"] = parserTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(22_000, total)
        }
        writeMetrics("C_solana_tx_integrity", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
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
            """{"domain":"$domain","module":":core:solana","environment":"JVM","seed":"$seed","campaign_full":$fullCampaign,"samples_verified":$samples,"fuzz_samples":$fuzzSamples,"property_ops":$propertyOps,"duration_ms":$durationMs,"properties":{$propsJson}}"""
        )
    }
}
