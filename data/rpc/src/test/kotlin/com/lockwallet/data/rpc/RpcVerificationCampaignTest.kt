package com.lockwallet.data.rpc

import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.TransactionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * Verification Campaign — Area D: RPC Communication (target: 14,000 verified samples when
 * `-Dlockwallet.campaign=true`). Covers hostile JSON-RPC envelopes, mismatched IDs, conflicting
 * dual-RPC evidence, blockhash validity, numeric overflow/negative bounds, manipulated simulations,
 * and Lightning vs Traditional fee isolation.
 */
class RpcVerificationCampaignTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xD40C44"
    private val rnd = Random(0xD40C44L)
    private val payer = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val bob = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")

    @Test fun executeRpcCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // D.1 — Hostile JSON-RPC parsing, wrong IDs & malformed envelopes (6,000 samples)
        val jsonTarget = 6_000 / scale
        val hostilePayloads = listOf(
            "null", "true", "-1", "1e400", "18446744073709551616", "-9223372036854775809",
            "\"bad\"", "[]", "{}", "{\"value\":-5}", "{\"context\":{\"slot\":1},\"value\":\"bad\"}",
            "[{\"slot\":-1,\"prioritizationFee\":-7}]", "{\"value\":{\"blockhash\":\"0OIl\",\"lastValidBlockHeight\":1}}",
            "{\"value\":{\"blockhash\":\"${"1".repeat(44)}\",\"lastValidBlockHeight\":-1}}",
        )
        for (i in 0 until jsonTarget) {
            val c = RpcClient("https://hostile.example") { _, body, _ ->
                val rid = Regex("\"id\":(\\d+)").find(body)!!.groupValues[1]
                when (i % 4) {
                    0 -> """{"jsonrpc":"2.0","id":${rid.toLong() + 1},"result":5}""" // wrong JSON-RPC ID
                    1 -> hostilePayloads[rnd.nextInt(hostilePayloads.size)].let { """{"jsonrpc":"2.0","id":$rid,"result":$it}""" }
                    2 -> String(rnd.nextBytes(rnd.nextInt(0, 256)), Charsets.ISO_8859_1) // raw garbage
                    else -> """{"jsonrpc":"2.0","id":$rid,"error":{"code":-32005,"message":"limit"}}"""
                }
            }
            val res = runCatching {
                when (i % 5) {
                    0 -> c.getBalance(payer)
                    1 -> c.getLatestBlockhash()
                    2 -> c.getFeeForMessage(ByteArray(32))
                    3 -> c.getRecentPrioritizationFees(listOf(payer))
                    else -> c.getBlockHeight()
                }
            }
            if (res.isFailure) {
                assertTrue("only RpcException allowed, got ${res.exceptionOrNull()}", res.exceptionOrNull() is RpcException)
            }
            fuzzSamples++
        }
        properties["hostile_json_rpc_and_id_mismatch"] = jsonTarget

        // D.2 — Dual-RPC conflicting evidence & anti-double-spend reconciliation (4,000 ops)
        val dualTarget = 4_000 / scale
        for (i in 0 until dualTarget) {
            val f = FakeRpc()
            val sig = ByteArray(64) { ((i + 1) % 250).toByte() }
            val sigB58 = Base58.encode(sig)
            f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
            f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
            f.on(FakeRpc.A, "getSignatureStatuses") { """{"context":{"slot":1},"value":[{"slot":5,"confirmations":null,"err":null,"confirmationStatus":"finalized"}]}""" }
            // Secondary lies or disagrees (null or failed or different slot)
            val bResp = when (i % 3) {
                0 -> "null"
                1 -> """{"slot":5,"confirmations":null,"err":{"InstructionError":[0,"Custom"]},"confirmationStatus":"finalized"}"""
                else -> """{"slot":9,"confirmations":null,"err":null,"confirmationStatus":"finalized"}"""
            }
            f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[$bResp]}""" }
            f.on(FakeRpc.A, "getBlockHeight") { "100" }
            f.on(FakeRpc.B, "getBlockHeight") { "100" }

            val co = TxCoordinator(
                NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f),
                TxJournal(tmp.newFile("j-$i.json").also { it.delete() }),
            ) { 1_000_000L }
            val rec = TxRecord(
                sigB58, Cluster.DEVNET, payer.toBase58(), TxKind.SEND_SOL, "test", bob.toBase58(),
                1000L, 9, null, null, 250L, 5000L, TransactionState.SUBMITTED, 1L, 1L, 1L, 1, null,
            )
            val out = co.reconcile(rec)
            assertFalse("disagreeing secondary must never verify terminal state", out.statusVerified)
            assertEquals(TransactionState.SUBMITTED, out.state)
            propertyOps++
        }
        properties["dual_rpc_conflict_fail_closed"] = dualTarget

        // D.3 — Manipulated simulation & Lightning vs Traditional fee isolation (4,000 ops)
        val simAndFeeTarget = 4_000 / scale
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY","lastValidBlockHeight":250}}""" }
        // E-57 (V-06 LVBI): prepare() bounds the reported window by the real block height, so the fake
        // endpoints must serve getBlockHeight (same shape LightningFeeIsolationTest uses).
        f.on(FakeRpc.A, "getBlockHeight") { "100" }
        f.on(FakeRpc.B, "getBlockHeight") { "100" }
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        val co = TxCoordinator(
            NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f),
            TxJournal(tmp.newFile("j-fee.json").also { it.delete() }),
        ) { 1_000_000L }

        for (i in 0 until simAndFeeTarget) {
            val baseFee = 20_000L + (rnd.nextLong() and Long.MAX_VALUE) % 1_500_000L
            f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":$baseFee}]""" }
            val mult = LightningMultiplier.entries[i % LightningMultiplier.entries.size]
            val trad = co.budgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, bob))
            val light = co.lightningBudgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, bob), mult)
            assertEquals(baseFee, trad.microLamportsPerUnit)
            assertEquals(baseFee * mult.factor, light.microLamportsPerUnit)
            assertTrue(light.priorityLamports <= TxCoordinator.MAX_LIGHTNING_PRIORITY)

            if (i % 4 == 0) {
                f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":"InsufficientFundsForFee","logs":[],"unitsConsumed":0,"accounts":null}}""" }
                val prep = co.prepare(TxIntent(TxKind.SEND_SOL, payer, "t", bob.toBase58(), 1000L, 9, null, listOf(SystemIx.transfer(payer, bob, 1000L)), autoBudget = true, budget = trad))
                assertFalse(prep.signable)
                assertTrue(PrepBlocker.SIMULATION_FAILED in prep.blockers)
            } else {
                f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":450,"accounts":null}}""" }
                val prep = co.prepare(TxIntent(TxKind.SEND_SOL, payer, "t", bob.toBase58(), 1000L, 9, null, listOf(SystemIx.transfer(payer, bob, 1000L)), autoBudget = true, budget = light))
                assertTrue(prep.signable)
                assertEquals(light.microLamportsPerUnit, prep.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports)
            }
            propertyOps++
        }
        properties["simulation_and_fee_isolation"] = simAndFeeTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(14_000, total)
        }
        writeMetrics("D_rpc_communication", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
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
            """{"domain":"$domain","module":":data:rpc","environment":"JVM","seed":"$seed","campaign_full":$fullCampaign,"samples_verified":$samples,"fuzz_samples":$fuzzSamples,"property_ops":$propertyOps,"duration_ms":$durationMs,"properties":{$propsJson}}"""
        )
    }
}
