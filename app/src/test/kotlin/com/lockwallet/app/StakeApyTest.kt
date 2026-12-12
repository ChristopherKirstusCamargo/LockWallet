package com.lockwallet.app

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.ValidatorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.XVIII: estimated APY only from live on-chain inputs, and the simple view's top-5 ordering. */
class StakeApyTest {
    private fun v(e: CuratedValidator, commission: Int, stake: Long) =
        ValidatorInfo(SolanaPublicKey.fromBase58(e.vote), SolanaPublicKey.fromBase58(e.node), commission, stake, 1, false)

    private val live = Curated.LIST.take(6).map { v(it, 0, 100_000_000_000_000_000L) } // 600M SOL staked in total

    @Test fun networkApyIsInflationTimesSupplyOverActiveStake() {
        // 4.2 % validator inflation, 1B SOL supply, 600M SOL staked ⇒ 7.0 %.
        val apy = Curated.networkApy(0.042, 1_000_000_000_000_000_000L, live)!!
        assertEquals(0.07, apy, 1e-9)
    }

    @Test fun missingOrImplausibleInputsNeverProduceAFigure() {
        assertNull(Curated.networkApy(null, 1L, live))
        assertNull(Curated.networkApy(0.042, null, live))
        assertNull(Curated.networkApy(0.0, 1_000_000_000_000_000_000L, live))
        assertNull(Curated.networkApy(0.9, 1_000_000_000_000_000_000L, live))
        assertNull(Curated.networkApy(Double.NaN, 1_000_000_000_000_000_000L, live))
        assertNull("stake above supply is hostile data", Curated.networkApy(0.042, 1_000L, live))
        assertNull(Curated.networkApy(0.042, 1_000_000_000_000_000_000L, emptyList()))
        assertNull(Curated.apy(null, CuratedView(Curated.LIST[0], live[0], CuratedStatus.OK, 0, 1.0, 1.0)))
    }

    @Test fun netApySubtractsCommissionAndPerformance() {
        val e = Curated.LIST[0]
        assertEquals(0.063, Curated.apy(0.07, CuratedView(e, live[0], CuratedStatus.OK, 1_000, null, null))!!, 1e-9)
        assertEquals(0.0567, Curated.apy(0.07, CuratedView(e, live[0], CuratedStatus.OK, 1_000, 0.9, 0.81))!!, 1e-9)
        assertEquals(0.0665, Curated.apy(0.07, v(e, 5, 1))!!, 1e-9)
    }

    @Test fun simpleViewShowsTheFiveBestPickableEntriesFirst() {
        val views = Curated.LIST.take(6).mapIndexed { i, e ->
            CuratedView(e, live[i], if (i == 0) CuratedStatus.COMMISSION_UP else CuratedStatus.OK, i * 100, 1.0, 1.0 - i * 0.01)
        }
        val top = Curated.top(views, 0.07)
        assertEquals(5, top.size)
        assertTrue("a non-pickable entry is never offered", top.none { it.status == CuratedStatus.COMMISSION_UP })
        assertEquals(views.drop(1).map { it.entry.name }, top.map { it.entry.name })
        val yields = top.map { Curated.apy(0.07, it)!! }
        assertEquals(yields.sortedDescending(), yields)
        // Offline: same order from the on-chain return index alone.
        assertEquals(top.map { it.entry.name }, Curated.top(views, null).map { it.entry.name })
    }
}
