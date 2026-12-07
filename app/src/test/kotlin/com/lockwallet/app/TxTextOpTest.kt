package com.lockwallet.app

import com.lockwallet.app.ui.TxText
import com.lockwallet.app.ui.groupedAddress
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L-32: the "O que será assinado" list shows every address in full (grouped in 4s), so a lookalike address
 * sharing the first/last 4 characters with the legitimate one is distinguishable on the Review screen.
 */
class TxTextOpTest {
    private val me = SolanaPublicKey.of(ByteArray(32) { 3 })
    private val other = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val stake = SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")

    @Test fun solTransferShowsFullDestinationAddress() {
        val text = TxText.op(Op.SolTransfer(me, other, 1_000_000_000L), me)
        assertTrue(text, text.contains(groupedAddress(other.toBase58())))
        assertFalse("truncated address leaked into the op list: $text", text.contains("…"))
    }

    @Test fun stakeWithdrawToThirdPartyShowsFullAddresses() {
        val text = TxText.op(Op.StakeWithdraw(stake, other, me, 500_000_000L), me)
        assertTrue(text, text.contains(groupedAddress(stake.toBase58())))
        assertTrue(text, text.contains(groupedAddress(other.toBase58())))
        assertFalse("truncated address leaked into the op list: $text", text.contains("…"))
    }

    @Test fun stakeDelegateShowsFullStakeAndValidator() {
        val text = TxText.op(Op.StakeDelegate(stake, other, me), me)
        assertTrue(text, text.contains(groupedAddress(stake.toBase58())))
        assertTrue(text, text.contains(groupedAddress(other.toBase58())))
    }

    @Test fun ownWalletStillReadsAsYou() {
        val text = TxText.op(Op.SolTransfer(other, me, 1_000_000_000L), me)
        assertTrue(text, text.contains("você"))
        assertTrue(text, text.contains(groupedAddress(other.toBase58())))
    }
}
