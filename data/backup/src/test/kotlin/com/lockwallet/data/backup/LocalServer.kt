package com.lockwallet.data.backup

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

/** Recorded request seen by the local test server. */
internal class Seen(val method: String, val path: String, val query: String?, val headers: Map<String, String>, val body: ByteArray)

internal class Reply(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
    companion object {
        fun json(status: Int, s: String, headers: Map<String, String> = emptyMap()) =
            Reply(status, s.toByteArray(), headers + ("Content-Type" to "application/json"))
    }
}

/** Loopback HTTP server (JDK built-in). Handler returns the reply for each request. */
internal class LocalServer(handler: (Seen) -> Reply) : AutoCloseable {
    val seen = mutableListOf<Seen>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.createContext("/") { ex ->
            val h = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }
            val s = Seen(ex.requestMethod, ex.requestURI.rawPath, ex.requestURI.rawQuery, h, ex.requestBody.readBytes())
            synchronized(seen) { seen += s }
            val r = try { handler(s) } catch (e: Throwable) { Reply(500) }
            r.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            if (r.body.isEmpty()) ex.sendResponseHeaders(r.status, -1)
            else { ex.sendResponseHeaders(r.status, r.body.size.toLong()); ex.responseBody.use { it.write(r.body) } }
            ex.close()
        }
        server.start()
    }

    val port: Int get() = server.address.port
    val base: String get() = "http://127.0.0.1:$port"
    fun http() = SecureHttp(OriginPolicy.loopbackForTests(port), 3_000, 3_000)
    override fun close() = server.stop(0)
}
