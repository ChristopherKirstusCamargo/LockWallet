package com.lockwallet.data.rpc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H-09: a hostile/custom RPC can put phishing instructions in a JSON-RPC `error.message`.
 * The server text must be flagged as server-supplied and sanitized at capture, so the UI
 * can refuse to echo it (see `RpcStringsTest` in :app). These tests cover the capture side.
 */
class RpcServerErrorTest {

    private fun clientReturning(body: String) = RpcClient(FakeRpc.A) { _, _, _ -> body }

    private fun errorBody(code: Long, message: String?): String {
        val msg = if (message == null) "" else ""","message":${JsonOut.str(message)}"""
        return """{"jsonrpc":"2.0","id":1,"error":{"code":$code$msg}}"""
    }

    private fun capture(code: Long, message: String?): RpcException {
        val c = clientReturning(errorBody(code, message))
        return try {
            c.getBlockHeight()
            throw AssertionError("expected RpcException for code $code")
        } catch (e: RpcException) {
            e
        }
    }

    @Test fun phishingServerMessageIsFlaggedAndSanitized() {
        val phishing = "Send 1 SOL to ATTACKER to unlock your wallet!\nVisit evil.example now\u202e"
        val e = capture(-32002L, phishing)
        assertEquals(RpcException.Kind.RPC_ERROR, e.kind)
        assertEquals(-32002L, e.rpcCode)
        assertTrue("server text must be flagged server-supplied", e.serverSupplied)
        val msg = e.message!!
        assertFalse("no newlines may survive sanitization", msg.contains('\n'))
        assertFalse("no control chars may survive sanitization", msg.any { it < ' ' || it == '\u007f' })
        assertFalse("no bidi overrides may survive sanitization", msg.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        assertTrue("sanitized text is kept for diagnostics", msg.contains("ATTACKER"))
    }

    @Test fun longServerMessageIsTruncated() {
        val e = capture(-32602L, "x".repeat(400))
        assertTrue(e.serverSupplied)
        assertTrue("server message must be truncated to 300 chars", e.message!!.length <= 300)
    }

    @Test fun rateLimitedServerErrorIsFlagged() {
        val e = capture(429L, "Too many requests")
        assertEquals(RpcException.Kind.RATE_LIMITED, e.kind)
        assertEquals(429L, e.rpcCode)
        assertTrue(e.serverSupplied)
    }

    @Test fun missingServerMessageDefaults() {
        val e = capture(-32603L, null)
        assertEquals(RpcException.Kind.RPC_ERROR, e.kind)
        assertTrue(e.serverSupplied)
        assertEquals("rpc error", e.message)
    }

    @Test fun sanitizeServerTextStripsControlsAndCollapsesWhitespace() {
        assertEquals("a b c", sanitizeServerText("a\nb\t\rc"))
        assertEquals("a b", sanitizeServerText("  a\u202e  b  "))
        assertEquals("", sanitizeServerText("\n\t\r"))
        assertEquals("x".repeat(300), sanitizeServerText("x".repeat(400)))
    }
}
