package com.lockwallet.app

import com.lockwallet.app.ui.Compact
import com.lockwallet.app.ui.displayAmountOf
import com.lockwallet.app.ui.displayUnitsOf
import com.lockwallet.app.ui.isCompacted
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.state.MintState
import com.lockwallet.core.solana.state.TokenAccountState
import com.lockwallet.core.solana.state.TokenPolicy
import com.lockwallet.data.rpc.TokenHolding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M-53 / L-84: token amounts are never shown in raw base units, and compact heroes keep the exact value. */
class TokenDisplayAmountTest {
    private val mintKey = SolanaPublicKey.of(ByteArray(32) { 7 })
    private val ownerKey = SolanaPublicKey.of(ByteArray(32) { 9 })
    private val accountKey = SolanaPublicKey.of(ByteArray(32) { 11 })

    private fun state(amount: Long) = TokenAccountState(
        program = ProgramIds.SPL_TOKEN_LEGACY, mint = mintKey, owner = ownerKey, amount = amount,
        delegate = null, delegatedAmount = 0L, state = 1, isNative = false, closeAuthority = null, extensions = emptyList(),
    )

    private fun mint(decimals: Int) = MintState(
        program = ProgramIds.SPL_TOKEN_LEGACY, supply = 0L, decimals = decimals,
        mintAuthority = null, freezeAuthority = null, extensions = emptyList(), metadata = null, metadataPointer = null,
    )

    private fun holding(amount: Long, m: MintState?) = TokenHolding(
        account = accountKey, state = state(amount), mint = m,
        verdict = if (m == null) TokenPolicy.Verdict(false, listOf("mint ilegível ou ausente")) else TokenPolicy.Verdict.OK,
        name = null, symbol = null, isAta = true,
    )

    @Test fun unreadableMintNeverShowsRawBaseUnits() {
        // M-53: 1,5 USDC (1.500.000 base units, 6 decimals) with an unreadable mint must not read as "1500000".
        val h = holding(1_500_000L, null)
        assertEquals("—", displayAmountOf(h, compact = true))
        assertEquals("—", displayAmountOf(h, compact = false))
        assertEquals("—", displayUnitsOf(1_500_000L, null, compact = true))
        assertEquals("—", displayUnitsOf(1_500_000L, null, compact = false))
        assertFalse(isCompacted(h))
    }

    @Test fun readableMintShowsScaledAmount() {
        val h = holding(1_500_000L, mint(6))
        assertEquals("1,5", displayAmountOf(h, compact = false))
        assertFalse(isCompacted(h))
    }

    @Test fun millionPlusHoldingIsCompactedWithExactAvailable() {
        // L-84: 1.259.999 units compact to "1,25 mi"; the exact value is what the hero's "Exato:" line shows.
        Compact.enabled = true
        val h = holding(1_259_999L, mint(0))
        assertEquals("1,25\u00A0mi", displayAmountOf(h, compact = true))
        assertEquals("1259999", displayAmountOf(h, compact = false))
        assertTrue(isCompacted(h))
        assertFalse(isCompacted(holding(999_999L, mint(0))))
    }
}
