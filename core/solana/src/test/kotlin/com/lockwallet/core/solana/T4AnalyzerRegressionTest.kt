package com.lockwallet.core.solana

import com.google.gson.JsonObject
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.MintFacts
import com.lockwallet.core.solana.analyzer.TokenAccountFacts
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.AtaIx
import com.lockwallet.core.solana.ix.ComputeBudgetIx
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.state.TokenPolicy
import com.lockwallet.core.solana.tx.AccountMeta
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.Instruction
import com.lockwallet.core.solana.tx.LegacyMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T4 (remediação 5.13.0): regressões do analisador — L-33, L-34, L-35, L-37, L-38. */
class T4AnalyzerRegressionTest {
    private val f = SolanaFixtures.json("tx-oracle.json")
    private val k: JsonObject = f.getAsJsonObject("keys")
    private fun pk(n: String) = SolanaPublicKey.fromBase58(k[n].asString)
    private val payer = pk("payer"); private val bob = pk("bob"); private val mint = pk("mint")
    private val bh = Blockhash.fromBase58(k["fixture_blockhash"].asString)

    private fun tokenContext(
        srcAmount: Long = 1_500_000L,
        destFacts: TokenAccountFacts? = TokenAccountFacts(
            pk("bob_ata"), ProgramIds.SPL_TOKEN_LEGACY, mint, bob, 0L, false, false,
        ),
        expectedOwner: SolanaPublicKey? = bob,
    ) = AnalysisContext(
        tokenAccounts = mapOf(
            pk("payer_ata") to TokenAccountFacts(pk("payer_ata"), ProgramIds.SPL_TOKEN_LEGACY, mint, payer, srcAmount, false, false),
        ) + (destFacts?.let { mapOf(it.address to it) } ?: emptyMap()),
        mints = mapOf(mint to MintFacts(mint, ProgramIds.SPL_TOKEN_LEGACY, 6, TokenPolicy.Verdict.OK, false)),
        expectedTokenDestOwner = expectedOwner,
    )

    private fun transferMsg(amount: Long, extra: List<Instruction> = emptyList()) =
        LegacyMessage.compile(
            payer, bh,
            extra + listOf(TokenIx.transferChecked(ProgramIds.SPL_TOKEN_LEGACY, pk("payer_ata"), mint, pk("bob_ata"), payer, amount, 6)),
        ).serialize()

    @Test fun tokenTransferUpToSourceBalanceIsSignable() {
        val a = TransactionAnalyzer.analyze(transferMsg(1_500_000L), payer, tokenContext())
        assertTrue(a.findings.toString(), a.signable)
    }

    /** L-33: o analisador nunca viu o saldo da conta de origem — agora vê. */
    @Test fun tokenTransferAboveSourceBalanceBlocks() {
        val a = TransactionAnalyzer.analyze(transferMsg(1_500_001L), payer, tokenContext())
        assertFalse(a.signable)
        assertTrue(Finding.TOKEN_UNVERIFIED_CONTEXT in a.blockers)
    }

    /** L-34: ATA de mesma mint, mas de outro dono, não é o destinatário digitado. */
    @Test fun tokenTransferToAtaOwnedBySomeoneElseBlocks() {
        val attackerOwned = TokenAccountFacts(pk("bob_ata"), ProgramIds.SPL_TOKEN_LEGACY, mint, pk("vote"), 0L, false, false)
        val a = TransactionAnalyzer.analyze(transferMsg(100L), payer, tokenContext(destFacts = attackerOwned))
        assertFalse(a.signable)
        assertTrue(Finding.TOKEN_UNVERIFIED_CONTEXT in a.blockers)
    }

    /** L-34: destino ainda fora da cadeia só passa se esta mesma mensagem criar sua ATA. */
    @Test fun tokenTransferToUnknownDestWithoutCreateAtaBlocks() {
        val a = TransactionAnalyzer.analyze(transferMsg(100L), payer, tokenContext(destFacts = null))
        assertFalse(a.signable)
        assertTrue(Finding.TOKEN_UNVERIFIED_CONTEXT in a.blockers)
    }

    @Test fun tokenTransferToUnknownDestWithCreateAtaInSameMessagePasses() {
        val createAta = AtaIx.createIdempotent(
            payer, Pda.associatedTokenAddress(bob, mint, ProgramIds.SPL_TOKEN_LEGACY),
            bob, mint, ProgramIds.SPL_TOKEN_LEGACY,
        )
        val a = TransactionAnalyzer.analyze(transferMsg(100L, listOf(createAta)), payer, tokenContext(destFacts = null))
        assertTrue(a.findings.toString(), a.signable)
    }

    /** L-35: o teto tradicional (0,001 SOL) barra priority fee que o teto Relâmpago aceitaria. */
    @Test fun traditionalPriorityCeilingBlocksFeeAboveOneThousandthSol() {
        val msg = LegacyMessage.compile(
            payer, bh,
            listOf(
                ComputeBudgetIx.setUnitLimit(1_400_000),
                ComputeBudgetIx.setUnitPrice(1_000_000),
                SystemIx.transfer(payer, bob, 1000),
            ),
        ).serialize()
        // 1_400_000 CU × 1_000_000 µ-lamports = 0,0014 SOL de priority fee.
        val strict = TransactionAnalyzer.analyze(msg, payer, null, maxPriorityLamports = 1_000_000L)
        assertFalse(strict.signable)
        assertTrue(Finding.FEE_TOO_HIGH in strict.blockers)
        val lightning = TransactionAnalyzer.analyze(msg, payer)
        assertTrue(lightning.findings.toString(), lightning.signable)
    }

    /** L-37: CreateAccountWithSeed de 3 contas malformado não pode escapar sem Finding. */
    @Test fun malformedThreeAccountCreateWithSeedBlocks() {
        val newAddr = Pda.createWithSeed(payer, "stake:0", ProgramIds.STAKE)
        val base = SystemIx.createAccountWithSeed(payer, newAddr, "stake:0", 2_282_880, 200, ProgramIds.STAKE)
        // Terceira conta != funder: o curto-circuito antigo pulava o layout() sem registrar nada.
        val evil = Instruction(
            ProgramIds.SYSTEM,
            listOf(AccountMeta(payer, true, true), AccountMeta(newAddr, false, true), AccountMeta(bob, false, false)),
            base.data,
        )
        val msg = LegacyMessage.compile(payer, bh, listOf(evil)).serialize()
        val a = TransactionAnalyzer.analyze(msg, payer)
        assertFalse(a.signable)
        assertTrue(Finding.BAD_ACCOUNTS in a.blockers)
    }

    /** L-38: SetComputeUnitLimit(0) não é um orçamento válido. */
    @Test fun zeroComputeUnitLimitBlocks() {
        val msg = LegacyMessage.compile(
            payer, bh,
            listOf(ComputeBudgetIx.setUnitLimit(0), SystemIx.transfer(payer, bob, 1000)),
        ).serialize()
        val a = TransactionAnalyzer.analyze(msg, payer)
        assertFalse(a.signable)
        assertTrue(Finding.COMPUTE_LIMIT_TOO_HIGH in a.blockers)
    }
}
