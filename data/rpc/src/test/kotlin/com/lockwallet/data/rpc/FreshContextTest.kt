package com.lockwallet.data.rpc

import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * M-20: [ChainReader.freshContextFor] re-reads exactly the on-chain facts the prepared ops depend
 * on, so a state change between prepare and sign (frozen source account, changed validator set) is
 * visible to the sign-time re-analysis. It reads nothing for SOL-only transactions.
 */
class FreshContextTest {
    private val fx = MiniJson.parse(File(FakeRpc.fixtures(), "tx-oracle.json").readText()) as Map<*, *>
    private val keys = fx["keys"] as Map<*, *>
    private val acc = fx["accounts"] as Map<*, *>
    private fun k(n: String) = SolanaPublicKey.fromBase58(keys[n] as String)
    private fun b64(hex: String) = Base64.getEncoder().encodeToString(hex.hexBytes())
    private fun account(owner: SolanaPublicKey, hex: String, lamports: Long = 2_039_280) =
        """{"lamports":$lamports,"owner":"${owner.toBase58()}","data":["${b64(hex)}","base64"],"executable":false,"rentEpoch":0}"""

    /** Legacy token account: mint + owner + amount + no delegate + state + no native + no close authority. */
    private fun legacyAccountHex(mint: ByteArray, owner: ByteArray, amount: Long, state: Int = 1): String {
        fun le(v: Long, n: Int) = ByteArray(n) { ((v ushr (8 * it)) and 0xff).toByte() }
        return (mint + owner + le(amount, 8) + ByteArray(36) + byteArrayOf(state.toByte()) + ByteArray(12) + le(0, 8) + ByteArray(36))
            .joinToString("") { "%02x".format(it) }
    }

    private fun net(f: FakeRpc): NetworkManager {
        f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        return NetworkManager(NetworkConfig(Cluster.DEVNET, FakeRpc.A, FakeRpc.B), f)
    }

    private val me = k("payer")
    private val mint = k("mint")
    private val bh = Blockhash.fromBase58(keys["fixture_blockhash"] as String)

    private fun tokenTransferMessage(): ByteArray {
        val src = Pda.associatedTokenAddress(me, mint, ProgramIds.SPL_TOKEN_LEGACY)
        return LegacyMessage.compile(me, bh, listOf(
            TokenIx.transferChecked(ProgramIds.SPL_TOKEN_LEGACY, src, mint, k("bob_ata"), me, 1_500_000, 6))).serialize()
    }

    /** Serves [srcHex] for the source ATA and the fixture mint; the destination ATA does not exist. */
    private fun serveTokenState(f: FakeRpc, srcHex: () -> String) {
        val src = Pda.associatedTokenAddress(me, mint, ProgramIds.SPL_TOKEN_LEGACY)
        val info: (String) -> String = { body ->
            val key = body.substringAfter("\"params\":[\"").substringBefore("\"")
            val value = if (key == src.toBase58()) account(ProgramIds.SPL_TOKEN_LEGACY, srcHex()) else "null"
            """{"context":{"slot":1},"value":$value}"""
        }
        f.on(FakeRpc.A, "getAccountInfo", info)
        f.on(FakeRpc.B, "getAccountInfo", info)
        val multi: (String) -> String = { body ->
            val ks = body.substringAfter("[[").substringBefore("]").split(",").map { it.trim('"') }
            ks.joinToString(",", """{"context":{"slot":1},"value":[""", "]}") { key ->
                if (key == mint.toBase58()) account(ProgramIds.SPL_TOKEN_LEGACY, acc["mint_legacy_hex"] as String) else "null"
            }
        }
        f.on(FakeRpc.A, "getMultipleAccounts", multi)
        f.on(FakeRpc.B, "getMultipleAccounts", multi)
    }

    @Test fun freshContextReReadsTokenFactsAndCatchesAFrozenSource() {
        val f = FakeRpc(); val n = net(f)
        var srcHex = legacyAccountHex(mint.toByteArray(), me.toByteArray(), 5_000_000)
        serveTokenState(f) { srcHex }
        val msg = tokenTransferMessage()
        val ops = TransactionAnalyzer.analyze(msg, me).ops
        val reader = ChainReader(n)
        val ctx = reader.freshContextFor(ops)
        val src = Pda.associatedTokenAddress(me, mint, ProgramIds.SPL_TOKEN_LEGACY)
        assertEquals(5_000_000L, ctx.tokenAccounts.getValue(src).amount)
        assertFalse(ctx.tokenAccounts.getValue(src).frozen)
        assertEquals(6, ctx.mints.getValue(mint).decimals)
        assertTrue(ctx.mints.getValue(mint).policy.allowed)
        assertTrue(TransactionAnalyzer.analyze(msg, me, ctx).signable)
        // The freeze authority freezes the source between prepare and sign: the same re-read blocks.
        srcHex = legacyAccountHex(mint.toByteArray(), me.toByteArray(), 5_000_000, state = 2)
        val ctx2 = reader.freshContextFor(ops)
        assertTrue(ctx2.tokenAccounts.getValue(src).frozen)
        val a2 = TransactionAnalyzer.analyze(msg, me, ctx2)
        assertFalse(a2.signable)
        assertTrue(Finding.TOKEN_UNVERIFIED_CONTEXT in a2.blockers)
    }

    @Test fun freshContextReReadsValidatorsForStakeDelegation() {
        val f = FakeRpc(); val n = net(f)
        var delinquent = false
        val votes: (String) -> String = {
            val list = if (delinquent) "[]" to """[{"votePubkey":"${k("vote").toBase58()}","nodePubkey":"${k("bob").toBase58()}","activatedStake":42,"commission":7,"lastVote":99,"epochVoteAccount":true,"epochCredits":[],"rootSlot":1}]"""
                else """[{"votePubkey":"${k("vote").toBase58()}","nodePubkey":"${k("bob").toBase58()}","activatedStake":42,"commission":7,"lastVote":99,"epochVoteAccount":true,"epochCredits":[],"rootSlot":1}]""" to "[]"
            """{"current":${list.first},"delinquent":${list.second}}"""
        }
        f.on(FakeRpc.A, "getVoteAccounts", votes)
        val msg = LegacyMessage.compile(me, bh, listOf(
            com.lockwallet.core.solana.ix.SystemIx.createAccountWithSeed(me, Pda.createWithSeed(me, "stake:0", ProgramIds.STAKE), "stake:0",
                (keys["stake_rent"] as MiniJson.Num).text.toLong() + 3_000_000_000, com.lockwallet.core.solana.ix.StakeIx.STAKE_ACCOUNT_SIZE, ProgramIds.STAKE),
            com.lockwallet.core.solana.ix.StakeIx.initialize(Pda.createWithSeed(me, "stake:0", ProgramIds.STAKE), me),
            com.lockwallet.core.solana.ix.StakeIx.delegate(Pda.createWithSeed(me, "stake:0", ProgramIds.STAKE), k("vote"), me),
        )).serialize()
        val ops = TransactionAnalyzer.analyze(msg, me).ops
        val ctx = ChainReader(n).freshContextFor(ops)
        assertEquals(mapOf(k("vote") to false), ctx.validators)
        assertTrue(TransactionAnalyzer.analyze(msg, me, ctx).signable)
        // The validator turns delinquent between prepare and sign: visible as a new warning.
        delinquent = true
        val ctx2 = ChainReader(n).freshContextFor(ops)
        assertEquals(mapOf(k("vote") to true), ctx2.validators)
        assertTrue(Finding.DELINQUENT_VALIDATOR in TransactionAnalyzer.analyze(msg, me, ctx2).findings)
    }

    @Test fun freshContextReadsNothingForSolOnlyTransactions() {
        val f = FakeRpc(); val n = net(f)
        val msg = LegacyMessage.compile(me, bh, listOf(
            com.lockwallet.core.solana.ix.SystemIx.transfer(me, k("bob"), 1_000))).serialize()
        val ops = TransactionAnalyzer.analyze(msg, me).ops
        val ctx = ChainReader(n).freshContextFor(ops)
        assertTrue(ctx.tokenAccounts.isEmpty() && ctx.mints.isEmpty() && ctx.validators == null)
        assertEquals(0, f.count("getAccountInfo"))
        assertEquals(0, f.count("getMultipleAccounts"))
        assertEquals(0, f.count("getVoteAccounts"))
    }

    @Test fun freshContextFailsClosedWhenMintVerificationDisagrees() {
        val f = FakeRpc(); val n = net(f)
        serveTokenState(f) { legacyAccountHex(mint.toByteArray(), me.toByteArray(), 5_000_000) }
        // The secondary returns different mint bytes: the verified read must refuse, not guess.
        // (A serves the legacy mint; B serves the Token-2022 mint — disagreement is what matters.)
        f.on(FakeRpc.B, "getMultipleAccounts") { body ->
            val ks = body.substringAfter("[[").substringBefore("]").split(",").map { it.trim('"') }
            ks.joinToString(",", """{"context":{"slot":1},"value":[""", "]}") { key ->
                if (key == mint.toBase58()) account(ProgramIds.TOKEN_2022, acc["mint22_hex"] as String) else "null"
            }
        }
        val ops = TransactionAnalyzer.analyze(tokenTransferMessage(), me).ops
        val e = runCatching { ChainReader(n).freshContextFor(ops) }.exceptionOrNull()
        assertTrue(e?.toString(), e is RpcException)
    }
}
