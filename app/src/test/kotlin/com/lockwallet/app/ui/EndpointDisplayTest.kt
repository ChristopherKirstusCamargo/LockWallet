package com.lockwallet.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** M-43: the Network screen must never render an API key carried in the endpoint URL query. */
class EndpointDisplayTest {
    @Test fun queryAndFragmentAreNeverShown() {
        assertEquals(
            "mainnet.helius-rpc.com/",
            endpointDisplayLabel("https://mainnet.helius-rpc.com/?api-key=FAKEKEY-DISPLAY-0001"),
        )
        assertEquals(
            "rpc.example.com/v1",
            endpointDisplayLabel("https://rpc.example.com/v1?token=abc#frag"),
        )
        assertEquals(
            "mainnet.helius-rpc.com/",
            endpointDisplayLabel("https://mainnet.helius-rpc.com/?api-key=FAKEKEY-DISPLAY-0001&other=2"),
        )
    }

    @Test fun plainHostsAndPathsAreUnchanged() {
        assertEquals("api.mainnet-beta.solana.com", endpointDisplayLabel("https://api.mainnet-beta.solana.com"))
        assertEquals("rpc.example.com/path", endpointDisplayLabel("https://rpc.example.com/path"))
    }

    @Test fun noKeyMaterialSurvivesInAnyLabel() {
        val labels = listOf(
            endpointDisplayLabel("https://mainnet.helius-rpc.com/?api-key=FAKEKEY-DISPLAY-0001"),
            endpointDisplayLabel("https://rpc.example.com/?api-key=FAKEKEY-DISPLAY-0001"),
        )
        for (label in labels) {
            assertFalse(label, label.contains("api-key"))
            assertFalse(label, label.contains("FAKEKEY"))
            assertFalse(label, label.contains("?"))
        }
    }
}
