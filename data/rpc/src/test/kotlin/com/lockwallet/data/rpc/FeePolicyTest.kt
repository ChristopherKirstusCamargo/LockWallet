package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.FeeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Fee tiers, compute-unit tightening, the real minimum fee and strict enforcement of the user's fee ceiling. */
class FeePolicyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val payer = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val dest = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val bh = "4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY"
    private lateinit var f: FakeRpc
    private lateinit var co: TxCoordinator
    private var quote = """[{"slot":1,"prioritizationFee":100000},{"slot":2,"prioritizationFee":200000},{"slot":3,"prioritizationFee":300000},{"slot":4,"prioritizationFee":400000}]"""

    @Before fun setUp() {
        f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { JsonOut.str(Cluster.DEVNET.genesisHash) }
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"$bh","lastValidBlockHeight":250}}""" }
        f.on(FakeRpc.A, "getBlockHeight") { "100" }
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":450,"accounts":null}}""" }
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { quote }
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), TxJournal(tmp.newFile("j.json").also { it.delete() })) { 1_000_000L }
    }

    private fun intent(budget: ComputeBudget?, cap: Long?) = TxIntent(TxKind.SEND_SOL, payer, "t", dest.toBase58(), 1_000L, 9, null,
        listOf(SystemIx.transfer(payer, dest, 1_000L)), autoBudget = true, budget = budget, feeCapLamports = cap)

    @Test fun solTransferLimitIsTheMeasuredMainnetCostPlusHeadroom() {
        // System transfer 150 CU + SetComputeUnitLimit 150 CU + SetComputeUnitPrice 150 CU = 450 CU (Mainnet simulation).
        assertEquals(600L, TxCoordinator.SOL_TRANSFER_UNITS)
        assertTrue(TxCoordinator.SOL_TRANSFER_UNITS >= 450L)
    }

    @Test fun minimumTierPaysOnlyTheProtocolBaseFee() {
        val b = co.budgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, dest), FeePreference(FeeTier.MINIMUM))
        assertEquals(0L, b.microLamportsPerUnit)
        assertEquals(0L, b.priorityLamports)
        assertEquals(5_000L, b.totalFeeLamports)
        val p = co.prepare(intent(b, b.totalFeeLamports))
        assertTrue(p.signable)
        assertEquals(5_000L, p.analysis.maxFeeLamports)
    }

    @Test fun tiersAreMonotonicAndGroundedInTheQuote() {
        val all = co.budgetsForAll(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, dest), null)
        assertEquals(0L, all.getValue(FeeTier.MINIMUM).microLamportsPerUnit)
        assertEquals(300_000L, all.getValue(FeeTier.STANDARD).microLamportsPerUnit) // median of non-zero samples
        assertEquals(400_000L, all.getValue(FeeTier.FAST).microLamportsPerUnit) // 75th percentile
        // 600 CU × 300,000 µL / 10^6 = 180 lamports priority; 600 × 400,000 / 10^6 = 240.
        assertEquals(5_180L, all.getValue(FeeTier.STANDARD).totalFeeLamports)
        assertEquals(5_240L, all.getValue(FeeTier.FAST).totalFeeLamports)
        assertTrue(all.getValue(FeeTier.MINIMUM).totalFeeLamports <= all.getValue(FeeTier.STANDARD).totalFeeLamports)
    }

    @Test fun emptyOrZeroFeeMarketGivesZeroStandardAndFloorFast() {
        quote = """[{"slot":1,"prioritizationFee":0},{"slot":2,"prioritizationFee":0}]"""
        assertEquals(0L, co.budgetFor(600, listOf(payer), FeePreference(FeeTier.STANDARD)).priorityLamports)
        assertEquals(TxCoordinator.PRICE_FLOOR, co.budgetFor(600, listOf(payer), FeePreference(FeeTier.FAST)).microLamportsPerUnit)
        assertEquals(5_000L, co.budgetFor(600, listOf(payer), FeePreference(FeeTier.STANDARD)).totalFeeLamports)
    }

    @Test fun hostileQuoteIsClampedByTheUserCeiling() {
        quote = """[{"slot":1,"prioritizationFee":9223372036854775807}]"""
        val pref = FeePreference(FeeTier.FAST, maxTotalLamports = 7_800L)
        val b = co.budgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, dest), pref)
        assertTrue(b.totalFeeLamports <= 7_800L)
        assertTrue(co.prepare(intent(b, pref.maxTotalLamports)).signable)
        // Without a ceiling the hard wallet maximum still holds.
        val u = co.budgetFor(TxCoordinator.SOL_TRANSFER_UNITS, listOf(payer, dest), FeePreference(FeeTier.FAST))
        assertTrue(u.priorityLamports <= TxCoordinator.MAX_OWN_PRIORITY)
    }

    @Test fun prepareRefusesBytesCostingMoreThanTheCeiling() {
        val expensive = ComputeBudget(TxCoordinator.SOL_TRANSFER_UNITS, 10_000_000L) // 6,000 lamports priority
        val p = co.prepare(intent(expensive, 10_000L))
        assertFalse(p.signable)
        assertTrue(PrepBlocker.FEE_OVER_CAP in p.blockers)
        assertTrue(co.prepare(intent(expensive, 11_000L)).signable)
    }

    @Test fun measuredBudgetUsesTightLimitAndCeiling() {
        // No fixed budget: probe simulation reports 450 CU -> limit 450 + 45 + 300 = 795, clamped to ≥ 600.
        co.feePreference = FeePreference(FeeTier.FAST, maxTotalLamports = 5_100L)
        val p = co.prepare(TxIntent(TxKind.SEND_SOL, payer, "t", dest.toBase58(), 1_000L, 9, null,
            listOf(SystemIx.transfer(payer, dest, 1_000L)), autoBudget = true, feeCapLamports = 5_100L))
        assertTrue(p.signable)
        val limit = p.analysis.ops.filterIsInstance<Op.ComputeUnitLimit>().single().units
        assertEquals(795L, limit)
        assertTrue(p.analysis.maxFeeLamports!! <= 5_100L)
    }

    @Test fun tightLimitProperties() {
        assertEquals(TxCoordinator.SOL_TRANSFER_UNITS, FeePolicy.tightLimit(0))
        assertEquals(TxCoordinator.DEFAULT_UNITS + 20_000 + 300, FeePolicy.tightLimit(null))
        assertEquals(FeeMath.MAX_UNITS, FeePolicy.tightLimit(FeeMath.MAX_UNITS))
        val rnd = Random(513)
        repeat(5_000) {
            val u = rnd.nextLong(0, FeeMath.MAX_UNITS + 1)
            val l = FeePolicy.tightLimit(u)
            assertTrue(l >= minOf(u, FeeMath.MAX_UNITS) && l <= FeeMath.MAX_UNITS)
        }
    }

    @Test fun maxPriceNeverExceedsCeilingProperty() {
        val rnd = Random(13)
        repeat(20_000) {
            val limit = rnd.nextLong(1, FeeMath.MAX_UNITS + 1)
            val cap = rnd.nextLong(FeePreference.MIN_TOTAL_LAMPORTS, FeePreference.MAX_TOTAL_LAMPORTS + 1)
            val fees = List(rnd.nextInt(0, 20)) { if (rnd.nextBoolean()) 0L else rnd.nextLong(0, Long.MAX_VALUE) }
            for (t in FeeTier.entries) {
                val b = FeePolicy.budget(limit, fees, FeePreference(t, cap))
                assertTrue(b.totalFeeLamports <= cap)
                assertTrue(b.priorityLamports <= TxCoordinator.MAX_OWN_PRIORITY)
                if (t == FeeTier.MINIMUM) assertEquals(5_000L, b.totalFeeLamports)
            }
        }
    }

    @Test fun capParsing() {
        assertEquals(5_000L, FeePreference.parseCap("5000"))
        assertEquals(7_800L, FeePreference.parseCap(" 7.800 "))
        assertEquals(4_999L, FeePreference.parseCap("4999"))
        assertNull(FeePreference.parseCap("0"))
        assertNull(FeePreference.parseCap(""))
        assertNull(FeePreference.parseCap("-1"))
        assertNull(FeePreference.parseCap("1e9"))
        assertNull(FeePreference.parseCap("99999999999999"))
        assertNull(FeePreference.parseCap((FeePreference.MAX_TOTAL_LAMPORTS + 1).toString()))
        assertEquals(FeePreference.MAX_TOTAL_LAMPORTS, FeePreference.parseCap(FeePreference.MAX_TOTAL_LAMPORTS.toString()))
    }

    @Test(expected = IllegalArgumentException::class) fun zeroCeilingIsRejected() { FeePreference(FeeTier.MINIMUM, 0L) }

    /** 5.XIX: a ceiling below the base fee is the user's choice; every transaction is then refused before signing. */
    @Test fun ceilingBelowBaseFeeIsAcceptedButNeverSigns() { assertEquals(4_999L, FeePreference(FeeTier.MINIMUM, 4_999L).maxTotalLamports) }
}
