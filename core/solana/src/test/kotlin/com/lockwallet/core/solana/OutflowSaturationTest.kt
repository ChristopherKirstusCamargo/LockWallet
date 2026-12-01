package com.lockwallet.core.solana

import com.lockwallet.core.solana.analyzer.Analysis
import com.lockwallet.core.solana.analyzer.Op
import org.junit.Assert.assertEquals
import org.junit.Test

class OutflowSaturationTest {
    @Test fun out01ExplicitOutflowLamportsSaturatesWithoutOverflow() {
        val a = SolanaPublicKey.of(ByteArray(32) { 1 })
        val b = SolanaPublicKey.of(ByteArray(32) { 2 })
        val ops = listOf(
            Op.SolTransfer(a, b, Long.MAX_VALUE - 10L),
            Op.SolTransfer(a, b, 100L),
        )
        val analysis = Analysis(message = null, messageBytes = ByteArray(1), ops = ops, findings = emptyList())
        assertEquals(Long.MAX_VALUE, analysis.explicitOutflowLamports)
    }
}
