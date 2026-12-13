package com.lockwallet.data.rpc

import org.junit.Assert.*
import org.junit.Test

class PrivacyEndpointTest {
    private val url = "https://mainnet.helius-rpc.com/?api-key=fixture"
    private val calls = mutableListOf<Pair<String, String>>()
    private val waits = mutableListOf<Long>()
    private fun response(body: String, result: String = """{"context":{"slot":123},"data":[]}"""): String {
        val id = Regex("\"id\":(\\d+)").find(body)!!.groupValues[1]
        return """{"jsonrpc":"2.0","id":$id,"result":$result}"""
    }
    private fun endpoint(reply: (String) -> String = { response(it) }) = PrivacyEndpoint(
        RpcTransport { u, b, _ -> calls += u to b; reply(b) }, waits::add,
    )
    private fun fails(reason: PrivacyEndpointException.Reason, block: () -> Unit) {
        try { block(); fail("accepted a failed privacy service") }
        catch (e: PrivacyEndpointException) { assertEquals(reason, e.reason); assertFalse(e.message!!.contains("fixture")) }
    }

    @Test fun checksBothActualPrivacyRoutesAndKeepsTheKeyInTheQuery() {
        endpoint().check(url)
        assertEquals(listOf("getShieldedTransactionsByTags", "getEncryptedUtxosByTags"), calls.map { (u, _) -> java.net.URI(u).path.substringAfterLast('/') })
        for ((u, body) in calls) {
            assertEquals("api-key=fixture", java.net.URI(u).rawQuery)
            assertTrue(body.contains("\"method\":\"${java.net.URI(u).path.substringAfterLast('/')}\""))
            assertTrue(body.contains("\"limit\":1"))
            assertFalse(body.contains("fixture"))
        }
        assertTrue(waits.isEmpty())
    }

    @Test fun normalizesRpcAndServicePathsWithoutDuplicatingSprOrEscapingTheKeyAgain() {
        val base = "https://mainnet.helius-rpc.com/?api-key=a%2Bb&x=1"
        assertEquals(base, PrivacyEndpoint.rpcUrl(base.replace("/?", "/v1/spr/?")))
        assertEquals("https://mainnet.helius-rpc.com/v1/spr/getEncryptedUtxosByTags?api-key=a%2Bb&x=1",
            PrivacyEndpoint.serviceUrl(base, "getEncryptedUtxosByTags"))
        for (bad in listOf("http://mainnet.helius-rpc.com/?api-key=x", "$url#fragment",
            "https://user:pass@mainnet.helius-rpc.com/?api-key=x", "$url&api-key=y",
            "https://mainnet.helius-rpc.com/other?api-key=x", "https://mainnet.helius-rpc.com.evil.org/?api-key=x")) {
            assertNull(bad, PrivacyEndpoint.rpcUrl(bad))
        }
    }

    @Test fun retriesTemporaryFailuresAndStillChecksBothMethods() {
        var attempts = 0
        endpoint { body ->
            if (attempts++ < 2) throw RpcException(RpcException.Kind.RATE_LIMITED, "rate limited")
            response(body)
        }.check(url)
        assertEquals(listOf(250L, 750L), waits)
        assertEquals(4, calls.size)
    }

    @Test fun retryBudgetIsBoundedAndNeverInventsAnEmptyBalance() {
        fails(PrivacyEndpointException.Reason.BUSY) {
            endpoint { throw RpcException(RpcException.Kind.RATE_LIMITED, "rate limited") }.check(url)
        }
        assertEquals(4, calls.size)
        assertEquals(listOf(250L, 750L, 1_500L), waits)
    }

    @Test fun deniesMissingPrivacyAccessWithoutRetryingOrExposingServerText() {
        for ((error, reason) in listOf(
            RpcException(RpcException.Kind.HTTP, "http 403") to PrivacyEndpointException.Reason.ACCESS_DENIED,
            RpcException(RpcException.Kind.RPC_ERROR, "fixture secret", -32601) to PrivacyEndpointException.Reason.UNSUPPORTED,
            RpcException(RpcException.Kind.HTTP, "http 404") to PrivacyEndpointException.Reason.UNSUPPORTED,
        )) {
            fails(reason) { endpoint { throw error }.check(url) }
        }
        assertEquals(3, calls.size)
        assertTrue(waits.isEmpty())
    }

    @Test fun rejectsMalformedOrMissingPrivateResults() {
        for (result in listOf("null", "{}", """{"context":{"slot":-1},"data":[]}""", """{"context":{"slot":123}}""")) {
            fails(PrivacyEndpointException.Reason.BAD_RESPONSE) { endpoint { response(it, result) }.check(url) }
        }
        assertTrue(waits.isEmpty())
    }
}
