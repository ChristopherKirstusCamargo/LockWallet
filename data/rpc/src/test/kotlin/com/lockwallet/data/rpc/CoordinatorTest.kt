package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.Instruction
import com.lockwallet.core.solana.tx.AccountMeta
import com.lockwallet.core.solana.tx.TransactionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class CoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val payer = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val bob = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val bh = "4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY"
    private lateinit var f: FakeRpc
    private lateinit var journal: TxJournal
    private lateinit var co: TxCoordinator
    private var height = 100L
    private var status: String = "null"
    private var clock = 1_000_000L
    private val sig = ByteArray(64) { 7 }
    private val sigB58 = com.lockwallet.core.solana.Base58.encode(sig)

    @Before fun setUp() {
        f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { JsonOut.str(Cluster.DEVNET.genesisHash) }
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"$bh","lastValidBlockHeight":250}}""" }
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":["Program 11111111111111111111111111111111 success"],"unitsConsumed":150,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        f.on(FakeRpc.A, "sendTransaction") { "\"$sigB58\"" }
        f.on(FakeRpc.A, "getBlockHeight") { "$height" }
        f.on(FakeRpc.A, "isBlockhashValid") { """{"context":{"slot":1},"value":${height <= 250}}""" }
        f.on(FakeRpc.A, "getSignatureStatuses") { """{"context":{"slot":1},"value":[$status]}""" }
        f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[$status]}""" }
        f.on(FakeRpc.B, "sendTransaction") { JsonOut.str(sigB58) }
        f.on(FakeRpc.B, "getBlockHeight") { "$height" }
        f.on(FakeRpc.B, "isBlockhashValid") { """{"context":{"slot":1},"value":""" + (height <= 250) + "}"}
        journal = TxJournal(tmp.newFile("j.json").also { it.delete() })
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), journal) { clock }
    }

    private fun intent(ixs: List<Instruction> = listOf(SystemIx.transfer(payer, bob, 1000))) =
        TxIntent(TxKind.SEND_SOL, payer, "1000 lamports", bob.toBase58(), 1000, 9, null, ixs)

    @Test fun happyPathPersistsBeforeSendAndReachesFinalized() {
        val p = co.prepare(intent())
        assertTrue(p.blockers.toString(), p.signable); assertEquals(TransactionState.AWAITING_AUTHORIZATION, p.state)
        assertEquals(5000L, p.feeLamports); assertEquals(900L, p.simulatedPayerLamports)
        var seenSignedBeforeSend = false
        f.on(FakeRpc.A, "sendTransaction") { seenSignedBeforeSend = journal.all().single().state == TransactionState.SIGNED; "\"$sigB58\"" }
        val r = co.submit(p, sig)
        assertTrue(seenSignedBeforeSend)
        assertEquals(TransactionState.SUBMITTED, r.state)
        status = """{"slot":5,"confirmations":1,"err":null,"confirmationStatus":"confirmed"}"""
        val c = co.reconcile(r); assertEquals(TransactionState.CONFIRMED, c.state)
        status = """{"slot":5,"confirmations":null,"err":null,"confirmationStatus":"finalized"}"""
        assertEquals(TransactionState.FINALIZED, co.reconcile(c).state)
        assertEquals(TransactionState.FINALIZED, journal.all().single().state)
    }

    /** Regression (found live on Mainnet): an endpoint that answers getBlockHeight with the slot. */
    @Test fun endpointReportingSlotAsBlockHeightDoesNotExpireAFreshBlockhash() {
        val p = co.prepare(intent())
        val slot = height + 22_000_000L
        for (e in listOf(FakeRpc.A, FakeRpc.B)) {
            f.on(e, "getBlockHeight") { "$slot" }
            f.on(e, "getEpochInfo") { """{"absoluteSlot":$slot,"blockHeight":$height,"epoch":1,"slotIndex":2,"slotsInEpoch":432000,"transactionCount":1}""" }
        }
        assertTrue(co.stillValid(p))
        val r = co.submit(p, sig)
        assertTrue(co.reconcile(r).state != TransactionState.EXPIRED)
    }

    @Test fun simulationFailureBlocksSigning() {
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":{"InstructionError":[0,{"Custom":1}]},"logs":["insufficient lamports"],"unitsConsumed":0,"accounts":null}}""" }
        val p = co.prepare(intent())
        assertFalse(p.signable); assertEquals(listOf(PrepBlocker.SIMULATION_FAILED), p.blockers); assertEquals(TransactionState.CANCELLED, p.state)
        try { co.submit(p, sig); fail() } catch (_: IllegalStateException) {}
        assertEquals(0, f.count("sendTransaction"))
    }

    @Test fun simulationOrFeeUnavailableBlocksByDefault() {
        f.handlers[FakeRpc.A]!!.remove("simulateTransaction")
        assertEquals(listOf(PrepBlocker.SIMULATION_UNAVAILABLE), co.prepare(intent()).blockers)
        // RPC fee unknown: the bound computed from the bytes is used (never "free").
        setUp(); f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":null}""" }
        assertEquals(5000L, co.prepare(intent()).feeLamports)
    }

    @Test fun lyingRpcCannotUnderstateTheFee() {
        f.on(FakeRpc.A, "getFeeForMessage") { """{"context":{"slot":1},"value":1}""" }
        val b = ComputeBudget(1_500, 100_000)
        val p = co.prepare(intent().let { TxIntent(it.kind, it.wallet, it.summary, it.counterparty, it.amountUnits, it.decimals, it.mint, it.instructions, autoBudget = true, budget = b) })
        assertTrue(p.blockers.toString(), p.signable)
        assertEquals(5000L + 150L, p.feeLamports)          // 1 500 CU × 0.1 lamport
        assertEquals(b.totalFeeLamports, p.feeLamports)
    }

    @Test fun autoBudgetMeasuresUnitsAndPricesFromRecentFees() {
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":0},{"slot":2,"prioritizationFee":50000},{"slot":3,"prioritizationFee":80000},{"slot":4,"prioritizationFee":90000}]""" }
        val p = co.prepare(TxIntent(TxKind.SEND_SOL, payer, "x", bob.toBase58(), 1000, 9, null, listOf(SystemIx.transfer(payer, bob, 1000)), autoBudget = true))
        assertTrue(p.blockers.toString(), p.signable)
        val b = com.lockwallet.core.solana.tx.FeeMath.budget(p.analysis.message!!)!!
        assertEquals(150L * 6 / 5 + 1_000, b.unitLimit)       // probe reported 150 CU
        assertEquals(90_000L, b.microLamportsPerUnit)          // p75 of non-zero
        assertEquals(2, f.count("simulateTransaction"))        // probe + final, both before any signature
        // Fee market empty/unavailable: floor price; absurd market: capped.
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { "[]" }
        assertEquals(TxCoordinator.PRICE_FLOOR, co.priorityPrice(listOf(payer)))
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":900000000000}]""" }
        assertEquals(TxCoordinator.PRICE_CAP, co.priorityPrice(listOf(payer)))
        f.handlers[FakeRpc.A]!!.remove("getRecentPrioritizationFees")
        assertEquals(TxCoordinator.PRICE_FLOOR, co.priorityPrice(listOf(payer)))
        // Total priority of our own transactions never exceeds 0.001 SOL whatever the limit.
        f.on(FakeRpc.A, "getRecentPrioritizationFees") { """[{"slot":1,"prioritizationFee":2000000}]""" }
        assertTrue(co.budgetFor(1_400_000, listOf(payer)).priorityLamports <= TxCoordinator.MAX_OWN_PRIORITY)
    }

    /** M-19: a probe that reports zero (or failed) consumption carries no sizing information — fall back to DEFAULT_UNITS, never the 1 000 CU floor. */
    @Test fun probeWithZeroOrFailedUnitsFallsBackToDefaultUnits() {
        val simOk = """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}"""
        var simCalls = 0
        // First simulate is the probe; a lying/defective node answers unitsConsumed = 0.
        f.on(FakeRpc.A, "simulateTransaction") {
            simCalls++
            if (simCalls == 1) """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":0,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}"""
            else simOk
        }
        val auto = TxIntent(TxKind.SEND_SOL, payer, "x", bob.toBase58(), 1000, 9, null, listOf(SystemIx.transfer(payer, bob, 1000)), autoBudget = true)
        val p = co.prepare(auto)
        assertTrue(p.blockers.toString(), p.signable)
        assertEquals(TxCoordinator.DEFAULT_UNITS * 6 / 5 + 1_000, com.lockwallet.core.solana.tx.FeeMath.budget(p.analysis.message!!)!!.unitLimit)
        assertEquals(2, f.count("simulateTransaction"))

        // A probe whose simulation itself failed carries no sizing information either.
        setUp(); simCalls = 0
        f.on(FakeRpc.A, "simulateTransaction") {
            simCalls++
            if (simCalls == 1) """{"context":{"slot":1},"value":{"err":{"InstructionError":[0,{"Custom":1}]},"logs":[],"unitsConsumed":0,"accounts":null}}"""
            else simOk
        }
        val p2 = co.prepare(auto)
        assertTrue(p2.blockers.toString(), p2.signable)
        assertEquals(TxCoordinator.DEFAULT_UNITS * 6 / 5 + 1_000, com.lockwallet.core.solana.tx.FeeMath.budget(p2.analysis.message!!)!!.unitLimit)
    }

    @Test fun broadcastGoesToEveryEndpointAndOneAcceptanceIsEnough() {
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "sendTransaction") { "\"$sigB58\"" }
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), journal) { clock }
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.RATE_LIMITED, "429") }
        val r = co.submit(co.prepare(intent()), sig)
        assertEquals(TransactionState.SUBMITTED, r.state)
        assertEquals(1, f.calls.count { it.first == FakeRpc.B && it.second == "sendTransaction" })
    }

    /**
     * M-22: the bytes that will be signed must implement exactly the reviewed intent. An intent
     * whose instructions move a different amount (or to a different destination) than reviewed is
     * refused in prepare() — non-signable, before any fee or simulation — even though the analyzer
     * alone would accept the message (a plain transfer is allowlisted).
     */
    @Test fun divergentIntentAmountIsRefusedBeforeSimulation() {
        val divergent = TxIntent(TxKind.SEND_SOL, payer, "1000 lamports", bob.toBase58(), 1000, 9, null,
            listOf(SystemIx.transfer(payer, bob, 2000)))
        val p = co.prepare(divergent)
        assertFalse(p.signable)
        assertEquals(listOf(PrepBlocker.INTENT_MISMATCH), p.blockers)
        assertEquals(TransactionState.CANCELLED, p.state)
        assertEquals(0, f.count("simulateTransaction"))
        try { co.submit(p, sig); fail() } catch (_: IllegalStateException) {}
        assertEquals(0, f.count("sendTransaction"))
    }

    @Test fun divergentIntentDestinationIsRefused() {
        val carol = SolanaPublicKey.fromBase58("Vote111111111111111111111111111111111111111")
        val divergent = TxIntent(TxKind.SEND_SOL, payer, "1000 lamports", bob.toBase58(), 1000, 9, null,
            listOf(SystemIx.transfer(payer, carol, 1000)))
        val p = co.prepare(divergent)
        assertFalse(p.signable)
        assertEquals(listOf(PrepBlocker.INTENT_MISMATCH), p.blockers)
    }

    @Test fun analyzerBlockSkipsNetworkSimulation() {
        val evil = Instruction(SolanaPublicKey.fromBase58("metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s"), listOf(AccountMeta(payer, true, true)), byteArrayOf(1))
        val p = co.prepare(intent(listOf(evil)))
        assertEquals(listOf(PrepBlocker.ANALYZER), p.blockers)
        assertEquals(0, f.count("simulateTransaction"))
    }

    @Test fun unresolvedTransactionBlocksANewOneUntilExpiredWithEvidence() {
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        // The broadcast goes to every endpoint: the secondary must refuse too, or one acceptance is a SUBMITTED.
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        val r = co.submit(co.prepare(intent()), sig)
        assertEquals(TransactionState.UNKNOWN, r.state)
        assertEquals(listOf(PrepBlocker.BUSY), co.prepare(intent()).blockers)

        // Still valid: rebroadcast exactly the same signed bytes, never a rebuilt transaction.
        val sent = mutableListOf<String>()
        f.on(FakeRpc.A, "sendTransaction") { b -> sent += Regex("\\[\"([^\"]+)\"").find(b)!!.groupValues[1]; "\"$sigB58\"" }
        clock += 5_000
        val r2 = co.reconcile(r)
        assertEquals(listOf(r.signedTxB64), sent)
        assertEquals(TransactionState.UNKNOWN, r2.state)
        assertTrue(Base64.getDecoder().decode(sent.single()).size < 1232)

        // Past lastValidBlockHeight and not found with history search => EXPIRED; then a new send is allowed.
        height = 251
        val r3 = co.reconcile(r2)
        assertEquals(TransactionState.EXPIRED, r3.state)
        assertTrue(co.prepare(intent()).signable)
    }

    /**
     * V-06 LVBI (red team 5.6.0, P1): a hostile/defective getLatestBlockhash answering with an absurd
     * lastValidBlockHeight must not mint an immortal record (endless retransmission, EXPIRED unreachable,
     * permanent PrepBlocker.BUSY). The window is clamped to the real height + LVBH_PLAUSIBILITY_WINDOW.
     */
    @Test fun hostileRpcAbsurdValidityWindowCannotMintAnImmortalRecord() {
        f.on(FakeRpc.A, "getLatestBlockhash") { """{"context":{"slot":1},"value":{"blockhash":"$bh","lastValidBlockHeight":9000000000}}""" }
        val p = co.prepare(intent())
        assertTrue(p.blockers.toString(), p.signable)
        assertEquals(height + TxCoordinator.LVBH_PLAUSIBILITY_WINDOW, p.lastValidBlockHeight)
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        val r = co.submit(p, sig)
        assertEquals(TransactionState.UNKNOWN, r.state)
        // Within the clamped window: the same signed bytes are relayed, never a rebuilt transaction.
        clock += 5_000
        val r2 = co.reconcile(r)
        assertEquals(TransactionState.UNKNOWN, r2.state)
        assertEquals(2, r2.broadcasts)
        // Past the clamped window with the blockhash dead on both endpoints: EXPIRED; the wallet unblocks.
        height = height + TxCoordinator.LVBH_PLAUSIBILITY_WINDOW + 1
        val r3 = co.reconcile(r2)
        assertEquals(TransactionState.EXPIRED, r3.state)
        assertTrue(co.prepare(intent()).signable)
    }

    /**
     * V-06 LVBI: legacy records already carrying an absurd stored window (minted before the E-57 bound)
     * retire through blockhashInvalidEverywhere — BOTH independent endpoints must call the blockhash dead.
     * A live blockhash keeps relaying the same bytes; one endpoint alone can never retire the record.
     */
    @Test fun legacyImplausibleWindowRetiresOnlyWhenTheBlockhashIsDeadEverywhere() {
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        val r = co.submit(co.prepare(intent()), sig)
        assertEquals(TransactionState.UNKNOWN, r.state)
        // Forge the legacy shape: a stored window no real height can ever pass.
        val legacy = journal.all().single().copy(lastValidBlockHeight = 9_000_000_000L)
        journal.put(legacy)
        // Real height far below the stored window, blockhash still alive: relay the same bytes, no expiry.
        clock += 5_000
        val relayed = co.reconcile(legacy)
        assertEquals(TransactionState.UNKNOWN, relayed.state)
        assertEquals(2, relayed.broadcasts)
        // Primary alone calling the blockhash dead is NOT enough (E-41: no single-source negative).
        f.on(FakeRpc.A, "isBlockhashValid") { """{"context":{"slot":1},"value":false}""" }
        clock += 5_000
        assertEquals(TransactionState.UNKNOWN, co.reconcile(journal.all().single()).state)
        // Both independent endpoints agree the blockhash is dead: EXPIRED via blockhashInvalidEverywhere.
        f.on(FakeRpc.B, "isBlockhashValid") { """{"context":{"slot":1},"value":false}""" }
        val expired = co.reconcile(journal.all().single())
        assertEquals(TransactionState.EXPIRED, expired.state)
        assertTrue(co.prepare(intent()).signable)
    }

    @Test fun divergentSecondaryKeepsUnknown() {
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[{"slot":9,"confirmations":1,"err":null,"confirmationStatus":"processed"}]}""" }
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), journal) { clock }
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.RPC_ERROR, "Transaction simulation failed") }
        // The broadcast goes to every endpoint: the secondary must refuse too, or one acceptance is a SUBMITTED.
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "down") }
        val r = co.submit(co.prepare(intent()), sig)
        assertEquals(TransactionState.UNKNOWN, r.state); assertTrue(r.detail!!.contains("simulation"))
        height = 300
        assertEquals(TransactionState.UNKNOWN, co.reconcile(r).state)
        assertEquals(listOf(PrepBlocker.BUSY), co.prepare(intent()).blockers)
    }

    /** Double-payment guard: a lying primary says "expired" but an independent secondary still accepts the blockhash. */
    @Test fun hostilePrimaryCannotDeclareExpiryAlone() {
        var secondaryHeight = 200L
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[null]}""" }
        f.on(FakeRpc.B, "getBlockHeight") { "$secondaryHeight" }
        f.on(FakeRpc.B, "isBlockhashValid") { """{"context":{"slot":1},"value":${secondaryHeight <= 250}}""" }
        co = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f), journal) { clock }
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        val r = co.submit(co.prepare(intent()), sig)
        height = 999                                   // primary lies: far past lastValidBlockHeight
        assertEquals(TransactionState.UNKNOWN, co.reconcile(r).state)
        f.handlers[FakeRpc.B]!!.remove("getBlockHeight") // secondary unreachable: still no expiry
        assertEquals(TransactionState.UNKNOWN, co.reconcile(r).state)
        f.on(FakeRpc.B, "getBlockHeight") { "$secondaryHeight" }
        secondaryHeight = 260                          // both agree the blockhash is dead and nothing landed
        assertEquals(TransactionState.EXPIRED, co.reconcile(r).state)
    }

    @Test fun oneRpcCannotDeclareFailedOrFinalizedAndUnlockAReplacement() {
        val r = co.submit(co.prepare(intent()), sig)
        f.on(FakeRpc.A, "getSignatureStatuses") {
            """{"context":{"slot":1},"value":[{"slot":9,"confirmations":1,"err":{"InstructionError":[0,"Custom"]},"confirmationStatus":"confirmed"}]}"""
        }
        f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[null]}""" }
        val unresolved = co.reconcile(r)
        assertEquals(TransactionState.SUBMITTED, unresolved.state)
        assertTrue(unresolved.unresolved)
        assertEquals(listOf(PrepBlocker.BUSY), co.prepare(intent()).blockers)
    }

    @Test fun legacySingleSourceTerminalFailureReopensAsUnknown() {
        val r = co.submit(co.prepare(intent()), sig)
        val legacy = r.copy(state = TransactionState.FAILED, statusVerified = false)
        journal.put(legacy)
        val reopened = co.reconcile(legacy)
        assertEquals(TransactionState.UNKNOWN, reopened.state)
        assertTrue(reopened.unresolved)
        assertEquals(listOf(PrepBlocker.BUSY), co.prepare(intent()).blockers)
    }

    @Test fun failedOnChainIsTerminal() {
        val r = co.submit(co.prepare(intent()), sig)
        status = """{"slot":5,"confirmations":1,"err":{"InstructionError":[0,"Custom"]},"confirmationStatus":"confirmed"}"""
        val x = co.reconcile(r)
        assertEquals(TransactionState.FAILED, x.state)
        assertTrue(x.statusVerified)
        assertFalse(x.unresolved)
        assertEquals(x, co.reconcile(x))
    }

    @Test fun journalSurvivesReloadAndRejectsCorruption() {
        co.submit(co.prepare(intent()), sig)
        val file = java.io.File(tmp.root, "j.json")
        assertEquals(1, TxJournal(file).all().size)
        assertEquals(sigB58, TxJournal(file).all().single().signature)
        file.writeText("[{\"sig\":")
        try { TxJournal(file).all(); fail() } catch (_: IllegalStateException) {}
    }

    // ---- confidential (V1) messages: balance-delta guard against a tampered message or a lying builder

    private fun v1Message(): ByteArray = byteArrayOf(0x81.toByte(), 1, 0, 0, 0, 0, 0, 0) + ByteArray(32) { 3 } + byteArrayOf(0, 1) + payer.toByteArray()

    @Test fun privacyPrepareRefusesAMessageThatDrainsMoreThanReviewed() {
        var before = 1_000_000_000L
        val simOk = """{"context":{"slot":1},"value":{"err":null,"logs":["Program 11111111111111111111111111111111 success"],"unitsConsumed":150,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}"""
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":$before}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":$before}""" }
        f.on(FakeRpc.B, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.B, "simulateTransaction") { simOk }
        // Simulation leaves the wallet with 900 lamports: a deposit of 0.001 SOL would "spend" ~1 SOL.
        val e = runCatching { co.preparePrivacyV1(payer, v1Message(), "deposit_sol", "x", payer.toBase58(), 1_000_000L, 250L) }.exceptionOrNull()
        assertTrue(e?.message, e is RpcException && e.message!!.contains("retiraria mais SOL"))
        // Exactly amount + fee + allowed rent on BOTH independent RPCs: accepted.
        before = 900L + 1_000_000L + 5_000L + TxCoordinator.PRIVACY_RENT_ALLOWANCE
        val p = co.preparePrivacyV1(payer, v1Message(), "deposit_sol", "x", payer.toBase58(), 1_000_000L, 250L)
        assertTrue(p.signable)
        co.cancelPrivacy(p)
        // A transfer pays only the fee (+ rent): the same balance now counts as a drain of the reviewed amount.
        val t = runCatching { co.preparePrivacyV1(payer, v1Message(), "transfer_sol", "x", bob.toBase58(), 1_000_000L, 250L) }.exceptionOrNull()
        assertTrue(t?.message, t is RpcException)
        // LW-RT-06.1: if primary lies that simulation passed safely, a truthful secondary reporting drain MUST block!
        f.on(FakeRpc.B, "simulateTransaction") {
            """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[{"lamports":100,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}"""
        }
        val bBlock = runCatching { co.preparePrivacyV1(payer, v1Message(), "deposit_sol", "x", payer.toBase58(), 1_000_000L, 250L) }.exceptionOrNull()
        assertTrue(bBlock?.message, bBlock is RpcException)
        // LW-RT-06.1: single-RPC config without independent secondary must fail closed for V1 privacy prepare.
        val singleCo = TxCoordinator(NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, null), f), journal) { clock }
        val singleErr = runCatching { singleCo.preparePrivacyV1(payer, v1Message(), "deposit_sol", "x", payer.toBase58(), 1_000_000L, 250L) }.exceptionOrNull()
        assertTrue(singleErr?.message, singleErr is RpcException)
    }

    @Test fun privacyPrepareNeedsTheSimulatedPayerBalance() {
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":1000000}""" }
        f.on(FakeRpc.B, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.A, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[null]}}""" }
        f.on(FakeRpc.B, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[null]}}""" }
        val e = runCatching { co.preparePrivacyV1(payer, v1Message(), "withdraw_sol", "x", bob.toBase58(), 1_000L, 250L) }.exceptionOrNull()
        assertTrue(e?.message, e is RpcException)
    }

    @Test fun networkTimeTakesTheEarliestEndpointAndFailsClosed() {
        val nm = NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f)
        f.on(FakeRpc.A, "getSlot") { "10" }; f.on(FakeRpc.A, "getBlockTime") { "2000" }
        f.on(FakeRpc.B, "getSlot") { "10" }; f.on(FakeRpc.B, "getBlockTime") { "1500" }
        assertEquals(1_500_000L, nm.networkTimeMs())
        // Wildly divergent clocks (> 600s, e.g. hostile primary returning +2 hours or 1970) must fail closed (LW-RT-03).
        f.on(FakeRpc.A, "getBlockTime") { "1" }
        f.on(FakeRpc.B, "getBlockTime") { "1800000000" }
        assertTrue(runCatching { nm.networkTimeMs() }.exceptionOrNull() is RpcException)
        f.on(FakeRpc.A, "getBlockTime") { "2601" }
        f.on(FakeRpc.B, "getBlockTime") { "2000" }
        assertTrue(runCatching { nm.networkTimeMs() }.exceptionOrNull() is RpcException)
        // LW-RT-03: single-RPC response when secondary fails MUST fail closed so one custom RPC cannot fast-forward cooldowns!
        f.on(FakeRpc.A, "getBlockTime") { "2000" }
        f.handlers[FakeRpc.B]!!.remove("getBlockTime")
        assertTrue(runCatching { nm.networkTimeMs() }.exceptionOrNull() is RpcException)
        f.handlers[FakeRpc.A]!!.remove("getBlockTime")
        assertTrue(runCatching { nm.networkTimeMs() }.exceptionOrNull() is RpcException)
        // Subdomains sharing a registrable domain (rpc1.evil.com / rpc2.evil.com) are not independent and fail closed.
        val nonIndep = NetworkManager(NetworkConfig(Cluster.DEVNET, "https://rpc1.evil.com", "https://rpc2.evil.com"), f)
        assertTrue(runCatching { nonIndep.networkTimeMs() }.exceptionOrNull() is RpcException)
    }

    /** Regression: an expired V1 Privacy Ring transaction must reconcile to EXPIRED (never permanently lock BUSY). */
    @Test fun expiredPrivacyV1TransactionReconcilesAndUnblocksWallet() {
        // Simulated post-balance in setUp() is 900 lamports; set pre-balance to 900 + fee on both RPCs so the guard passes.
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":5900}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":5900}""" }
        f.on(FakeRpc.B, "getFeeForMessage") { """{"context":{"slot":1},"value":5000}""" }
        f.on(FakeRpc.B, "simulateTransaction") { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[{"lamports":900,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        val p = co.preparePrivacyV1(payer, v1Message(), "withdraw_sol", "Retirada pública de SOL", bob.toBase58(), 1_000L, 250L)
        f.on(FakeRpc.A, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        f.on(FakeRpc.B, "sendTransaction") { throw RpcException(RpcException.Kind.TRANSPORT, "timeout") }
        val r = co.submitPrivacyV1(p, sig)
        assertEquals(TransactionState.UNKNOWN, r.state)
        assertTrue(co.pendingFor(payer) != null)
        height = 260
        val expired = co.reconcile(r)
        assertEquals(TransactionState.EXPIRED, expired.state)
        assertEquals(null, co.pendingFor(payer))
    }

    /**
     * T4 (L-35): a traditional prepare refuses a priority fee above the app's 0.001 SOL ceiling,
     * while the same message is accepted when the Lightning ceiling is explicitly requested.
     */
    @Test fun traditionalPrepareRefusesPriorityAboveOwnCeilingButLightningAllowsIt() {
        val pricey = intent(
            listOf(
                com.lockwallet.core.solana.ix.ComputeBudgetIx.setUnitLimit(1_400_000),
                com.lockwallet.core.solana.ix.ComputeBudgetIx.setUnitPrice(1_000_000),
                SystemIx.transfer(payer, bob, 1000),
            ),
        ).let { TxIntent(it.kind, it.wallet, it.summary, it.counterparty, it.amountUnits, it.decimals, it.mint, it.instructions, autoBudget = true, budget = ComputeBudget(1_400_000, 1_000_000)) }
        val traditional = co.prepare(pricey)
        assertFalse(traditional.signable)
        assertEquals(listOf(PrepBlocker.ANALYZER), traditional.blockers)
        assertTrue(traditional.analysis.blockers.toString(), com.lockwallet.core.solana.analyzer.Finding.FEE_TOO_HIGH in traditional.analysis.blockers)
        val lightning = co.prepare(pricey, TxCoordinator.MAX_LIGHTNING_PRIORITY)
        assertTrue(lightning.blockers.toString(), lightning.signable)
    }

    /** T4 (L-40): the total fee saturates at Long.MAX_VALUE instead of wrapping negative. */
    @Test fun totalFeeLamportsSaturatesInsteadOfWrappingNegative() {
        assertEquals(Long.MAX_VALUE, ComputeBudget(1_400_000, Long.MAX_VALUE).totalFeeLamports)
        assertEquals(5_000L + 150L, ComputeBudget(1_500, 100_000).totalFeeLamports)
    }

    /**
     * T4 (L-87): a cancelled prepare can never be submitted — the journal must stay empty and
     * no broadcast may happen, even when cancel races submit.
     */
    @Test fun submitAfterCancelThrowsAndJournalsNothing() {
        val p = co.prepare(intent())
        assertTrue(p.signable)
        co.cancel(p)
        assertFalse(p.signable)
        try {
            co.submit(p, sig)
            fail("cancelled prepare must not submit")
        } catch (_: IllegalStateException) {
        }
        assertEquals(0, journal.all().size)
        assertEquals(0, f.count("sendTransaction"))
    }
}
