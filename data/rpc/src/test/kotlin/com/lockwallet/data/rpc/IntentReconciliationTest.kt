package com.lockwallet.data.rpc

import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M-22: the decoded ops must implement exactly the reviewed intent — value, counterparty and
 * op sequence per kind. A mismatch must be reported (prepare() then refuses to sign).
 */
class IntentReconciliationTest {
    private val me = SolanaPublicKey.fromBase58("5vftMkHL72JaJG6ExQfGAsT2uGVHpRR7oTNUPMs68Y2N")
    private val bob = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val other = SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")
    private val vote = SolanaPublicKey.fromBase58("Vote111111111111111111111111111111111111111")
    private val mint = SolanaPublicKey.fromBase58("So11111111111111111111111111111111111111112")
    private val tokenProgram = SolanaPublicKey.fromBase58("TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA")
    private val ata = Pda.associatedTokenAddress(bob, mint, tokenProgram)
    private val srcAta = Pda.associatedTokenAddress(me, mint, tokenProgram)

    private fun intent(kind: TxKind, amount: Long?, counterparty: String?, mint: String? = null, decimals: Int? = null) =
        TxIntent(kind, me, "test", counterparty, amount, decimals, mint, emptyList())

    // ---- SEND_SOL

    @Test fun sendSolHappyPathMatches() {
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        assertTrue(reconcileIntentWithOps(i, listOf(Op.SolTransfer(me, bob, 1000))).toString(),
            intentMatchesOps(i, listOf(Op.SolTransfer(me, bob, 1000))))
    }

    @Test fun sendSolMatchesWithComputeBudgetOpsPresent() {
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        val ops = listOf(Op.ComputeUnitLimit(1500), Op.ComputeUnitPrice(1000), Op.SolTransfer(me, bob, 1000))
        assertTrue(reconcileIntentWithOps(i, ops).toString(), intentMatchesOps(i, ops))
    }

    @Test fun sendSolWrongAmountIsMismatch() {
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        assertFalse(intentMatchesOps(i, listOf(Op.SolTransfer(me, bob, 2000))))
    }

    @Test fun sendSolWrongDestinationIsMismatch() {
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        assertFalse(intentMatchesOps(i, listOf(Op.SolTransfer(me, other, 1000))))
    }

    @Test fun sendSolSecondTransferIsMismatchEvenWhenTheSumMatches() {
        // Two transfers of 500 sum to the reviewed 1000 — still a different operation than reviewed.
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        assertFalse(intentMatchesOps(i, listOf(Op.SolTransfer(me, bob, 500), Op.SolTransfer(me, bob, 500))))
    }

    @Test fun sendSolTransferFromAnotherWalletIsMismatch() {
        val i = intent(TxKind.SEND_SOL, 1000, bob.toBase58())
        assertFalse(intentMatchesOps(i, listOf(Op.SolTransfer(bob, bob, 1000))))
    }

    // ---- SEND_TOKEN

    private fun tokenOps(amount: Long, dest: SolanaPublicKey = ata, withAta: Boolean = true, mintKey: SolanaPublicKey = mint): List<Op> {
        val create = if (withAta) listOf(Op.CreateAta(me, ata, bob, mintKey, tokenProgram)) else emptyList()
        return create + Op.TokenTransfer(tokenProgram, srcAta, mintKey, dest, me, amount, 6)
    }

    @Test fun sendTokenHappyPathMatchesWithAndWithoutCreateAta() {
        val i = intent(TxKind.SEND_TOKEN, 500, bob.toBase58(), mint.toBase58(), 6)
        assertTrue(intentMatchesOps(i, tokenOps(500)))
        assertTrue(intentMatchesOps(i, tokenOps(500, withAta = false)))
    }

    @Test fun sendTokenWrongAmountIsMismatch() {
        val i = intent(TxKind.SEND_TOKEN, 500, bob.toBase58(), mint.toBase58(), 6)
        assertFalse(intentMatchesOps(i, tokenOps(501)))
    }

    @Test fun sendTokenDestinationOutsideCounterpartyAtaIsMismatch() {
        val i = intent(TxKind.SEND_TOKEN, 500, bob.toBase58(), mint.toBase58(), 6)
        assertFalse(intentMatchesOps(i, tokenOps(500, dest = srcAta)))
    }

    @Test fun sendTokenWrongMintIsMismatch() {
        val i = intent(TxKind.SEND_TOKEN, 500, bob.toBase58(), mint.toBase58(), 6)
        assertFalse(intentMatchesOps(i, tokenOps(500, mintKey = me)))
    }

    @Test fun sendTokenCreateAtaForAnotherOwnerIsMismatch() {
        val i = intent(TxKind.SEND_TOKEN, 500, bob.toBase58(), mint.toBase58(), 6)
        val ops = listOf(
            Op.CreateAta(me, ata, other, mint, tokenProgram),
            Op.TokenTransfer(tokenProgram, srcAta, mint, ata, me, 500, 6),
        )
        assertFalse(intentMatchesOps(i, ops))
    }

    // ---- CLOSE_TOKEN

    @Test fun closeTokenHappyPathMatchesAndRefundToThirdPartyIsMismatch() {
        val i = intent(TxKind.CLOSE_TOKEN, 2_282_880, null, mint.toBase58(), 9)
        assertTrue(intentMatchesOps(i, listOf(Op.TokenClose(tokenProgram, srcAta, me, me))))
        assertFalse(intentMatchesOps(i, listOf(Op.TokenClose(tokenProgram, srcAta, bob, me))))
    }

    // ---- staking

    @Test fun stakeCreateHappyPathMatches() {
        val i = intent(TxKind.STAKE_CREATE, 1_000_000_000, vote.toBase58())
        val ops = listOf(
            Op.CreateAccountWithSeed(me, other, "stake0", 1_000_000_000 + 2_282_880, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeInitialize(other, me, me),
            Op.StakeDelegate(other, vote, me),
        )
        assertTrue(reconcileIntentWithOps(i, ops).toString(), intentMatchesOps(i, ops))
    }

    @Test fun stakeCreateFundedBelowDelegationIsMismatch() {
        val i = intent(TxKind.STAKE_CREATE, 1_000_000_000, vote.toBase58())
        val ops = listOf(
            Op.CreateAccountWithSeed(me, other, "stake0", 999_000_000, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeInitialize(other, me, me),
            Op.StakeDelegate(other, vote, me),
        )
        assertFalse(intentMatchesOps(i, ops))
    }

    @Test fun stakeCreateWrongValidatorIsMismatch() {
        val i = intent(TxKind.STAKE_CREATE, 1_000_000_000, vote.toBase58())
        val ops = listOf(
            Op.CreateAccountWithSeed(me, other, "stake0", 1_000_000_000 + 2_282_880, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeInitialize(other, me, me),
            Op.StakeDelegate(other, other, me),
        )
        assertFalse(intentMatchesOps(i, ops))
    }

    @Test fun stakeCreateWrongOpOrderIsMismatch() {
        val i = intent(TxKind.STAKE_CREATE, 1_000_000_000, vote.toBase58())
        val ops = listOf(
            Op.StakeDelegate(other, vote, me),
            Op.CreateAccountWithSeed(me, other, "stake0", 1_000_000_000 + 2_282_880, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeInitialize(other, me, me),
        )
        assertFalse(intentMatchesOps(i, ops))
    }

    @Test fun stakeDeactivateMatchesOnlyForOwnStaker() {
        val i = intent(TxKind.STAKE_DEACTIVATE, 1_000_000_000, null)
        assertTrue(intentMatchesOps(i, listOf(Op.StakeDeactivate(other, me))))
        assertFalse(intentMatchesOps(i, listOf(Op.StakeDeactivate(other, bob))))
    }

    @Test fun stakeWithdrawToThirdPartyIsMismatchNotAWarning() {
        // M-23: every app withdraw flow pays the wallet itself; bytes paying a third party
        // contradict the reviewed operation and must block, not warn.
        val i = intent(TxKind.STAKE_WITHDRAW, 1_000_000_000, null)
        assertTrue(intentMatchesOps(i, listOf(Op.StakeWithdraw(other, me, me, 1_000_000_000))))
        assertFalse(intentMatchesOps(i, listOf(Op.StakeWithdraw(other, bob, me, 1_000_000_000))))
        assertFalse(intentMatchesOps(i, listOf(Op.StakeWithdraw(other, me, me, 999_000_000))))
    }

    @Test fun stakeSplitMatchesOnlyWhenDestIsTheCreatedAccount() {
        val i = intent(TxKind.STAKE_SPLIT, 400_000_000, null)
        val good = listOf(
            Op.CreateAccountWithSeed(me, vote, "stake1", 2_282_880, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeSplit(other, vote, me, 400_000_000),
        )
        assertTrue(intentMatchesOps(i, good))
        val badDest = listOf(
            Op.CreateAccountWithSeed(me, vote, "stake1", 2_282_880, 200, SolanaPublicKey.fromBase58("Stake11111111111111111111111111111111111111")),
            Op.StakeSplit(other, bob, me, 400_000_000),
        )
        assertFalse(intentMatchesOps(i, badDest))
    }

    @Test fun stakeMergeMatchesOnlyForOwnStaker() {
        val i = intent(TxKind.STAKE_MERGE, 1_000_000_000, null)
        assertTrue(intentMatchesOps(i, listOf(Op.StakeMerge(other, vote, me))))
        assertFalse(intentMatchesOps(i, listOf(Op.StakeMerge(other, vote, bob))))
    }

    @Test fun privacyRingIsNotApplicable() {
        val i = intent(TxKind.PRIVACY_RING, 1_000_000, bob.toBase58())
        assertEquals(emptyList<String>(), reconcileIntentWithOps(i, emptyList()))
    }
}
