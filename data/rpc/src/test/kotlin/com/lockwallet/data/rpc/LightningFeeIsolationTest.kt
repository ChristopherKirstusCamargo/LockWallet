package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.FeeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Architectural fee-isolation & real Solana Compute Budget tests for Envio Relâmpago:
 *  - Multipliers 2x, 3x, 4x, 5x scale the reference priority price (micro-lamports/CU) only,
 *    never the 5,000-lamport base signature fee.
 *  - Traditional Send (`budgetFor`) never inherits or changes due to Lightning multipliers.
 *  - Failing to query recent prioritization fees fails closed in `lightningBudgetFor`.
 */
class LightningFeeIsolationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val payer = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val dest = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val bh = "4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY"
    private lateinit var f: FakeRpc
    private lateinit var co: TxCoordinator

    @Before fun setUp() {
        f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { JsonOut.str(Cluster.DEVNET.genesisHash) }
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"$bh","lastValidBlockHeight":250}}""" }
        // E-57 / V-06 LVBI: prepare() now bounds the reported window against the real block height.
        f.on(FakeRpc.A, "getBlockHeight") { "100" }
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":450,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":100000},{"slot":2,"prioritizationFee":200000},{"slot":3,"prioritizationFee":300000},{"slot":4,"prioritizationFee":400000}]""" }
        val journal = TxJournal(tmp.newFile("j.json").also { it.delete() })
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), journal) { 1_000_000L }
    }

    @Test fun multipliers2xTo5xScalePriorityPriceWithoutAlteringBaseFeeOrTraditionalBudget() {
        val units = TxCoordinator.SOL_TRANSFER_UNITS // 600 CU
        val traditionalBefore = co.budgetFor(units, listOf(payer, dest))
        // Default tier Standard = median of non-zero fees [100k, 200k, 300k, 400k] -> idx 2 -> 300,000 micro-lamports/CU.
        assertEquals(300_000L, traditionalBefore.microLamportsPerUnit)
        assertEquals(FeeMath.LAMPORTS_PER_SIGNATURE + traditionalBefore.priorityLamports, traditionalBefore.totalFeeLamports)

        val l2 = co.lightningBudgetFor(units, listOf(payer, dest), LightningMultiplier.X2)
        val l3 = co.lightningBudgetFor(units, listOf(payer, dest), LightningMultiplier.X3)
        val l4 = co.lightningBudgetFor(units, listOf(payer, dest), LightningMultiplier.X4)
        val l5 = co.lightningBudgetFor(units, listOf(payer, dest), LightningMultiplier.X5)

        assertEquals(800_000L, l2.microLamportsPerUnit)
        assertEquals(1_200_000L, l3.microLamportsPerUnit)
        assertEquals(1_600_000L, l4.microLamportsPerUnit)
        assertEquals(2_000_000L, l5.microLamportsPerUnit)

        // Priority fee scales 2x..5x, while base signature fee stays strictly 5,000 lamports.
        assertEquals(l2.priorityLamports * 5 / 2, l5.priorityLamports)
        assertEquals(FeeMath.LAMPORTS_PER_SIGNATURE + l5.priorityLamports, l5.totalFeeLamports)

        // Traditional Send budget remains completely unchanged after computing 2x..5x Lightning budgets.
        val traditionalAfter = co.budgetFor(units, listOf(payer, dest))
        assertEquals(traditionalBefore, traditionalAfter)
    }

    @Test fun builtTransactionsCarryDistinctComputeUnitPriceInstructions() {
        val units = TxCoordinator.SOL_TRANSFER_UNITS
        val tradBudget = co.budgetFor(units, listOf(payer, dest))
        val lightBudget = co.lightningBudgetFor(units, listOf(payer, dest), LightningMultiplier.X5)

        val tradTx = co.prepare(
            TxIntent(TxKind.SEND_SOL, payer, "trad", dest.toBase58(), 100_000L, 9, null, listOf(SystemIx.transfer(payer, dest, 100_000L)), autoBudget = true, budget = tradBudget)
        )
        val lightTx = co.prepare(
            TxIntent(TxKind.SEND_SOL, payer, "light", dest.toBase58(), 100_000L, 9, null, listOf(SystemIx.transfer(payer, dest, 100_000L)), autoBudget = true, budget = lightBudget)
        )

        val tradPrice = tradTx.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports
        val lightPrice = lightTx.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports
        assertEquals(300_000L, tradPrice) // Standard tier (median)
        assertEquals(2_000_000L, lightPrice)
        assertTrue(tradTx.signable && lightTx.signable)
    }

    @Test fun lightningBudgetClampsWithinMaxOwnAnalyzerPriorityCeiling() {
        // Extreme network fee report: 50,000,000 micro-lamports/CU -> reference capped at PRICE_CAP (2,000,000),
        // then 5x = 10,000,000, clamped so priority <= MAX_LIGHTNING_PRIORITY (5,000,000 lamports = 0.005 SOL).
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":50000000}]""" }
        val budget = co.lightningBudgetFor(100_000L, listOf(payer, dest), LightningMultiplier.X5)
        assertTrue(budget.priorityLamports <= TxCoordinator.MAX_LIGHTNING_PRIORITY)
        assertTrue(budget.priorityLamports <= TransactionAnalyzer.MAX_PRIORITY_LAMPORTS)
    }

    @Test fun lightningBudgetFailsClosedWhenPriorityFeeRpcUnavailable() {
        f.handlers[FakeRpc.A]?.remove("getRecentPrioritizationFees")
        try {
            co.lightningBudgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, dest), LightningMultiplier.X3)
            fail("lightningBudgetFor must fail closed when getRecentPrioritizationFees fails")
        } catch (_: RpcException) {
            // Expected fail-closed behavior.
        }
    }
}
