package com.lockwallet.data.rpc

import java.net.URI

class PrivacyEndpointException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { ACCESS_DENIED, UNSUPPORTED, BUSY, UNREACHABLE, BAD_RESPONSE }
}

/** Read-only capability check. Mainnet genesis alone does not establish access to the SPR indexer. */
class PrivacyEndpoint(
    private val transport: RpcTransport,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun check(rpcUrl: String) {
        for (method in listOf("getShieldedTransactionsByTags", "getEncryptedUtxosByTags")) {
            val client = RpcClient(serviceUrl(rpcUrl, method), transport)
            // A fixed, public probe tag: never send the user's address, viewing key or wallet tags here.
            val params = """{"tags":["11111111111111111111111111111111"],"limit":1}"""
            var attempt = 0
            while (true) {
                try {
                    val result = J.obj(client.call(method, params, 64 * 1024))
                    val slot = J.long(J.obj(result["context"])["slot"])
                    if (slot < 0L || result["data"] !is List<*>) J.bad("invalid privacy response")
                    break
                } catch (e: RpcException) {
                    val reason = classify(e)
                    if (reason !in setOf(PrivacyEndpointException.Reason.BUSY, PrivacyEndpointException.Reason.UNREACHABLE) || attempt == 3) {
                        throw PrivacyEndpointException(reason)
                    }
                    pause(longArrayOf(250, 750, 1_500)[attempt++])
                }
            }
        }
    }

    companion object {
        /** Root RPC and /v1/spr share a key, but Solana calls must always use the root path. */
        fun rpcUrl(value: String): String? = try {
            val uri = URI(value.trim())
            val host = uri.host?.lowercase().orEmpty()
            val keys = uri.rawQuery?.split('&')?.filter { it.startsWith("api-key=") }.orEmpty()
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawFragment != null ||
                (host != "helius-rpc.com" && !host.endsWith(".helius-rpc.com")) ||
                uri.rawPath.orEmpty().trimEnd('/') !in setOf("", "/v1/spr") ||
                keys.size != 1 || keys.single().substringAfter('=').isBlank() || RpcClient.validateUrl(value.trim()) == null
            ) null else URI("https", null, host, uri.port, "/", null, null).toASCIIString() + "?" + uri.rawQuery
        } catch (_: Exception) { null }

        fun serviceUrl(value: String, method: String): String {
            require(method in setOf("getShieldedTransactionsByTags", "getEncryptedUtxosByTags"))
            val rpc = URI(requireNotNull(rpcUrl(value)))
            return rpc.resolve("/v1/spr/$method").toASCIIString() + "?" + rpc.rawQuery
        }

        private fun classify(e: RpcException): PrivacyEndpointException.Reason = when {
            e.kind == RpcException.Kind.HTTP && e.message in setOf("http 401", "http 403") -> PrivacyEndpointException.Reason.ACCESS_DENIED
            e.rpcCode in setOf(401L, 403L) -> PrivacyEndpointException.Reason.ACCESS_DENIED
            e.rpcCode == -32601L || e.kind == RpcException.Kind.HTTP && e.message == "http 404" -> PrivacyEndpointException.Reason.UNSUPPORTED
            e.kind == RpcException.Kind.RATE_LIMITED || e.rpcCode == -32603L -> PrivacyEndpointException.Reason.BUSY
            e.kind == RpcException.Kind.TRANSPORT || e.kind == RpcException.Kind.HTTP && e.message?.startsWith("http 5") == true -> PrivacyEndpointException.Reason.UNREACHABLE
            else -> PrivacyEndpointException.Reason.BAD_RESPONSE
        }
    }
}
