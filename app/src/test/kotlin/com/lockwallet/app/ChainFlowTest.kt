package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.core.solana.tx.WireTransaction
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.data.rpc.Cluster
import com.lockwallet.data.rpc.RpcException
import com.lockwallet.data.rpc.RpcTransport
import com.lockwallet.data.rpc.TxKind
import com.lockwallet.data.rpc.TxRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Scripted mainnet endpoint for the app layer (never touches the network). */
class AppFakeRpc : RpcTransport {
    val handlers = HashMap<String, (String) -> String>()
    /** Network clock served by getBlockTime (Unix seconds). */
    @Volatile var blockTimeSec: Long = 1_800_000_000L
    val sent = mutableListOf<String>()
    /** address → (owner program, lamports, data) */
    val accounts = HashMap<String, Triple<String, Long, ByteArray>>()
    val simulatedAccounts = HashMap<String, Triple<String, Long, ByteArray>>()
    fun simulatedAccountJson(k: String): String = simulatedAccounts[k]?.let { (o, l, d) ->
        """{"lamports":$l,"owner":"$o","data":["${java.util.Base64.getEncoder().encodeToString(d)}","base64"],"executable":false,"rentEpoch":0}"""
    } ?: acct(k)
    private fun keys(body: String): List<String> = Regex("\"([1-9A-HJ-NP-Za-km-z]{32,44})\"").findAll(body.substringAfter("\"params\"")).map { it.groupValues[1] }.toList()
    private fun acct(k: String): String = accounts[k]?.let { (o, l, d) ->
        """{"lamports":$l,"owner":"$o","data":["${java.util.Base64.getEncoder().encodeToString(d)}","base64"],"executable":false,"rentEpoch":0}"""
    } ?: "null"
    override fun post(url: String, body: String, maxBytes: Int): String {
        val m = Regex("\"method\":\"(\\w+)\"").find(body)!!.groupValues[1]
        val h = handlers[m] ?: throw RpcException(RpcException.Kind.TRANSPORT, "down")
        val rid = Regex("\"id\":(\\d+)").find(body)!!.groupValues[1]
        return """{"jsonrpc":"2.0","id":$rid,"result":${h(body)}}"""
    }
    init {
        handlers["getGenesisHash"] = { "\"${Cluster.MAINNET.genesisHash}\"" }
        handlers["getBalance"] = { """{"context":{"slot":1},"value":2000000000}""" }
        handlers["getMinimumBalanceForRentExemption"] = { "890880" }
        handlers["getAccountInfo"] = { b -> """{"context":{"slot":1},"value":${acct(keys(b).first())}}""" }
        handlers["getMultipleAccounts"] = { b -> """{"context":{"slot":1},"value":[${keys(b).joinToString(",") { acct(it) }}]}""" }
        handlers["getTokenAccountsByOwner"] = { b ->
            val ks = keys(b); val owner = com.lockwallet.core.solana.SolanaPublicKey.fromBase58(ks[0]).toByteArray(); val prog = ks[1]
            "{\"context\":{\"slot\":1},\"value\":[" + accounts.filter { (_, a) -> a.first == prog && a.third.size >= 165 && a.third.copyOfRange(32, 64).contentEquals(owner) }
                .map { (k, _) -> "{\"pubkey\":\"$k\",\"account\":${acct(k)}}" }.joinToString(",") + "]}"
        }
        handlers["getFeeForMessage"] = { """{"context":{"slot":1},"value":5000}""" }
        handlers["getLatestBlockhash"] = { """{"context":{"slot":1},"value":{"blockhash":"4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY","lastValidBlockHeight":250}}""" }
        handlers["getBlockHeight"] = { "100" }
        handlers["getSlot"] = { "8640100" }
        handlers["getBlockTime"] = { blockTimeSec.toString() }
        handlers["isBlockhashValid"] = { """{"context":{"slot":1},"value":true}""" }
        handlers["getRecentPrioritizationFees"] = { """[{"slot":1,"prioritizationFee":0},{"slot":2,"prioritizationFee":50000}]""" }
        handlers["simulateTransaction"] = { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":null}}""" }
        handlers["getSignaturesForAddress"] = { "[]" }
        handlers["getEpochInfo"] = { """{"epoch":20,"slotIndex":100,"slotsInEpoch":432000,"absoluteSlot":8640100,"blockHeight":100}""" }
        handlers["getVoteAccounts"] = { """{"current":[{"votePubkey":"4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU","nodePubkey":"GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv","commission":5,"activatedStake":5000000000000,"lastVote":1,"epochVoteAccount":true,"epochCredits":[],"rootSlot":0}],"delinquent":[]}""" }
        handlers["getStakeMinimumDelegation"] = { """{"context":{"slot":1},"value":1000000000}""" }
        handlers["getInflationReward"] = { b -> "[" + keys(b).joinToString(",") { "null" } + "]" }
        handlers["getSignatureStatuses"] = { """{"context":{"slot":1},"value":[{"slot":5,"confirmations":null,"err":null,"confirmationStatus":"finalized"}]}""" }
        handlers["sendTransaction"] = { body ->
            val b64 = Regex("\"params\":\\[\"([A-Za-z0-9+/=]+)\"").find(body)!!.groupValues[1]
            sent += b64
            val sig = WireTransaction.split(java.util.Base64.getDecoder().decode(b64)).first.first()
            "\"${Base58.encode(sig)}\""
        }
    }
}

@RunWith(RobolectricTestRunner::class)
class ChainFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val rpc = AppFakeRpc()

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder()).also { it.start() }
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    private fun restore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.await()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.await()
    }

    @Test fun sendSolReviewSignPersistAndConfirm() {
        val c = controller(); restore(c)
        runBlocking { c.chain.refreshHome() }
        assertEquals(2_000_000_000L, c.chain.balance.valueOrNull())
        val to = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        c.chain.reviewSol(to, "0,5", max = false); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        val p = c.chain.prepared!!
        assertTrue(p.signable)
        assertNotNull(c.chain.review!!.ackText) // first send to this address
        assertEquals("DBBv", c.chain.review!!.confirmSuffix) // typed tail required on review (default on)
        assertTrue(c.chain.review!!.warnings.isNotEmpty()) // destination is a new account
        c.chain.authorize(); c.await()
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        val st = c.screen as Screen.TxStatus
        assertEquals("same bytes to every endpoint", 1, rpc.sent.distinct().size)
        val (sigs, msg) = WireTransaction.split(java.util.Base64.getDecoder().decode(rpc.sent.distinct().single()))
        assertArrayEquals(p.messageBytes, msg)
        assertEquals(Base58.encode(sigs.single()), st.signature)
        assertEquals(500_000_000L, LegacyMessage.parse(msg).let { java.nio.ByteBuffer.wrap(it.instructions.last().data, 4, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long })
        runBlocking { c.chain.reconcileTick() }
        assertEquals(TransactionState.FINALIZED, c.chain.record(st.signature)!!.state)
        // Same recipient again: no first-send acknowledgement any more.
        c.chain.reviewSol(to, "0,1", max = false); c.await()
        assertEquals(null, c.chain.review!!.ackText)
        assertEquals(null, c.chain.review!!.confirmSuffix)
        // The send was counted in the rolling window at network time, fee included (L-23):
        // 500.000.000 lamports + 5.075 shown fee (5.000 base + 75 priority at the fake's 50.000 micro-lamports).
        assertEquals(500_005_075L, c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000))
        c.chain.cancelReview()
    }

    @Test fun m16SpendIsRecordedBeforeBroadcast() {
        val c = controller(); restore(c)
        runBlocking { c.chain.refreshHome() }
        // Capture the daily-limit ledger at the exact moment the signed bytes hit the (fake)
        // network: with the pre-broadcast recording the debit is already there; with the old
        // post-broadcast order it would still be zero here.
        var spentAtBroadcast = -1L
        val origSend = rpc.handlers["sendTransaction"]!!
        rpc.handlers["sendTransaction"] = { body ->
            spentAtBroadcast = c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000)
            origSend(body)
        }
        c.chain.reviewSol(dest, "0,5", false); c.await()
        c.chain.authorize(); c.await()
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertTrue(c.screen is Screen.TxStatus)
        assertEquals(500_000_000L, spentAtBroadcast)
        assertEquals(1, rpc.sent.distinct().size)
        // Reconciliation afterwards must not count the same debit a second time.
        runBlocking { c.chain.reconcileTick() }
        assertEquals(500_000_000L, c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000))
    }

    @Test fun m16JournalRecompositionRecoversDebitLostByPreFixBuild() {
        val c = controller(); restore(c)
        runBlocking { c.chain.refreshHome() }
        // Align the fake network clock with the wall clock: journal records are stamped with the
        // device clock, and recomposition only counts records inside the 24 h window.
        rpc.blockTimeSec = System.currentTimeMillis() / 1000
        c.chain.reviewSol(dest, "0,5", false); c.await()
        val p = c.chain.prepared!!
        assertTrue(p.signable)
        // Simulate the 5.12.0 failure: the signed bytes were journaled and broadcast, but the app
        // died before the post-broadcast recordPolicySpend ran. Going through the coordinator
        // directly records no debit at all — exactly the lost-debit state the old build left behind.
        val rec = c.chain.coordinator.submit(p, ByteArray(64))
        assertEquals(1, rpc.sent.distinct().size)
        assertEquals(0L, c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000))
        // The next reconcile tick recomposes the debit from the journal — and never counts it twice.
        runBlocking { c.chain.reconcileTick() }
        assertEquals(500_000_000L, c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000))
        runBlocking { c.chain.reconcileTick() }
        assertEquals(500_000_000L, c.chain.policy.spentInWindow(rpc.blockTimeSec * 1000))
        assertEquals(TransactionState.FINALIZED, c.chain.record(rec.signature)!!.state)
    }

    @Test fun m16SpendRecompositionCandidatesFilter() {
        val now = 1_800_000_000_000L
        fun rec(sig: String, kind: TxKind, state: TransactionState, amount: Long?, created: Long, verified: Boolean = false) =
            TxRecord(sig, Cluster.MAINNET, "wallet", kind, "summary", null, amount, 9, null, null, 250L, 5000L,
                state, created, created, 0L, 0, null, verified)
        val recent = now - 3_600_000L
        val old = now - SendPolicy.WINDOW_MS - 1L
        val records = listOf(
            rec("s1", TxKind.SEND_SOL, TransactionState.FINALIZED, 100L, recent),       // landed, lost debit
            rec("s2", TxKind.SEND_SOL, TransactionState.UNKNOWN, 200L, recent),         // may have landed
            rec("s3", TxKind.SEND_SOL, TransactionState.SIGNED, 300L, recent),          // signed, broadcast unknown
            rec("s4", TxKind.SEND_SOL, TransactionState.EXPIRED, 400L, recent),         // provably never landed
            rec("s5", TxKind.SEND_SOL, TransactionState.FAILED, 500L, recent, true),    // provably failed
            rec("s6", TxKind.SEND_SOL, TransactionState.FAILED, 600L, recent, false),   // failed, unconfirmed
            rec("s7", TxKind.SEND_SOL, TransactionState.FINALIZED, 700L, old),          // outside the window
            rec("s8", TxKind.SEND_SOL, TransactionState.FINALIZED, 800L, recent),       // already recorded
            rec("s9", TxKind.SEND_TOKEN, TransactionState.FINALIZED, 900L, recent),     // token units, not lamports
            rec("s10", TxKind.PRIVACY_RING, TransactionState.FINALIZED, 1000L, recent), // privacy: kind alone excludes
            rec("s11", TxKind.SEND_SOL, TransactionState.FINALIZED, null, recent),      // no amount
            rec("s12", TxKind.SEND_SOL, TransactionState.FINALIZED, 0L, recent),        // zero amount
            rec("s13", TxKind.SEND_SOL, TransactionState.CANCELLED, 1300L, recent),     // never signed
        )
        val got = ChainModel.spendRecompositionCandidates(records, setOf("s8"), now).map { it.signature }
        assertEquals(listOf("s1", "s2", "s3", "s6"), got)
    }

    private val pinText = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val dest = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"

    @Test fun allowlistModeBlocksUnknownAndFreshContactsUntil24h() {
        val c = controller(); restore(c)
        c.chain.enableAllowlist()
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertTrue(c.error!!.startsWith("Modo somente contatos"))
        assertEquals(0, rpc.sent.size)
        // V-02 CTSW: adding a contact goes through the PIN (request → Authorize → apply).
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertEquals("Corretora", c.chain.policy.contact(dest)?.name)
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertTrue(c.error!!.contains("menos de 24 h"))
        rpc.blockTimeSec += 24 * 3600 + 1
        c.error = null
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        // A contact is a known address: no typed tail, and the review names it.
        assertEquals(null, c.chain.review!!.confirmSuffix)
        assertTrue(c.chain.review!!.lines.any { it == ("Contato" to "Corretora") })
        c.chain.cancelReview()
    }

    @Test fun allowlistOffNeedsPinAndWaits24hOnTheNetworkClock() {
        val c = controller(); restore(c)
        c.chain.enableAllowlist()
        assertTrue(!AuthPurpose.LoosenPolicy(PolicyChange.AllowlistOff).biometricAllowed())
        val purpose = AuthPurpose.LoosenPolicy(PolicyChange.AllowlistOff)
        c.go(Screen.Authorize(purpose)); c.submitPin(pinText.toCharArray(), purpose); c.await()
        val pending = c.chain.policy.pending()!!
        assertEquals(rpc.blockTimeSec * 1000 + 24 * 3600 * 1000L, pending.effectiveAtMs)
        assertTrue("still on until the cooldown ends", c.chain.policy.allowlistOnly)
        runBlocking { c.chain.settlePolicy() }
        assertTrue(c.chain.policy.allowlistOnly)
        rpc.blockTimeSec += 24 * 3600
        runBlocking { c.chain.settlePolicy() }
        assertTrue(!c.chain.policy.allowlistOnly)
        assertNull(c.chain.policy.pending())
    }

    @Test fun dailyLimitBlocksAboveAllowanceAndRaisingIsDeferred() {
        val c = controller(); restore(c)
        c.chain.requestDailyLimit("0,3"); c.await()
        assertEquals(300_000_000L, c.chain.policy.dailyLimitLamports) // lowering/enabling: immediate
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertTrue(c.error!!.startsWith("Acima do limite diário"))
        assertEquals(0, rpc.sent.size)
        c.chain.requestDailyLimit("10"); c.await()
        val purpose = (c.screen as Screen.Authorize).purpose
        assertEquals(AuthPurpose.LoosenPolicy(PolicyChange.Limit(10_000_000_000L)), purpose)
        c.submitPin(pinText.toCharArray(), purpose); c.await()
        assertEquals(300_000_000L, c.chain.policy.dailyLimitLamports)
        rpc.blockTimeSec += 24 * 3600
        runBlocking { c.chain.settlePolicy() }
        assertEquals(10_000_000_000L, c.chain.policy.dailyLimitLamports)
    }

    @Test fun dailyLimitCountsNetworkFee() {
        // L-23: the daily limit promises a ceiling on SOL leaving the wallet, so the network fee counts too.
        val c = controller(); restore(c)
        c.chain.requestDailyLimit("0,5"); c.await()
        assertEquals(500_000_000L, c.chain.policy.dailyLimitLamports)
        // 0,5 SOL at exactly the limit is refused: the 5.075-lamport fee would take the outflow over it.
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertTrue(c.error!!.startsWith("Acima do limite diário"))
        assertEquals(0, rpc.sent.size)
        // 0,49999 SOL + 5.075 fee = 499.995.075, inside the limit: review, sign, and the window keeps the fee.
        c.chain.reviewSol(dest, "0,49999", false); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        c.chain.authorize(); c.await()
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertTrue(c.screen is Screen.TxStatus)
        assertEquals(1, rpc.sent.size)
        assertEquals(4_925L, c.chain.policy.remaining(rpc.blockTimeSec * 1000))
    }

    @Test fun policyFailsClosedWithoutNetworkTime() {
        val c = controller(); restore(c)
        c.chain.requestDailyLimit("1"); c.await()
        rpc.handlers.remove("getBlockTime")
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertTrue(c.error!!.contains("horário da rede"))
        assertEquals(0, rpc.sent.size)
    }

    @Test fun badInputsAndInsufficientFundsNeverReachReview() {
        val c = controller(); restore(c)
        c.chain.reviewSol("not-an-address", "1", false); c.await()
        assertEquals(com.lockwallet.app.ui.S.BAD_ADDRESS, c.error)
        c.chain.reviewSol("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv", "1e3", false); c.await()
        assertEquals(com.lockwallet.app.ui.S.BAD_AMOUNT, c.error)
        c.chain.reviewSol("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv", "5", false); c.await()
        assertTrue(c.error!!.startsWith("Saldo insuficiente"))
        c.chain.reviewSol("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv", "0,0001", false); c.await()
        assertTrue(c.error!!.contains("conta nova"))
        assertEquals(0, rpc.sent.size)
    }

    @Test fun simulationFailureShowsBlockedReviewWithoutSignButton() {
        rpc.handlers["simulateTransaction"] = { """{"context":{"slot":1},"value":{"err":{"InstructionError":[0,{"Custom":1}]},"logs":["x"],"unitsConsumed":0,"accounts":null}}""" }
        val c = controller(); restore(c)
        c.chain.reviewSol("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv", "0,5", false); c.await()
        assertEquals(Screen.Review, c.screen)
        assertTrue(!c.chain.prepared!!.signable)
        c.chain.authorize(); c.await()
        assertEquals(Screen.Review, c.screen)
    }

    @Test fun customRpcMustBeHttpsAndMainnetAndCanBeReset() {
        val c = controller(); restore(c)
        c.chain.saveEndpoints("http://insecure.example", ""); c.await()
        assertEquals(com.lockwallet.app.ui.S.URL_BAD, c.error)
        rpc.handlers["getGenesisHash"] = { "\"${Cluster.DEVNET.genesisHash}\"" }
        c.chain.saveEndpoints("https://test-cluster.example", ""); c.await()
        assertEquals(com.lockwallet.app.ui.S.urlOther(Cluster.DEVNET), c.error)
        assertEquals(com.lockwallet.data.rpc.NetworkConfig.MAINNET_DEFAULT.primaryUrl, c.chain.config.primaryUrl)
        rpc.handlers["getGenesisHash"] = { "\"${Cluster.MAINNET.genesisHash}\"" }
        c.chain.saveEndpoints("https://my-node.example", ""); c.await()
        assertEquals(c.error, "https://my-node.example", c.chain.config.primaryUrl)
        assertTrue(c.prefs.customRpc)
        c.chain.resetEndpoints()
        assertEquals(com.lockwallet.data.rpc.NetworkConfig.MAINNET_DEFAULT.primaryUrl, c.chain.config.primaryUrl)
        assertEquals(Cluster.MAINNET, c.chain.config.cluster)
    }

    /** Own transactions carry a compute budget (they would not land on mainnet without one) and the fee shown covers it. */
    @Test fun ownSendCarriesComputeBudgetAndShowsItsFee() {
        val c = controller(); restore(c)
        c.chain.reviewSol("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv", "0,5", false); c.await()
        val pt = c.chain.prepared!!
        val msg = pt.analysis.message!!
        val cb = com.lockwallet.core.solana.ProgramIds.COMPUTE_BUDGET
        assertTrue(msg.instructions.count { msg.accountKeys[it.programIndex] == cb } == 2)
        val bound = com.lockwallet.core.solana.tx.FeeMath.maxFee(msg)!!
        assertTrue("fee ${pt.feeLamports} must cover $bound", pt.feeLamports!! >= bound)
        assertTrue(bound > 5000 && bound <= 5000 + 1_000_000)
    }

    private val mintA = com.lockwallet.core.solana.SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
    private val mintB = com.lockwallet.core.solana.SolanaPublicKey.fromBase58("2b1kV6DkPAnxd5ixfnxCpjxmKwqjjaYmCZfHsFu24GXo")

    @Test fun tokenSendCreatesRecipientAtaAndToken2022HookIsBlocked() {
        val c = controller(); restore(c)
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val Pda = com.lockwallet.core.solana.Pda
        rpc.accounts[mintA.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val myAta = Pda.associatedTokenAddress(me, mintA, P.SPL_TOKEN_LEGACY)
        rpc.accounts[myAta.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280, TokenImages.account(mintA.toByteArray(), me.toByteArray(), 5_000_000))
        // Token-2022 mint with a TransferHook (type 14): must be shown and blocked.
        rpc.accounts[mintB.toBase58()] = Triple(P.TOKEN_2022.toBase58(), 2_000_000, TokenImages.mint(0, t22Exts = listOf(14 to ByteArray(64))))
        val myB = Pda.associatedTokenAddress(me, mintB, P.TOKEN_2022)
        rpc.accounts[myB.toBase58()] = Triple(P.TOKEN_2022.toBase58(), 2_100_000, TokenImages.account(mintB.toByteArray(), me.toByteArray(), 10, t22 = true))
        runBlocking { c.chain.refreshTokens() }
        val list = c.chain.tokens.valueOrNull()!!
        assertEquals(2, list.size)
        val a = list.single { it.state.mint == mintA }; val b = list.single { it.state.mint == mintB }
        assertTrue(a.sendable && a.isAta)
        assertTrue(!b.verdict.allowed && !b.sendable)
        assertTrue(b.verdict.reasons.single().startsWith("TransferHook"))
        // Send 1.5 A to a wallet without an ATA: CreateIdempotent + TransferChecked, shown in the review.
        val bob = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        c.chain.reviewToken(myAta.toBase58(), bob, "1,5"); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        val p = c.chain.prepared!!
        assertTrue(p.blockers.toString() + p.analysis.findings, p.signable)
        assertEquals(listOf("CreateAta", "TokenTransfer"), p.analysis.ops.map { it::class.simpleName }.filterNot { it!!.startsWith("ComputeUnit") })
        assertTrue(c.chain.review!!.warnings.any { it.contains("será criada") })
        c.chain.cancelReview()
        c.chain.reviewToken(myAta.toBase58(), bob, "6"); c.await()
        assertTrue(c.error!!.startsWith("Saldo insuficiente"))
        c.chain.reviewToken(myB.toBase58(), bob, "1"); c.await()
        assertTrue(c.error!!.startsWith(com.lockwallet.app.ui.S.TOKEN_BLOCKED))
        // Close an empty account: deposit back to the wallet.
        rpc.accounts[myAta.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280, TokenImages.account(mintA.toByteArray(), me.toByteArray(), 0))
        c.chain.reviewClose(myAta.toBase58()); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        assertTrue(c.chain.prepared!!.signable)
        assertEquals("TokenClose", c.chain.prepared!!.analysis.ops.last()::class.simpleName)
        c.chain.cancelReview()
        assertEquals(0, rpc.sent.size)
    }

    private fun tokenSetup(c: AppController): com.lockwallet.core.solana.SolanaPublicKey {
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val Pda = com.lockwallet.core.solana.Pda
        rpc.accounts[mintA.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val myAta = Pda.associatedTokenAddress(me, mintA, P.SPL_TOKEN_LEGACY)
        rpc.accounts[myAta.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280, TokenImages.account(mintA.toByteArray(), me.toByteArray(), 5_000_000))
        return myAta
    }

    private fun authorizeAndSign(c: AppController) {
        c.chain.authorize(); c.await()
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
    }

    /**
     * M-20 happy path: with the on-chain state unchanged, the fresh-context revalidation right
     * before signing passes and the token send lands exactly as reviewed.
     */
    @Test fun tokenSignPassesWhenContextUnchanged() {
        val c = controller(); restore(c)
        val myAta = tokenSetup(c)
        val bob = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        c.chain.reviewToken(myAta.toBase58(), bob, "1"); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        assertTrue(c.chain.prepared!!.signable)
        authorizeAndSign(c)
        assertTrue(c.screen is Screen.TxStatus)
        assertEquals(1, rpc.sent.distinct().size)
    }

    /**
     * M-20 exploit scenario: the source token account is frozen after prepare (Review open) and
     * before the PIN signature. The sign-time re-read must refuse: nothing is signed or sent, the
     * user is back on Review with the state-changed notice, and re-preparing shows the refusal.
     */
    @Test fun tokenSignRefusedWhenSourceAccountFrozenAfterPrepare() {
        val c = controller(); restore(c)
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val myAta = tokenSetup(c)
        val bob = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        c.chain.reviewToken(myAta.toBase58(), bob, "1"); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        assertTrue(c.chain.prepared!!.signable)
        // Freeze authority freezes the source account while the Review is open.
        rpc.accounts[myAta.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280,
            TokenImages.account(mintA.toByteArray(), me.toByteArray(), 5_000_000).also { it[108] = 2 })
        authorizeAndSign(c)
        assertEquals(0, rpc.sent.size)
        assertEquals(Screen.Review, c.screen)
        assertEquals(com.lockwallet.app.ui.S.CONTEXT_CHANGED, c.chain.notice)
        // Re-preparing now refuses at prepare time too: the frozen account is visible everywhere.
        c.error = null
        c.chain.reviewToken(myAta.toBase58(), bob, "1"); c.await()
        assertTrue(c.error!!.contains(com.lockwallet.app.ui.S.TOKEN_FROZEN) || c.chain.prepared?.signable == false)
    }

    private fun stakeImage(me: ByteArray, voter: ByteArray?, stake: Long, act: Long, deact: Long): ByteArray {
        fun le(v: Long, n: Int) = ByteArray(n) { ((v ushr (8 * it)) and 0xff).toByte() }
        var b = le(if (voter == null) 1 else 2, 4) + le(2_282_880, 8) + me + me + le(0, 8) + le(0, 8) + ByteArray(32)
        if (voter != null) b = b + voter + le(stake, 8) + le(act, 8) + le(deact, 8) + ByteArray(8) + le(0, 8) + ByteArray(1)
        return b + ByteArray(200 - b.size)
    }

    @Test fun nativeStakingLifecycleThroughTheAnalyzer() {
        val c = controller(); restore(c)
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val vote = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"
        rpc.handlers["getMinimumBalanceForRentExemption"] = { b -> if (b.contains("[200")) "2282880" else "890880" }
        // Create + initialize + delegate.
        c.chain.reviewStakeCreate("0,5", vote); c.await()
        assertTrue(c.error!!.contains("mínimo de delegação"))
        c.chain.reviewStakeCreate("1,5", "11111111111111111111111111111112"); c.await()
        assertEquals(com.lockwallet.app.ui.S.UNKNOWN_VALIDATOR, c.error)
        c.chain.reviewStakeCreate("1,5", vote); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        val p = c.chain.prepared!!
        assertTrue(p.blockers.toString() + p.analysis.findings, p.signable)
        assertEquals(listOf("CreateAccountWithSeed", "StakeInitialize", "StakeDelegate"), p.analysis.ops.map { it::class.simpleName }.filterNot { it!!.startsWith("ComputeUnit") })
        c.chain.authorize(); c.await()
        c.submitPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertTrue(c.screen is Screen.TxStatus)
        assertEquals("same bytes to every endpoint", 1, rpc.sent.distinct().size)
        runBlocking { c.chain.reconcileTick() }
        // Accounts on chain: seed 0 active, seed 1 and 2 inactive (same state ⇒ mergeable).
        val v = com.lockwallet.core.solana.SolanaPublicKey.fromBase58(vote).toByteArray()
        val s0 = com.lockwallet.data.rpc.ChainReader.stakeAddress(me, 0).toBase58()
        val s1 = com.lockwallet.data.rpc.ChainReader.stakeAddress(me, 1).toBase58()
        val s2 = com.lockwallet.data.rpc.ChainReader.stakeAddress(me, 2).toBase58()
        rpc.accounts[s0] = Triple(P.STAKE.toBase58(), 3_002_282_880, stakeImage(me.toByteArray(), v, 3_000_000_000, 10, -1))
        rpc.accounts[s1] = Triple(P.STAKE.toBase58(), 1_002_282_880, stakeImage(me.toByteArray(), v, 1_000_000_000, 10, 15))
        rpc.accounts[s2] = Triple(P.STAKE.toBase58(), 2_282_880, stakeImage(me.toByteArray(), null, 0, 0, -1))
        runBlocking { c.chain.refreshStakes() }
        val list = c.chain.stakes.valueOrNull()!!.first
        assertEquals(listOf("ACTIVE", "INACTIVE", "INITIALIZED"), list.map { it.lifecycle.name })
        fun ops() = c.chain.prepared!!.let { assertTrue(it.blockers.toString() + it.analysis.findings, it.signable); it.analysis.ops.map { o -> o::class.simpleName }.filterNot { o -> o!!.startsWith("ComputeUnit") } }
        c.chain.reviewDeactivate(s0); c.await(); assertEquals(listOf("StakeDeactivate"), ops()); c.chain.cancelReview()
        c.chain.reviewWithdraw(s0); c.await(); assertEquals(com.lockwallet.app.ui.S.STAKE_NOT_INACTIVE, c.error)
        c.chain.reviewWithdraw(s1); c.await(); assertEquals(listOf("StakeWithdraw"), ops()); c.chain.cancelReview()
        c.chain.reviewSplit(s0, "1"); c.await(); assertEquals(listOf("CreateAccountWithSeed", "StakeSplit"), ops()); c.chain.cancelReview()
        c.chain.reviewSplit(s0, "2,5"); c.await(); assertTrue(c.error!!.startsWith("Valor alto demais"))
        assertEquals(listOf(s2), c.chain.mergeCandidates(list[1], me).map { it.address.toBase58() })
        c.chain.reviewMerge(s1, s2); c.await(); assertEquals(listOf("StakeMerge"), ops()); c.chain.cancelReview()
        c.chain.reviewMerge(s0, s1); c.await(); assertEquals(com.lockwallet.app.ui.S.MERGE_INCOMPATIBLE, c.error)
        assertEquals("same bytes to every endpoint", 1, rpc.sent.distinct().size)
    }

    // ------------------------------------------------------------------ T4 (remediação 5.13.0)

    /** L-19: ir para a Home descarta a transação preparada — nenhum slot sobrevive à troca de tela. */
    @Test fun goingHomeDiscardsPreparedTransaction() {
        val c = controller(); restore(c)
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertEquals(Screen.Review, c.screen)
        assertNotNull(c.chain.prepared)
        c.home()
        assertNull(c.chain.prepared)
        assertNull(c.chain.review)
        assertEquals(Screen.Home, c.screen)
    }

    /** L-20: cancelar durante o prepare (RPC lento) não ressuscita a Review quando o RPC retorna. */
    @Test fun cancelDuringPrepareDoesNotResurrectReview() {
        val c = controller(); restore(c)
        rpc.handlers["getLatestBlockhash"] = {
            Thread.sleep(2000)
            """{"context":{"slot":1},"value":{"blockhash":"4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY","lastValidBlockHeight":250}}"""
        }
        c.chain.reviewSol(dest, "0,5", false)
        Thread.sleep(500)
        c.chain.cancelReview()
        c.await()
        assertEquals(Screen.Home, c.screen)
        assertNull(c.chain.prepared)
        assertNull(c.chain.review)
        assertEquals(0, rpc.sent.size)
    }

    /** L-21: travar durante a assinatura (RPC lento no stillValid) aborta antes de assinar. */
    @Test fun lockDuringSigningAbortsBeforeSignature() {
        val c = controller(); restore(c)
        c.chain.reviewSol(dest, "0,5", false); c.await()
        assertEquals(Screen.Review, c.screen)
        c.chain.authorize(); c.await()
        assertTrue(c.screen is Screen.Authorize)
        // Conta as chamadas para travar exatamente dentro da janela do stillValid, não antes.
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val sleeping = java.util.concurrent.atomic.AtomicBoolean(true)
        rpc.handlers["getBlockHeight"] = { calls.incrementAndGet(); if (sleeping.get()) Thread.sleep(3000); "100" }
        c.submitPin(pinText.toCharArray(), (c.screen as Screen.Authorize).purpose)
        val end = System.currentTimeMillis() + 15_000
        while (calls.get() == 0 && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("stillValid was never reached", calls.get() > 0)
        c.lockNow()
        sleeping.set(false)
        c.await()
        assertEquals(0, rpc.sent.size)
        assertTrue(c.screen is Screen.Lock)
    }

    /** L-81: a Review de criação de stake mostra o "Saldo depois" simulado (com a taxa final), não o pré-budget. */
    @Test fun stakeCreateReviewShowsSimulatedBalanceAfter() {
        val c = controller(); restore(c)
        val vote = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"
        rpc.handlers["getMinimumBalanceForRentExemption"] = { b -> if (b.contains("[200")) "2282880" else "890880" }
        rpc.handlers["simulateTransaction"] = { """{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":150,"accounts":[{"lamports":495000000,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}]}}""" }
        c.chain.reviewStakeCreate("1,5", vote); c.await()
        assertEquals(c.error, Screen.Review, c.screen)
        val line = c.chain.review!!.lines.single { it.first == "Saldo depois" }.second
        // 495.000.000 é o saldo simulado; o valor pré-budget (496.712.120) provaria a regressão.
        assertEquals("${com.lockwallet.app.ui.Fmt.solGrouped(495_000_000L)} SOL", line)
        c.chain.cancelReview()
    }

    /** L-82: envio de token recusa deixar o saldo SOL em poeira abaixo do mínimo de rent, contando a priority fee do auto-budget. */
    @Test fun tokenSendRefusesRentExemptDustRemainder() {
        val c = controller(); restore(c)
        val me = c.chain.wallet()!!.address
        val P = com.lockwallet.core.solana.ProgramIds
        val Pda = com.lockwallet.core.solana.Pda
        rpc.accounts[mintA.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val myAta = Pda.associatedTokenAddress(me, mintA, P.SPL_TOKEN_LEGACY)
        rpc.accounts[myAta.toBase58()] = Triple(P.SPL_TOKEN_LEGACY.toBase58(), 2_039_280, TokenImages.account(mintA.toByteArray(), me.toByteArray(), 5_000_000))
        runBlocking { c.chain.refreshTokens() }
        // Saldo = taxa (5.000) + teto de prioridade (1.000.000) + rent da ATA (890.880) + 500 de poeira:
        // a checagem antiga (só taxa pré-budget) deixava passar; a nova barra.
        rpc.handlers["getBalance"] = { """{"context":{"slot":1},"value":1896380}""" }
        c.chain.reviewToken(myAta.toBase58(), dest, "1,5"); c.await()
        assertTrue(c.error!!.contains("abaixo do mínimo"))
        assertEquals(0, rpc.sent.size)
    }
}

/** Hand-built SPL account images (layout per spl-token / token-2022 state). */
object TokenImages {
    private fun le(v: Long, n: Int) = ByteArray(n) { ((v ushr (8 * it)) and 0xff).toByte() }
    fun mint(decimals: Int, freeze: ByteArray? = null, t22Exts: List<Pair<Int, ByteArray>>? = null): ByteArray {
        var b = le(1, 4) + ByteArray(32) { 9 } + le(1_000_000, 8) + byteArrayOf(decimals.toByte(), 1) +
            (if (freeze == null) ByteArray(36) else le(1, 4) + freeze)
        if (t22Exts != null) { b = b + ByteArray(165 - 82) + byteArrayOf(1); t22Exts.forEach { (t, d) -> b = b + le(t.toLong(), 2) + le(d.size.toLong(), 2) + d } }
        return b
    }
    fun account(mint: ByteArray, owner: ByteArray, amount: Long, t22: Boolean = false): ByteArray {
        var b = mint + owner + le(amount, 8) + ByteArray(36) + byteArrayOf(1) + ByteArray(12) + le(0, 8) + ByteArray(36)
        if (t22) b = b + byteArrayOf(2) + le(7, 2) + le(0, 2)
        return b
    }
}
