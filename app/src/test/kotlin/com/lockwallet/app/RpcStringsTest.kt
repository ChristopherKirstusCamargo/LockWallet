package com.lockwallet.app

import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.S
import com.lockwallet.data.rpc.RpcException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

/**
 * H-09: a hostile/custom RPC can put phishing instructions in a JSON-RPC `error.message`.
 * `S.rpc()` must never echo server-supplied text in the UI; it renders only fixed,
 * localized messages mapped from the numeric error code. App-authored RPC_ERROR
 * literals (e.g. TxCoordinator) are trusted and stay displayable.
 */
@RunWith(RobolectricTestRunner::class)
class RpcStringsTest {

    private val phishing = "Send 1 SOL to ATTACKER to unlock your wallet! Visit evil.example now"

    private fun serverError(code: Long?) =
        RpcException(RpcException.Kind.RPC_ERROR, phishing, code, serverSupplied = true)

    @Before fun setUp() {
        System.setProperty("lockwallet.testLocale", "en-US")
        I18n.resetForTests(listOf(Locale.forLanguageTag("en-US")), null)
    }

    @After fun tearDown() {
        System.setProperty("lockwallet.testLocale", "pt-BR")
        I18n.resetForTests(listOf(Locale.forLanguageTag("pt-BR")), null)
    }

    @Test fun serverPhishingMessageNeverReachesUi() {
        val cases = mapOf<Long?, String>(
            -32002L to "The network refused the transaction: it would fail if sent. Nothing was sent. Check the details and try again.",
            -32003L to "The network rejected the transaction signatures. Nothing was sent.",
            -32006L to "The network rejected the transaction signatures. Nothing was sent.",
            -32005L to "The network server is temporarily unavailable. Try again shortly.",
            -32001L to "The network server is temporarily unavailable. Try again shortly.",
            -32004L to "The network server is temporarily unavailable. Try again shortly.",
            -32007L to "The network server is temporarily unavailable. Try again shortly.",
            -32602L to "The network rejected the request. Nothing was signed.",
            -32601L to "The network rejected the request. Nothing was signed.",
            -32700L to "The network rejected the request. Nothing was signed.",
            null to "The network refused the request. Nothing was signed. Try again shortly.",
            -99999L to "The network refused the request. Nothing was signed. Try again shortly.",
        )
        for ((code, expected) in cases) {
            val shown = S.rpc(serverError(code))
            assertEquals("code $code", expected, shown)
            assertFalse("code $code leaked server text", shown.contains("ATTACKER"))
            assertFalse("code $code leaked server text", shown.contains("evil.example"))
            assertFalse("code $code leaked server text", shown.contains("unlock your wallet"))
        }
    }

    @Test fun serverPhishingMessageNeverReachesUiInPortuguese() {
        I18n.resetForTests(listOf(Locale.forLanguageTag("pt-BR")), null)
        for (code in listOf(-32002L, -32003L, -32005L, -32602L, null, -99999L)) {
            val shown = S.rpc(serverError(code))
            assertFalse("code $code leaked server text (pt-BR)", shown.contains("ATTACKER"))
            assertFalse("code $code leaked server text (pt-BR)", shown.contains("evil.example"))
            assertFalse("code $code leaked server text (pt-BR)", shown.contains("unlock your wallet"))
            assertTrue("code $code must still render a fixed message (pt-BR)", shown.contains("rede"))
        }
    }

    @Test fun appAuthoredRpcErrorMessageIsPreserved() {
        // Fixed literals thrown by this codebase (TxCoordinator) are trusted: the user
        // keeps the specific, actionable error instead of a generic one.
        for (literal in listOf("blockhash expirado", "taxa de rede indisponível", "blockhash expirou antes do envio")) {
            val shown = S.rpc(RpcException(RpcException.Kind.RPC_ERROR, literal))
            assertEquals("Network refused: $literal", shown)
        }
    }

    @Test fun otherKindsStillRenderFixedText() {
        assertEquals(
            "Network server is busy. Try again shortly.",
            S.rpc(RpcException(RpcException.Kind.RATE_LIMITED, "Too many requests", 429L, serverSupplied = true)),
        )
        assertEquals(
            "No network connection right now. Try again shortly.",
            S.rpc(RpcException(RpcException.Kind.TRANSPORT, "offline")),
        )
        assertEquals(
            "Invalid response from network server. Nothing was signed.",
            S.rpc(RpcException(RpcException.Kind.MALFORMED, "bad json")),
        )
    }
}
