package com.lockwallet.data.rpc

import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op

/**
 * M-22 — Reconciliation of the reviewed intent against the exact decoded bytes.
 *
 * The Review screen is built from the [TxIntent] (what the user typed); the custody layer signs the
 * exact message bytes. Nothing previously asserted that the two agree: a message whose decoded ops
 * moved a different amount, to a different counterparty, or with a different op sequence than the
 * operation the app builds for that kind would still be shown with the intent's hero and signed.
 *
 * [reconcileIntentWithOps] is the single choke point, pure and side-effect free so it can run in
 * [TxCoordinator.prepare] (where a mismatch makes the transaction non-signable), again in
 * [com.lockwallet.app.ChainModel.authorize]/`signAndSubmit` (a prepared transaction swapped in
 * memory after `prepare` is re-checked right before the PIN prompt and right before signing), and
 * in the Review UI (where a mismatch makes the hero derive from the bytes instead of the intent).
 *
 * It deliberately does NOT re-implement the analyzer: authority/writability/allowlist checks stay
 * in [com.lockwallet.core.solana.analyzer.TransactionAnalyzer]. This function only answers "do the
 * decoded ops implement exactly this intent?" — value, counterparty and op sequence per kind.
 *
 * Returns the list of divergences; empty means the bytes implement the intent. The strings are
 * diagnostic (for tests/logs); the user-facing text is [PrepBlocker.INTENT_MISMATCH] via TxText.
 */
fun reconcileIntentWithOps(intent: TxIntent, ops: List<Op>): List<String> {
    // PRIVACY_RING never produces a PreparedTx (separate V1 path with its own balance-delta guard).
    if (intent.kind == TxKind.PRIVACY_RING) return emptyList()
    val mismatches = mutableListOf<String>()
    // The coordinator prepends the compute budget; it is not part of the intent's op sequence.
    val valueOps = ops.filterNot { it is Op.ComputeUnitLimit || it is Op.ComputeUnitPrice }
    val me = intent.wallet

    fun counterpartyKey(): SolanaPublicKey? =
        intent.counterparty?.let { SolanaPublicKey.fromBase58OrNull(it) }

    // A counterparty that is not even a valid address can never match any decoded op.
    if (intent.counterparty != null && counterpartyKey() == null) {
        return listOf("intent.counterparty is not a valid address")
    }

    fun checkCounterparty(expected: SolanaPublicKey?, label: String) {
        val cp = counterpartyKey()
        if (cp == null) mismatches += "$label: intent.counterparty is not a valid address"
        else if (expected != cp) mismatches += "$label: decoded $expected != intent.counterparty $cp"
    }

    fun checkAmount(actual: Long?, label: String) {
        val expected = intent.amountUnits
        if (expected == null) mismatches += "$label: intent has no amount to reconcile"
        else if (actual != expected) mismatches += "$label: decoded $actual != intent amount $expected"
    }

    when (intent.kind) {
        TxKind.SEND_SOL -> {
            val transfers = valueOps.filterIsInstance<Op.SolTransfer>()
            if (transfers.size != 1 || valueOps.size != 1) {
                mismatches += "SEND_SOL: expected exactly 1 SolTransfer, decoded ${valueOps.size} value ops"
            } else {
                val t = transfers.single()
                if (t.from != me) mismatches += "SEND_SOL: transfer from ${t.from} != wallet $me"
                checkCounterparty(t.to, "SEND_SOL")
                // Sum over all SolTransfers (== the single one here): a second transfer must never hide
                // behind an equal first amount.
                val total = transfers.fold(0L) { acc, it ->
                    val v = it.lamports.coerceAtLeast(0L)
                    if (v > Long.MAX_VALUE - acc) Long.MAX_VALUE else acc + v
                }
                checkAmount(total, "SEND_SOL")
            }
        }
        TxKind.SEND_TOKEN -> {
            val transfers = valueOps.filterIsInstance<Op.TokenTransfer>()
            val atas = valueOps.filterIsInstance<Op.CreateAta>()
            if (transfers.size != 1 || valueOps.size !in 1..2 || atas.size > 1) {
                mismatches += "SEND_TOKEN: expected 1 TokenTransfer plus at most 1 CreateAta, decoded ${valueOps.size} value ops"
            } else {
                val t = transfers.single()
                if (t.owner != me) mismatches += "SEND_TOKEN: transfer owner ${t.owner} != wallet $me"
                val mint = intent.mint?.let { SolanaPublicKey.fromBase58OrNull(it) }
                if (mint == null) mismatches += "SEND_TOKEN: intent.mint is not a valid address"
                else {
                    if (t.mint != mint) mismatches += "SEND_TOKEN: decoded mint ${t.mint} != intent mint $mint"
                    if (t.decimals != intent.decimals) mismatches += "SEND_TOKEN: decoded decimals ${t.decimals} != intent decimals ${intent.decimals}"
                    val cp = counterpartyKey()
                    if (cp != null) {
                        // The transfer must land in the counterparty's associated token account.
                        val expectedAta = Pda.associatedTokenAddress(cp, mint, t.program)
                        if (t.dest != expectedAta) mismatches += "SEND_TOKEN: decoded dest ${t.dest} is not the counterparty ATA $expectedAta"
                    }
                }
                if (atas.size == 1) checkCounterparty(atas.single().owner, "SEND_TOKEN")
                if (atas.size == 1 && atas.single().ata != t.dest) {
                    mismatches += "SEND_TOKEN: CreateAta ${atas.single().ata} != transfer dest ${t.dest}"
                }
                checkAmount(t.amount, "SEND_TOKEN")
            }
        }
        TxKind.CLOSE_TOKEN -> {
            val closes = valueOps.filterIsInstance<Op.TokenClose>()
            if (closes.size != 1 || valueOps.size != 1) {
                mismatches += "CLOSE_TOKEN: expected exactly 1 TokenClose, decoded ${valueOps.size} value ops"
            } else {
                val c = closes.single()
                if (c.owner != me) mismatches += "CLOSE_TOKEN: close owner ${c.owner} != wallet $me"
                // App invariant: the rent refund returns to the wallet itself (the analyzer already
                // blocks CLOSE_TO_THIRD_PARTY; this makes a divergent close un-signable, not a warning).
                if (c.dest != me) mismatches += "CLOSE_TOKEN: refund dest ${c.dest} != wallet $me"
                // The op carries no amount: the refunded rent (intent.amountUnits) cannot be
                // reconciled from the bytes. Residual risk, documented in the M-22 report.
            }
        }
        TxKind.STAKE_CREATE -> {
            if (valueOps.size != 3 || valueOps[0] !is Op.CreateAccountWithSeed || valueOps[1] !is Op.StakeInitialize || valueOps[2] !is Op.StakeDelegate) {
                mismatches += "STAKE_CREATE: expected [CreateAccountWithSeed, StakeInitialize, StakeDelegate], decoded ${valueOps.map { it::class.simpleName }}"
            } else {
                val create = valueOps[0] as Op.CreateAccountWithSeed
                val init = valueOps[1] as Op.StakeInitialize
                val del = valueOps[2] as Op.StakeDelegate
                if (create.funder != me) mismatches += "STAKE_CREATE: funder ${create.funder} != wallet $me"
                // create.lamports == amount + rent-exempt reserve; the rent is not in the intent, so
                // only the lower bound is reconcilable here (a smaller funding than the delegation
                // can never be the reviewed operation).
                val expected = intent.amountUnits
                if (expected == null) mismatches += "STAKE_CREATE: intent has no amount to reconcile"
                else if (create.lamports < expected) mismatches += "STAKE_CREATE: funded ${create.lamports} < delegated $expected"
                if (init.stake != create.address || del.stake != create.address) {
                    mismatches += "STAKE_CREATE: stake account differs between create/initialize/delegate"
                }
                if (init.staker != me || init.withdrawer != me) mismatches += "STAKE_CREATE: stake/withdraw authority is not the wallet"
                if (del.staker != me) mismatches += "STAKE_CREATE: delegate staker ${del.staker} != wallet $me"
                checkCounterparty(del.vote, "STAKE_CREATE")
            }
        }
        TxKind.STAKE_DEACTIVATE -> {
            val ops2 = valueOps.filterIsInstance<Op.StakeDeactivate>()
            if (ops2.size != 1 || valueOps.size != 1) {
                mismatches += "STAKE_DEACTIVATE: expected exactly 1 StakeDeactivate, decoded ${valueOps.size} value ops"
            } else if (ops2.single().staker != me) {
                mismatches += "STAKE_DEACTIVATE: staker ${ops2.single().staker} != wallet $me"
            }
            // intent.amountUnits is the delegated stake shown for information; no amount is encoded
            // in a Deactivate instruction, so there is nothing to reconcile on value.
        }
        TxKind.STAKE_WITHDRAW -> {
            val ops2 = valueOps.filterIsInstance<Op.StakeWithdraw>()
            if (ops2.size != 1 || valueOps.size != 1) {
                mismatches += "STAKE_WITHDRAW: expected exactly 1 StakeWithdraw, decoded ${valueOps.size} value ops"
            } else {
                val w = ops2.single()
                if (w.withdrawer != me) mismatches += "STAKE_WITHDRAW: withdrawer ${w.withdrawer} != wallet $me"
                // App invariant (M-23): every withdraw flow pays the wallet itself. A withdraw to a
                // third party contradicts the reviewed operation and is a mismatch, not a warning.
                if (w.to != me) mismatches += "STAKE_WITHDRAW: destination ${w.to} != wallet $me"
                checkAmount(w.lamports, "STAKE_WITHDRAW")
            }
        }
        TxKind.STAKE_SPLIT -> {
            if (valueOps.size != 2 || valueOps[0] !is Op.CreateAccountWithSeed || valueOps[1] !is Op.StakeSplit) {
                mismatches += "STAKE_SPLIT: expected [CreateAccountWithSeed, StakeSplit], decoded ${valueOps.map { it::class.simpleName }}"
            } else {
                val create = valueOps[0] as Op.CreateAccountWithSeed
                val split = valueOps[1] as Op.StakeSplit
                if (create.funder != me) mismatches += "STAKE_SPLIT: funder ${create.funder} != wallet $me"
                if (split.staker != me) mismatches += "STAKE_SPLIT: split staker ${split.staker} != wallet $me"
                if (split.dest != create.address) mismatches += "STAKE_SPLIT: split dest ${split.dest} != created account ${create.address}"
                checkAmount(split.lamports, "STAKE_SPLIT")
            }
        }
        TxKind.STAKE_MERGE -> {
            val ops2 = valueOps.filterIsInstance<Op.StakeMerge>()
            if (ops2.size != 1 || valueOps.size != 1) {
                mismatches += "STAKE_MERGE: expected exactly 1 StakeMerge, decoded ${valueOps.size} value ops"
            } else if (ops2.single().staker != me) {
                mismatches += "STAKE_MERGE: staker ${ops2.single().staker} != wallet $me"
            }
            // StakeMerge carries no amount: the merged source balance (intent.amountUnits) cannot be
            // reconciled from the bytes. Residual risk, documented in the M-22 report.
        }
        TxKind.PRIVACY_RING -> { /* handled above: never a PreparedTx */ }
    }
    return mismatches
}

/** True when the decoded ops implement exactly the reviewed intent. */
fun intentMatchesOps(intent: TxIntent, ops: List<Op>): Boolean = reconcileIntentWithOps(intent, ops).isEmpty()
