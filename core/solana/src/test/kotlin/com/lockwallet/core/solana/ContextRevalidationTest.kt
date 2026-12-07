package com.lockwallet.core.solana

import com.google.gson.JsonObject
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.MintFacts
import com.lockwallet.core.solana.analyzer.TokenAccountFacts
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.AtaIx
import com.lockwallet.core.solana.ix.StakeIx
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.state.TokenPolicy
import com.lockwallet.core.solana.state.TokenState
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M-20: the context-dependent checks (frozen token account, delegate set, mint decimals/policy,
 * validator health) only exist when [AnalysisContext] is supplied. Without it the same bytes are
 * statically signable — the hole the sign-time revalidation closes. A warning-level change
 * (delegate set, validator turned delinquent) leaves the transaction signable, which is exactly
 * why the sign-time check must also refuse on *new* context findings, not only on blockers.
 */
class ContextRevalidationTest {
    private val f = SolanaFixtures.json("tx-oracle.json")
    private val k: JsonObject = f.getAsJsonObject("keys")
    private fun pk(n: String) = SolanaPublicKey.fromBase58(k[n].asString)
    private val payer = pk("payer"); private val bob = pk("bob")
    private val mint22 = pk("mint22")
    private val bh = Blockhash.fromBase58(k["fixture_blockhash"].asString)
    private val accounts = f.getAsJsonObject("accounts")

    private fun token22Message() = LegacyMessage.compile(payer, bh, listOf(
        AtaIx.createIdempotent(payer, pk("bob_ata22"), bob, mint22, ProgramIds.TOKEN_2022),
        TokenIx.transferChecked(ProgramIds.TOKEN_2022, pk("payer_ata22"), mint22, pk("bob_ata22"), payer, 250_000_000, 9),
    )).serialize()

    private fun stakeDelegateMessage() = LegacyMessage.compile(payer, bh, listOf(
        SystemIx.createAccountWithSeed(payer, Pda.createWithSeed(payer, "stake:0", ProgramIds.STAKE), "stake:0",
            k["stake_rent"].asLong + 3_000_000_000, StakeIx.STAKE_ACCOUNT_SIZE, ProgramIds.STAKE),
        StakeIx.initialize(Pda.createWithSeed(payer, "stake:0", ProgramIds.STAKE), payer),
        StakeIx.delegate(Pda.createWithSeed(payer, "stake:0", ProgramIds.STAKE), pk("vote"), payer),
    )).serialize()

    /** Parsed fixture state, with the source token account optionally patched (frozen / delegate). */
    private fun token22Context(sourcePatch: (ByteArray) -> Unit = {}): AnalysisContext {
        val m = TokenState.parseMint(ProgramIds.TOKEN_2022, accounts["mint22_hex"].asString.hex())
        val raw = accounts["payer_ata22_hex"].asString.hex().also(sourcePatch)
        val a = TokenState.parseAccount(ProgramIds.TOKEN_2022, raw)
        return AnalysisContext(
            tokenAccounts = mapOf(pk("payer_ata22") to
                TokenAccountFacts(pk("payer_ata22"), ProgramIds.TOKEN_2022, mint22, payer, a.amount, a.delegate != null, a.frozen)),
            mints = mapOf(mint22 to
                MintFacts(mint22, ProgramIds.TOKEN_2022, m.decimals, TokenPolicy.judge(m.extensions, a.extensions), m.freezeAuthority != null)),
        )
    }

    @Test fun contextDependentFindingsAreExactlyTheSevenChecks() {
        assertEquals(
            setOf(Finding.TOKEN_UNVERIFIED_CONTEXT, Finding.TOKEN_DECIMALS_MISMATCH, Finding.TOKEN_POLICY_BLOCKED,
                Finding.UNKNOWN_VALIDATOR, Finding.TOKEN_DELEGATE_SET, Finding.MINT_FREEZE_AUTHORITY, Finding.DELINQUENT_VALIDATOR),
            TransactionAnalyzer.CONTEXT_DEPENDENT_FINDINGS)
    }

    @Test fun tokenTransferWithoutContextIsStaticallySignable() {
        // The pre-fix hole: no context ⇒ checkContext never runs ⇒ frozen/delegate/decimals invisible.
        val a = TransactionAnalyzer.analyze(token22Message(), payer)
        assertTrue(a.signable)
        assertTrue(a.findings.intersect(TransactionAnalyzer.CONTEXT_DEPENDENT_FINDINGS).isEmpty())
    }

    @Test fun tokenTransferWithCorrectContextIsSignable() {
        val a = TransactionAnalyzer.analyze(token22Message(), payer, token22Context())
        assertTrue("${a.findings}", a.signable)
        assertTrue(a.findings.intersect(TransactionAnalyzer.CONTEXT_DEPENDENT_FINDINGS).isEmpty())
    }

    @Test fun frozenSourceAccountBlocks() {
        // Token account layout: state byte at offset 108 (1 = initialized, 2 = frozen).
        val a = TransactionAnalyzer.analyze(token22Message(), payer, token22Context { it[108] = 2 })
        assertFalse(a.signable)
        assertTrue(Finding.TOKEN_UNVERIFIED_CONTEXT in a.blockers)
    }

    @Test fun delegateSetIsWarningOnlySoSignableMustNotBeTheOnlyGate() {
        // Delegate COption at offset 72: tag = 1 + delegate key at 76..108.
        val a = TransactionAnalyzer.analyze(token22Message(), payer, token22Context {
            it[72] = 1; bob.toByteArray().copyInto(it, 76)
        })
        assertTrue(Finding.TOKEN_DELEGATE_SET in a.findings)
        assertTrue("delegate activation must be caught by the new-findings check, not by signable", a.signable)
    }

    @Test fun decimalsMismatchBlocks() {
        val wrong = token22Context().let { it.copy(mints = mapOf(mint22 to it.mints.getValue(mint22).copy(decimals = 8))) }
        val a = TransactionAnalyzer.analyze(token22Message(), payer, wrong)
        assertFalse(a.signable)
        assertTrue(Finding.TOKEN_DECIMALS_MISMATCH in a.blockers)
    }

    @Test fun validatorHealthNeedsContext() {
        val msg = stakeDelegateMessage()
        assertTrue("no context: validator checks are silent", TransactionAnalyzer.analyze(msg, payer).signable)
        assertTrue(TransactionAnalyzer.analyze(msg, payer, AnalysisContext(validators = mapOf(pk("vote") to false))).signable)
        val delinquent = TransactionAnalyzer.analyze(msg, payer, AnalysisContext(validators = mapOf(pk("vote") to true)))
        assertTrue(Finding.DELINQUENT_VALIDATOR in delinquent.findings)
        assertTrue("delinquency is warning-only: the new-findings check must refuse it", delinquent.signable)
        val unknown = TransactionAnalyzer.analyze(msg, payer, AnalysisContext(validators = emptyMap()))
        assertFalse(unknown.signable)
        assertTrue(Finding.UNKNOWN_VALIDATOR in unknown.blockers)
    }
}
