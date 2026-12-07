package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.FeeMath
import com.lockwallet.core.solana.tx.Instruction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * TST3 — regression tests for the LockWallet v5.13.0 remediation (lot "limites/SOL/SPL/destinatários/RPC").
 *
 * Scope of this file: the single-source RPC trust findings.
 *  - M-17: `ChainReader.balance` / `account` accept a well-formed lie from the primary and never consult
 *    the secondary; `balanceVerified` / `accountVerified` degrade to a single RPC with only a warning.
 *  - M-19: the probe simulation and the final simulation in `TxCoordinator.prepare` are single-source,
 *    their `err` is treated as a boolean, and the simulated payer balance is never compared with the
 *    reviewed outflow.
 *
 * TDD contract: every test in this file FAILS on the v5.12.0 code (the lie is accepted / the valid send
 * is blocked / the budget is sized from the lie) and must PASS once the remediation cross-checks the
 * reads and the simulations against the independent secondary and compares the simulated balance.
 * No production code is touched here; only the tests.
 */
class Tst3SingleSourceRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val payer = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val bob = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val bh = "4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY"
    private lateinit var f: FakeRpc
    private lateinit var journal: TxJournal
    private lateinit var co: TxCoordinator
    private lateinit var reader: ChainReader
    private var height = 100L

    @Before fun setUp() {
        f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { JsonOut.str(Cluster.DEVNET.genesisHash) }
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"$bh","lastValidBlockHeight":250}}""" }
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":["Program 11111111111111111111111111111111 success"],"unitsConsumed":150,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        f.on(FakeRpc.A, "getBlockHeight") { "$height" }
        journal = TxJournal(tmp.newFile("j.json").also { it.delete() })
        val nm = NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f)
        co = TxCoordinator(nm, journal) { 1_000_000L }
        reader = ChainReader(nm)
    }

    private fun intent(ixs: List<Instruction> = listOf(SystemIx.transfer(payer, bob, 1000))) =
        TxIntent(TxKind.SEND_SOL, payer, "1000 lamports", bob.toBase58(), 1000, 9, null, ixs)

    // ---------------------------------------------------------------- M-17: leituras single-source

    /**
     * M-17: `withFallback` returns the first well-formed primary answer; the secondary is only consulted
     * when the primary throws. A hostile primary reporting 10 SOL while the truthful secondary reports
     * 1 SOL is accepted silently today.
     */
    @Test fun balanceReadMustConsultSecondaryAndRejectALyingPrimary() {
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":10000000000}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":1000000000}""" }
        val result = runCatching { reader.balance(payer) }
        assertTrue(
            "a balance read must consult the independent secondary even when the primary answers",
            f.calls.count { it.first == FakeRpc.B && it.second == "getBalance" } >= 1,
        )
        assertTrue(
            "a lying primary balance (10 SOL vs 1 SOL on the secondary) must not be accepted silently",
            result.isFailure || result.getOrNull() != 10_000_000_000L,
        )
    }

    /**
     * M-17, same hole for account reads: the primary says `executable=false` for an account the
     * secondary reports as `executable=true`. Today the lie is accepted and no cross-check happens.
     */
    @Test fun accountReadMustConsultSecondaryAndRejectALyingExecutableFlag() {
        val lying = """{"context":{"slot":1},"value":{"lamports":1000000,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}}"""
        val truthful = """{"context":{"slot":1},"value":{"lamports":1000000,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":true,"rentEpoch":0}}"""
        f.on(FakeRpc.A, "getAccountInfo") { lying }
        f.on(FakeRpc.B, "getAccountInfo") { truthful }
        val result = runCatching { reader.account(bob) }
        assertTrue(
            "an account read must consult the independent secondary even when the primary answers",
            f.calls.count { it.first == FakeRpc.B && it.second == "getAccountInfo" } >= 1,
        )
        assertTrue(
            "a lying primary (executable=false) must not be accepted when the secondary says executable=true",
            result.isFailure || result.getOrNull()?.executable == true,
        )
    }

    /**
     * M-17: when the secondary is unavailable, `balanceVerified` degrades to a single-RPC read with
     * `crossChecked=false` and the send proceeds with only a warning. Security-critical reads must
     * fail closed instead.
     */
    @Test fun balanceVerifiedMustFailClosedWhenSecondaryIsUnavailable() {
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":1000000000}""" }
        // No getBalance handler on B: the independent secondary is unreachable.
        try {
            reader.balanceVerified(payer)
            fail("balanceVerified must fail closed when the secondary is unavailable, not degrade to one RPC")
        } catch (_: RpcException) {
            // expected
        }
    }

    /** M-17, same degradation for account reads. */
    @Test fun accountVerifiedMustFailClosedWhenSecondaryIsUnavailable() {
        f.on(FakeRpc.A, "getAccountInfo") { """{"context":{"slot":1},"value":{"lamports":1000000,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}}""" }
        // No getAccountInfo handler on B: the independent secondary is unreachable.
        try {
            reader.accountVerified(bob)
            fail("accountVerified must fail closed when the secondary is unavailable, not degrade to one RPC")
        } catch (_: RpcException) {
            // expected
        }
    }

    // ---------------------------------------------------------------- M-19: simulação single-source

    /**
     * M-19 (DoS variant): `sim.err` is a well-formed value, not an exception, so `withFallback` never
     * consults the secondary. A hostile primary inventing `err != null` blocks every valid send today,
     * even though the independent secondary simulates the same transaction cleanly.
     */
    @Test fun inventedSimulationErrorMustNotBlockAValidSendWhenSecondaryDisagrees() {
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":{"InstructionError":[0,{"Custom":1}]},"logs":["insufficient lamports"],"unitsConsumed":0,"accounts":null}}""" }
        f.on(FakeRpc.B, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":null}}""" }
        val p = co.prepare(intent())
        assertTrue(
            "a single RPC inventing sim.err must not block a valid send when the secondary simulates cleanly; blockers=${p.blockers}",
            p.signable,
        )
    }

    /**
     * M-19 (fee variant): the probe simulation that sizes the compute budget is single-source. A hostile
     * primary answering `unitsConsumed = 0` sizes the limit to the 1,000 CU floor while the secondary
     * measures 150,000 CU for the same message; the transaction then fails on-chain for compute budget
     * and the fee is still charged. The cross-checked probe must size from the truthful measurement
     * (150,000 CU * 6/5 + 1,000 = 181,000 CU); failing closed to the default (200,000 CU -> 241,000 CU)
     * also satisfies this bound.
     */
    @Test fun probeSimulationMustNotTrustALoneZeroUnitsConsumed() {
        var primarySims = 0
        var secondarySims = 0
        f.on(FakeRpc.A, "simulateTransaction") {
            primarySims++
            if (primarySims == 1) """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":0,"accounts":null}}"""
            else """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":null}}"""
        }
        f.on(FakeRpc.B, "simulateTransaction") {
            secondarySims++
            if (secondarySims == 1) """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150000,"accounts":null}}"""
            else """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":null}}"""
        }
        val p = co.prepare(intent().let {
            TxIntent(it.kind, it.wallet, it.summary, it.counterparty, it.amountUnits, it.decimals, it.mint, it.instructions, autoBudget = true)
        })
        val limit = FeeMath.budget(p.analysis.message!!)?.unitLimit ?: 0L
        assertTrue(
            "probe reporting 0 CU on the primary alone must not size the budget to the 1,000 CU floor when the secondary measures 150,000 CU (got $limit)",
            limit >= 150_000L * 6 / 5 + 1_000L,
        )
    }

    /**
     * M-19 (comparison variant): `prepare` only observes the payer account and never compares the
     * simulated post-balance with the reviewed outflow. Here the payer holds 1,000,000 lamports, the
     * review sends 1,000 lamports with a 5,000-lamport fee (expected post-balance 994,000), but the
     * simulation reports 100 lamports left — a drain of ~999,900 lamports that no check notices today.
     * Assumed fix contract: `prepare` reads the payer balance and refuses to authorise when the
     * simulated post-balance diverges from balance − amount − fee beyond a small tolerance.
     */
    @Test fun simulatedPayerBalanceMustBeComparedAgainstTheReviewedOutflow() {
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[{"lamports":100,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        val p = co.prepare(intent())
        assertFalse(
            "simulated payer balance (100) diverges from the reviewed post-send balance (994,000); preparation must block, blockers=${p.blockers}",
            p.signable,
        )
    }

    // Control: the honest dual-RPC behaviour these tests protect keeps working.
    @Test fun honestSecondaryAgreementStillPrepares() {
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        val p = co.prepare(intent())
        assertTrue(p.blockers.toString(), p.signable)
        assertEquals(5000L, p.feeLamports)
    }
}
