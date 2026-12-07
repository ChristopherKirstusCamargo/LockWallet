package com.lockwallet.core.solana

import com.lockwallet.core.solana.analyzer.Analysis
import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.StakeIx
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression & adversarial tests for explicit [Finding.blocking] classification (R4).
 * Ensures severity never relies on enum declaration order (`ordinal`).
 */
class FindingClassificationTest {
    private val expectedBlockers = setOf(
        Finding.MALFORMED,
        Finding.UNSUPPORTED_FORMAT,
        Finding.EXTRA_SIGNER,
        Finding.FEE_PAYER_MISMATCH,
        Finding.UNKNOWN_PROGRAM,
        Finding.UNKNOWN_INSTRUCTION,
        Finding.BAD_ACCOUNTS,
        Finding.UNEXPECTED_WRITABLE,
        Finding.AUTHORITY_NOT_WALLET,
        Finding.LOCKUP_OR_CUSTODIAN,
        Finding.BAD_DERIVED_ADDRESS,
        Finding.STAKE_ACCOUNT_NOT_CREATED_HERE,
        Finding.DUPLICATE_COMPUTE_BUDGET,
        Finding.COMPUTE_LIMIT_TOO_HIGH,
        Finding.CLOSE_TO_THIRD_PARTY,
        Finding.SELF_TRANSFER,
        Finding.ZERO_AMOUNT,
        // M-23: stake withdraw to another address contradicts the app invariant (the only withdraw
        // builder uses the wallet itself as destination) — a blocker, like CLOSE_TO_THIRD_PARTY.
        Finding.WITHDRAW_TO_OTHER,
        Finding.TOKEN_UNVERIFIED_CONTEXT,
        Finding.TOKEN_POLICY_BLOCKED,
        Finding.TOKEN_DECIMALS_MISMATCH,
        Finding.UNKNOWN_VALIDATOR,
        Finding.FEE_TOO_HIGH,
        Finding.EMPTY,
    )

    private val expectedWarnings = setOf(
        Finding.PRIORITY_FEE,
        Finding.DELINQUENT_VALIDATOR,
        Finding.TOKEN_DELEGATE_SET,
        Finding.MINT_FREEZE_AUTHORITY,
        Finding.NEW_RECIPIENT_ACCOUNT,
    )

    @Test fun everyFindingHasExplicitExpectedBlockingClassification() {
        assertEquals(expectedBlockers + expectedWarnings, Finding.entries.toSet())
        assertTrue((expectedBlockers intersect expectedWarnings).isEmpty())
        for (f in expectedBlockers) {
            assertTrue("Expected blocker: $f", f.blocking)
        }
        for (f in expectedWarnings) {
            assertFalse("Expected non-blocking warning: $f", f.blocking)
        }
    }

    @Test fun analysisPartitionDependsOnExplicitPropertyRegardlessOfInputOrder() {
        val mixed = listOf(
            Finding.NEW_RECIPIENT_ACCOUNT,
            Finding.FEE_TOO_HIGH,
            Finding.PRIORITY_FEE,
            Finding.EMPTY,
            Finding.UNKNOWN_PROGRAM,
        )
        val analysis = Analysis(message = null, messageBytes = ByteArray(1), ops = emptyList(), findings = mixed)
        assertEquals(listOf(Finding.FEE_TOO_HIGH, Finding.EMPTY, Finding.UNKNOWN_PROGRAM), analysis.blockers)
        assertEquals(listOf(Finding.NEW_RECIPIENT_ACCOUNT, Finding.PRIORITY_FEE), analysis.warnings)
        assertFalse(analysis.signable)

        // Backing field check via reflection: `blocking` must be an explicit stored boolean field on Finding,
        // never computed dynamically from Enum.ordinal.
        val field = Finding::class.java.getDeclaredField("blocking")
        assertEquals(Boolean::class.javaPrimitiveType, field.type)
    }

    /** M-23: a stake withdraw whose destination is not the wallet must block signing. */
    @Test fun stakeWithdrawToAnotherAddressBlocksSigning() {
        val me = SolanaPublicKey.of(ByteArray(32) { 3 })
        val other = SolanaPublicKey.of(ByteArray(32) { 4 })
        val stake = SolanaPublicKey.of(ByteArray(32) { 5 })
        val bh = Blockhash(ByteArray(32) { 9 })
        val toOther = LegacyMessage.compile(me, bh, listOf(StakeIx.withdraw(stake, other, me, 1_000))).serialize()
        val analysis = TransactionAnalyzer.analyze(toOther, me)
        assertTrue(analysis.findings.contains(Finding.WITHDRAW_TO_OTHER))
        assertTrue(analysis.blockers.contains(Finding.WITHDRAW_TO_OTHER))
        assertFalse(analysis.signable)
        // Withdrawing to the wallet itself stays signable (the only flow the app produces).
        val toSelf = LegacyMessage.compile(me, bh, listOf(StakeIx.withdraw(stake, me, me, 1_000))).serialize()
        val okAnalysis = TransactionAnalyzer.analyze(toSelf, me)
        assertFalse(okAnalysis.findings.contains(Finding.WITHDRAW_TO_OTHER))
        assertTrue(okAnalysis.signable)
    }
}
