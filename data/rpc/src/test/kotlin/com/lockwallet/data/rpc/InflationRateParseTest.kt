package com.lockwallet.data.rpc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class InflationRateParseTest {
    private fun num(t: String) = MiniJson.Num(t)

    @Test fun acceptsPlainAndExponentFractionsExactly() {
        assertEquals(41_800_000L, J.fractionPpb(num("0.0418")))
        assertEquals(50_000_000L, J.fractionPpb(num("5e-2")))
        assertEquals(0L, J.fractionPpb(num("0")))
        assertEquals(1_000_000_000L, J.fractionPpb(num("1.0")))
    }

    @Test fun rejectsNegativeHugeOrNonNumericValues() {
        for (bad in listOf("-0.1", "1.5", "1e400", "NaN", "0x1", "", "1".repeat(40))) {
            assertThrows(RpcException::class.java) { J.fractionPpb(num(bad)) }
        }
        assertThrows(RpcException::class.java) { J.fractionPpb("0.04") }
    }
}
