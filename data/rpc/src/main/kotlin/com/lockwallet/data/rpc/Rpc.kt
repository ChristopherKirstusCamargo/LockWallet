package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.tx.Blockhash
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class RpcException(val kind: Kind, message: String, val rpcCode: Long? = null) : Exception(message) {
    enum class Kind { TRANSPORT, HTTP, RATE_LIMITED, RPC_ERROR, MALFORMED, WRONG_NETWORK }
}

/** Pluggable DNS resolver so custom RPC endpoints validate resolved IPs and pin the socket without TOCTOU. */
fun interface DnsResolver {
    fun resolve(host: String): List<InetAddress>
    companion object {
        val SYSTEM = DnsResolver { host -> InetAddress.getAllByName(host).toList() }
    }
}

/** JSON-RPC POST. Production: [HttpsRpcTransport]; tests inject a fake. */
fun interface RpcTransport {
    fun post(url: String, body: String, maxBytes: Int): String
}

/**
 * HTTPS only (no cleartext anywhere: network security config + this check), no redirects, no cookies, neutral
 * User-Agent, bounded body, no retries here (callers decide). Only public data (addresses, signed
 * transactions) is ever sent — never seeds or keys (spec §12.1).
 *
 * Anti-DNS-rebinding & socket pinning (R2):
 *  1. Resolves all A/AAAA records via [dns], rejects the endpoint if ANY resolved IP is disallowed
 *     (loopback, private, link-local, CGNAT, ULA, multicast, documentation, IPv4-mapped, NAT64), and retains
 *     the complete ordered list of approved public IPs for failover.
 *  2. Opens the TCP + TLS connection directly through [PinnedIpSslSocketFactory] rather than delegating to
 *     `HttpsURLConnection` (which performs a second unvalidated DNS lookup on Android before calling
 *     `createSocket(Socket, ...)`). Every [SSLSocketFactory] overload enforces the approved IP set, SNI,
 *     HTTPS endpoint identification, and standard X.509 [HostnameVerifier].
 */
class HttpsRpcTransport(
    private val timeoutMs: Int = 12_000,
    private val dns: DnsResolver = DnsResolver.SYSTEM,
    private val sslSocketFactoryProvider: () -> SSLSocketFactory = { HttpsURLConnection.getDefaultSSLSocketFactory() },
    private val hostnameVerifierProvider: () -> HostnameVerifier = { HttpsURLConnection.getDefaultHostnameVerifier() },
    private val totalDeadlineMs: Int = maxOf(timeoutMs * 3, 30_000),
) : RpcTransport {
    private val pinnedSessionIps = ConcurrentHashMap<String, Set<String>>()

    fun clearPinnedHosts() = pinnedSessionIps.clear()

    private fun addrKey(addr: InetAddress): String =
        addr.address.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun validateResolvedHost(url: String): List<InetAddress> {
        val validUrl = RpcClient.validateUrl(url) ?: throw RpcException(RpcException.Kind.TRANSPORT, "bad url")
        val uri = try { URI(validUrl) } catch (_: Exception) { throw RpcException(RpcException.Kind.TRANSPORT, "bad url") }
        val host = uri.host?.removePrefix("[")?.removeSuffix("]") ?: throw RpcException(RpcException.Kind.TRANSPORT, "bad host")
        val resolved = try { dns.resolve(host) } catch (_: Exception) { throw RpcException(RpcException.Kind.TRANSPORT, "dns failed") }
        if (resolved.isEmpty() || resolved.any { RpcClient.isDisallowedAddress(it) }) {
            throw RpcException(RpcException.Kind.TRANSPORT, "disallowed rpc address")
        }
        val seen = HashSet<String>()
        val uniqueApproved = resolved.filter { seen.add(addrKey(it)) }
        if (uniqueApproved.isEmpty()) throw RpcException(RpcException.Kind.TRANSPORT, "dns empty")

        val defaultHosts = setOf("api.mainnet-beta.solana.com", "solana-rpc.publicnode.com")
        val normHost = host.lowercase().trimEnd('.')
        if (normHost !in defaultHosts && !normHost.endsWith(".helius-rpc.com") && normHost != "helius-rpc.com") {
            val currentSet = uniqueApproved.map(::addrKey).toSet()
            val prev = pinnedSessionIps.putIfAbsent(normHost, currentSet)
            if (prev != null) {
                val intersection = uniqueApproved.filter { addrKey(it) in prev }
                if (intersection.isEmpty()) {
                    throw RpcException(RpcException.Kind.TRANSPORT, "custom rpc dns changed mid-session")
                }
                return intersection
            }
        }
        return uniqueApproved
    }

    override fun post(url: String, body: String, maxBytes: Int): String {
        val validUrl = RpcClient.validateUrl(url) ?: throw RpcException(RpcException.Kind.TRANSPORT, "bad url")
        val approvedIps = validateResolvedHost(validUrl)
        val uri = try { URI(validUrl) } catch (_: Exception) { throw RpcException(RpcException.Kind.TRANSPORT, "bad url") }
        val rawHost = uri.host?.removePrefix("[")?.removeSuffix("]") ?: throw RpcException(RpcException.Kind.TRANSPORT, "bad host")
        val port = if (uri.port > 0) uri.port else 443
        val hostHeader = if (uri.port > 0 && uri.port != 443) "${uri.host}:${uri.port}" else uri.host
        val requestTarget = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?')
                append(uri.rawQuery)
            }
        }
        val payload = body.toByteArray(Charsets.UTF_8)
        val factory = PinnedIpSslSocketFactory(
            delegate = sslSocketFactoryProvider(),
            sniHost = rawHost,
            approvedAddresses = approvedIps,
            connectTimeoutMs = timeoutMs,
            hostnameVerifier = hostnameVerifierProvider(),
        )
        try {
            val deadlineNs = System.nanoTime() + totalDeadlineMs.toLong() * 1_000_000L
            factory.createSocket(rawHost, port).use { sock ->
                sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
                val reqHeader = buildString {
                    append("POST ").append(requestTarget).append(" HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("User-Agent: LockWallet\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Accept: application/json\r\n")
                    append("Accept-Encoding: identity\r\n")
                    append("Connection: close\r\n")
                    append("Content-Length: ").append(payload.size).append("\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                val out = sock.getOutputStream()
                out.write(reqHeader)
                out.write(payload)
                out.flush()

                val input = sock.getInputStream()
                sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
                val statusLine = readAsciiHeaderLine(input, 4096)
                    ?: throw RpcException(RpcException.Kind.TRANSPORT, "empty http response")
                val statusParts = statusLine.split(' ', limit = 3)
                if (statusParts.size < 2 || !statusParts[0].startsWith("HTTP/1.")) {
                    throw RpcException(RpcException.Kind.HTTP, "invalid status line")
                }
                val code = statusParts[1].toIntOrNull()
                    ?: throw RpcException(RpcException.Kind.HTTP, "invalid status code")
                if (code == 429) throw RpcException(RpcException.Kind.RATE_LIMITED, "rate limited")

                var contentLength: Long = -1L
                var chunked = false
                var headerBytes = statusLine.length
                while (true) {
                    sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
                    val line = readAsciiHeaderLine(input, 8192)
                        ?: throw RpcException(RpcException.Kind.HTTP, "truncated http headers")
                    if (line.isEmpty()) break
                    headerBytes += line.length
                    if (headerBytes > 32_768) throw RpcException(RpcException.Kind.MALFORMED, "headers too large")
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase()
                        val value = line.substring(colon + 1).trim()
                        if (name == "content-length") {
                            val parsedLen = value.toLongOrNull()
                            if (parsedLen == null || parsedLen < 0L) {
                                throw RpcException(RpcException.Kind.MALFORMED, "bad content-length")
                            }
                            contentLength = parsedLen
                        } else if (name == "transfer-encoding" && value.lowercase().contains("chunked")) {
                            chunked = true
                        } else if (name == "content-encoding" && value.lowercase() != "identity") {
                            throw RpcException(RpcException.Kind.MALFORMED, "unexpected content-encoding")
                        }
                    }
                }
                if (code in 300..399) throw RpcException(RpcException.Kind.HTTP, "redirects disallowed ($code)")
                if (contentLength > maxBytes.toLong()) {
                    throw RpcException(RpcException.Kind.MALFORMED, "response too large")
                }
                val bodyBytes = when {
                    chunked -> readChunkedBody(input, maxBytes, sock, deadlineNs)
                    contentLength >= 0L -> readFixedBody(input, contentLength.toInt(), sock, deadlineNs)
                    else -> readBoundedToEof(input, maxBytes, sock, deadlineNs)
                }
                val text = String(bodyBytes, Charsets.UTF_8)
                if (code != 200 && !text.contains("\"jsonrpc\"")) {
                    throw RpcException(RpcException.Kind.HTTP, "http $code")
                }
                return text
            }
        } catch (e: RpcException) {
            throw e
        } catch (_: Exception) {
            throw RpcException(RpcException.Kind.TRANSPORT, "network error")
        }
    }

    private fun remainingSoTimeoutMs(deadlineNs: Long): Int {
        val remNs = deadlineNs - System.nanoTime()
        if (remNs <= 0L) throw RpcException(RpcException.Kind.TRANSPORT, "response deadline exceeded")
        val remMs = (remNs / 1_000_000L).coerceAtLeast(1L)
        return minOf(remMs, timeoutMs.toLong()).toInt()
    }

    private fun readAsciiHeaderLine(input: InputStream, maxLen: Int): String? {
        val buf = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (sawAny) String(buf.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r') else null
            sawAny = true
            if (b == '\n'.code) {
                return String(buf.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
            }
            if (buf.size() >= maxLen) throw RpcException(RpcException.Kind.MALFORMED, "header line too long")
            buf.write(b)
        }
    }

    internal fun readFixedBody(
        input: InputStream,
        expectedBytes: Int,
        sock: Socket? = null,
        deadlineNs: Long? = null,
    ): ByteArray {
        // RT-N04: allocate incrementally in bounded chunks rather than pre-allocating expectedBytes up front.
        val out = ByteArrayOutputStream(minOf(expectedBytes, 8192))
        val buf = ByteArray(8192)
        var remaining = expectedBytes
        while (remaining > 0) {
            if (sock != null && deadlineNs != null) sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) throw EOFException("truncated http body")
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun readBoundedToEof(
        input: InputStream,
        maxBytes: Int,
        sock: Socket? = null,
        deadlineNs: Long? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            if (sock != null && deadlineNs != null) sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw RpcException(RpcException.Kind.MALFORMED, "response too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun readChunkedBody(
        input: InputStream,
        maxBytes: Int,
        sock: Socket? = null,
        deadlineNs: Long? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            if (sock != null && deadlineNs != null) sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
            val sizeLine = readAsciiHeaderLine(input, 256)
                ?: throw EOFException("truncated chunk header")
            val hexPart = sizeLine.substringBefore(';').trim()
            val chunkSize = hexPart.toLongOrNull(16)
                ?: throw RpcException(RpcException.Kind.MALFORMED, "invalid chunk size")
            if (chunkSize < 0L || out.size().toLong() + chunkSize > maxBytes.toLong()) {
                throw RpcException(RpcException.Kind.MALFORMED, "response too large")
            }
            if (chunkSize == 0L) {
                // Consume trailing CRLF / optional trailers cleanly.
                while (true) {
                    if (sock != null && deadlineNs != null) sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
                    val trailer = readAsciiHeaderLine(input, 1024) ?: break
                    if (trailer.isEmpty()) break
                }
                return out.toByteArray()
            }
            val chunk = readFixedBody(input, chunkSize.toInt(), sock, deadlineNs)
            out.write(chunk)
            if (sock != null && deadlineNs != null) sock.soTimeout = remainingSoTimeoutMs(deadlineNs)
            val crlf = readAsciiHeaderLine(input, 16)
            if (crlf == null || crlf.isNotEmpty()) {
                throw RpcException(RpcException.Kind.MALFORMED, "missing chunk terminator")
            }
        }
    }
}

/**
 * Connects TCP strictly to [approvedAddresses] (with ordered multi-IP failover and zero second DNS lookup)
 * and enforces the same IP + state + SNI + X.509 hostname verification across all [SSLSocketFactory] overloads (R2).
 */
internal class PinnedIpSslSocketFactory(
    private val delegate: SSLSocketFactory,
    val sniHost: String,
    val approvedAddresses: List<InetAddress>,
    private val connectTimeoutMs: Int,
    private val hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
) : SSLSocketFactory() {
    init {
        require(sniHost.isNotBlank()) { "sniHost required" }
        require(approvedAddresses.isNotEmpty()) { "approvedAddresses required" }
        require(approvedAddresses.none { RpcClient.isDisallowedAddress(it) }) { "disallowed IP in approvedAddresses" }
    }

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    fun isApprovedAddress(addr: InetAddress?): Boolean =
        addr != null &&
            !RpcClient.isDisallowedAddress(addr) &&
            approvedAddresses.any { it.address.contentEquals(addr.address) }

    private fun validateRequestedHost(host: String?) {
        if (host == null) return
        val clean = host.removePrefix("[").removeSuffix("]").trimEnd('.')
        if (!clean.equals(sniHost, ignoreCase = true)) {
            throw IOException("TLS host mismatch: expected $sniHost, got $clean")
        }
    }

    private fun completeTlsHandshake(ssl: SSLSocket): SSLSocket {
        try {
            ssl.soTimeout = connectTimeoutMs
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                runCatching { serverNames = listOf(SNIHostName(sniHost)) }
            }
            ssl.startHandshake()
            if (!hostnameVerifier.verify(sniHost, ssl.session)) {
                throw SSLPeerUnverifiedException("hostname verification failed for $sniHost")
            }
            return ssl
        } catch (e: IOException) {
            runCatching { ssl.close() }
            throw e
        } catch (t: Throwable) {
            runCatching { ssl.close() }
            throw IOException("TLS handshake failed", t)
        }
    }

    private fun openPinned(
        port: Int,
        localAddress: InetAddress? = null,
        localPort: Int = 0,
        specificTarget: InetAddress? = null,
    ): Socket {
        val tlsPort = if (port > 0) port else 443
        val candidates = if (specificTarget != null) {
            if (!isApprovedAddress(specificTarget)) {
                throw IOException("target IP is not in the approved set")
            }
            listOf(specificTarget)
        } else {
            approvedAddresses
        }
        var lastError: IOException? = null
        for (addr in candidates) {
            if (!isApprovedAddress(addr)) {
                throw IOException("disallowed or unapproved IP")
            }
            val raw = Socket()
            try {
                if (localAddress != null || localPort > 0) {
                    raw.bind(InetSocketAddress(localAddress, localPort))
                }
                raw.connect(InetSocketAddress(addr, tlsPort), connectTimeoutMs)
                val wrapped = delegate.createSocket(raw, sniHost, tlsPort, true)
                val ssl = wrapped as? SSLSocket ?: run {
                    runCatching { wrapped.close() }
                    throw IOException("delegate did not return SSLSocket")
                }
                return completeTlsHandshake(ssl)
            } catch (e: IOException) {
                runCatching { raw.close() }
                lastError = e
            } catch (t: Throwable) {
                runCatching { raw.close() }
                lastError = IOException("pinned connect failed", t)
            }
        }
        throw lastError ?: IOException("unable to connect to any approved IP")
    }

    override fun createSocket(): Socket =
        throw IOException("unconnected SSLSocket is disallowed; connect through approved IPs")

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket {
        if (s == null) throw IOException("underlying socket is null")
        if (s.isClosed || !s.isConnected) {
            if (autoClose) runCatching { s.close() }
            throw IOException("underlying socket must be open and connected")
        }
        val remote = (s.remoteSocketAddress as? InetSocketAddress)?.address ?: s.inetAddress
        if (!isApprovedAddress(remote)) {
            if (autoClose) runCatching { s.close() }
            throw IOException("underlying socket remote IP is unapproved or disallowed")
        }
        try {
            validateRequestedHost(host)
        } catch (e: IOException) {
            if (autoClose) runCatching { s.close() }
            throw e
        }
        val tlsPort = if (port > 0) port else (if (s.port > 0) s.port else 443)
        val wrapped = delegate.createSocket(s, sniHost, tlsPort, autoClose)
        val ssl = wrapped as? SSLSocket ?: run {
            if (autoClose) runCatching { wrapped.close() }
            throw IOException("delegate did not return SSLSocket")
        }
        return completeTlsHandshake(ssl)
    }

    override fun createSocket(host: String?, port: Int): Socket {
        validateRequestedHost(host)
        return openPinned(port)
    }

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket {
        validateRequestedHost(host)
        return openPinned(port, localHost, localPort)
    }

    override fun createSocket(host: InetAddress?, port: Int): Socket {
        val target = host ?: throw IOException("target InetAddress is null")
        return openPinned(port, specificTarget = target)
    }

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket {
        val target = address ?: throw IOException("target InetAddress is null")
        return openPinned(port, localAddress, localPort, specificTarget = target)
    }
}

/** Carries the `context.slot` reported alongside an on-chain RPC value for temporal reconciliation (AS-2). */
data class RpcSnapshot<out T>(val slot: Long?, val value: T)

data class AccountData(val address: SolanaPublicKey, val lamports: Long, val owner: SolanaPublicKey, val executable: Boolean, private val raw: ByteArray) {
    val data: ByteArray get() = raw.copyOf()
    override fun equals(other: Any?) = other is AccountData &&
        other.address == address && other.lamports == lamports && other.owner == owner &&
        other.executable == executable && other.raw.contentEquals(raw)
    override fun hashCode() = 31 * (31 * (31 * address.hashCode() + lamports.hashCode()) + owner.hashCode()) + raw.contentHashCode()
}
data class LatestBlockhash(val blockhash: Blockhash, val lastValidBlockHeight: Long)
data class SimulationResult(val err: String?, val logs: List<String>, val unitsConsumed: Long?, val accounts: List<AccountData?>)
data class SignatureStatus(val slot: Long, val err: String?, val confirmationStatus: String?)
data class SignatureInfo(val signature: String, val slot: Long, val err: String?, val blockTime: Long?, val confirmationStatus: String?)
data class TokenBalanceChange(val mint: String, val owner: String?, val preUnits: Long, val postUnits: Long, val decimals: Int)
data class TransactionDetail(val fee: Long, val err: String?, val blockTime: Long?, val accountKeys: List<String>, val preBalances: List<Long>, val postBalances: List<Long>, val tokenChanges: List<TokenBalanceChange>)
/** One `epochCredits` entry from getVoteAccounts: credits earned in [epoch] = [credits] − [previous]. */
data class EpochCredit(val epoch: Long, val credits: Long, val previous: Long) { val earned: Long get() = credits - previous }

data class ValidatorInfo(val vote: SolanaPublicKey, val node: SolanaPublicKey, val commission: Int, val activatedStake: Long, val lastVote: Long, val delinquent: Boolean,
    /** Last (≤ 10) entries of on-chain vote credits; empty if the node omitted them. */
    val epochCredits: List<EpochCredit> = emptyList(),
    /** On-chain inflation-reward commission in basis points (newer nodes); null if not reported. */
    val commissionBps: Int? = null)
data class EpochInfo(val epoch: Long, val slotIndex: Long, val slotsInEpoch: Long, val absoluteSlot: Long, val blockHeight: Long)
/** [validatorPpb]: annual inflation paid to validators and their delegators, in parts per billion of total supply. */
data class InflationRate(val validatorPpb: Long, val epoch: Long)
data class InflationReward(val epoch: Long, val amount: Long, val postBalance: Long, val commission: Int?)

/** Typed JSON-RPC client for one endpoint. Blocking: call off the main thread. */
class RpcClient(val url: String, private val transport: RpcTransport) {
    private var id = 0L
    private val b64 = Base64.getDecoder()

    fun call(method: String, params: String = "[]", maxBytes: Int = 512 * 1024): Any? {
        val reqId = synchronized(this) { ++id }
        val body = """{"jsonrpc":"2.0","id":$reqId,"method":"$method","params":$params}"""
        val text = transport.post(url, body, maxBytes)
        val root = try { J.obj(MiniJson.parse(text)) } catch (e: MiniJson.JsonException) { throw RpcException(RpcException.Kind.MALFORMED, "bad json") }
        // A reply for another request (proxy cache, confused or hostile node) is never used.
        val rid = (root["id"] as? MiniJson.Num)?.text
        if (rid != null && rid != reqId.toString()) throw RpcException(RpcException.Kind.MALFORMED, "response id mismatch")
        if (rid == null && root["error"] == null) throw RpcException(RpcException.Kind.MALFORMED, "response without id")
        root["error"]?.let { e ->
            val eo = J.obj(e)
            val code = (eo["code"] as? MiniJson.Num)?.text?.toLongOrNull()
            val msg = (eo["message"] as? String)?.take(300) ?: "rpc error"
            if (code == 429L) throw RpcException(RpcException.Kind.RATE_LIMITED, msg, code)
            throw RpcException(RpcException.Kind.RPC_ERROR, msg, code)
        }
        if ("result" !in root) J.bad("no result")
        return root["result"]
    }

    private fun value(r: Any?): Any? = J.obj(r)["value"]
    private fun contextSlot(r: Any?): Long? = (J.obj(r)["context"] as? Map<*, *>)?.get("slot")?.let { J.longOrNull(it) }
    private fun minSlotOpt(minContextSlot: Long?): String = if (minContextSlot != null && minContextSlot > 0L) ""","minContextSlot":$minContextSlot""" else ""
    private fun q(k: SolanaPublicKey) = JsonOut.str(k.toBase58())

    fun getGenesisHash(): String = J.str(call("getGenesisHash"))
    fun getBalance(k: SolanaPublicKey): Long = getBalanceSnapshot(k).value
    fun getBalanceSnapshot(k: SolanaPublicKey, minContextSlot: Long? = null): RpcSnapshot<Long> {
        val r = call("getBalance", """[${q(k)},{"commitment":"confirmed"${minSlotOpt(minContextSlot)}}]""")
        return RpcSnapshot(contextSlot(r), J.long(value(r)))
    }
    fun getLatestBlockhash(): LatestBlockhash {
        val v = J.obj(value(call("getLatestBlockhash", """[{"commitment":"confirmed"}]""")))
        // A blockhash that is not 32 Base58 bytes is a malformed reply (RpcException), never an unchecked crash.
        val bh = try { Blockhash.fromBase58(J.str(v["blockhash"])) } catch (_: IllegalArgumentException) { J.bad("blockhash") }
        return LatestBlockhash(bh, J.long(v["lastValidBlockHeight"]))
    }
    /** Whether the node still accepts [bh] (used to confirm an expiry with evidence). */
    fun isBlockhashValid(bh: com.lockwallet.core.solana.tx.Blockhash): Boolean =
        J.bool(value(call("isBlockhashValid", """[${JsonOut.str(bh.toBase58())},{"commitment":"confirmed"}]""")))
    fun getBlockHeight(): Long = J.long(call("getBlockHeight", """[{"commitment":"confirmed"}]"""))
    /**
     * Block height for blockhash-expiry decisions. Some public endpoints answer getBlockHeight with the slot
     * (found live on Mainnet: ~22 M above the real height), which would make every fresh blockhash look expired.
     * The lower of getBlockHeight and getEpochInfo.blockHeight is used: a lower height only delays an "expired"
     * verdict (never authorises a resend early), and it keeps sending possible through such an endpoint.
     */
    fun blockHeightForExpiry(): Long {
        val h = getBlockHeight()
        val e = runCatching { getEpochInfo().blockHeight }.getOrNull()?.takeIf { it > 0L } ?: return h
        return minOf(h, e)
    }
    fun getSlot(): Long = J.long(call("getSlot", """[{"commitment":"finalized"}]"""))
    /** Unix seconds of a block; null when the node no longer has it. */
    fun getBlockTime(slot: Long): Long? = J.longOrNull(call("getBlockTime", "[$slot]"))
    fun getFeeForMessage(message: ByteArray): Long? =
        J.longOrNull(value(call("getFeeForMessage", """[${JsonOut.str(Base64.getEncoder().encodeToString(message))},{"commitment":"confirmed"}]""")))
    fun getMinimumBalanceForRentExemption(size: Long): Long = J.long(call("getMinimumBalanceForRentExemption", """[$size,{"commitment":"confirmed"}]"""))
    fun getStakeMinimumDelegation(): Long = J.long(value(call("getStakeMinimumDelegation", """[{"commitment":"confirmed"}]""")))

    fun simulate(tx: ByteArray, watch: List<SolanaPublicKey>): SimulationResult = simulateSnapshot(tx, watch).value
    fun simulateSnapshot(tx: ByteArray, watch: List<SolanaPublicKey>, minContextSlot: Long? = null): RpcSnapshot<SimulationResult> {
        val accts = watch.joinToString(",") { q(it) }
        val r = call("simulateTransaction", """[${JsonOut.str(Base64.getEncoder().encodeToString(tx))},{"encoding":"base64","sigVerify":false,"replaceRecentBlockhash":false,"commitment":"confirmed"${minSlotOpt(minContextSlot)},"accounts":{"encoding":"base64","addresses":[$accts]}}]""")
        val v = J.obj(value(r))
        val logs = (v["logs"] as? List<*>)?.map { J.str(it).take(400) }?.take(200) ?: emptyList()
        val rawAccounts = v["accounts"] as? List<*>
        // More (or fewer) accounts than requested is a malformed answer, never an index crash.
        if (rawAccounts != null && rawAccounts.size != watch.size) J.bad("simulation account count")
        val accounts = rawAccounts?.mapIndexed { i, a -> a?.let { account(watch[i], it) } } ?: emptyList()
        return RpcSnapshot(contextSlot(r), SimulationResult(v["err"]?.let { errText(it) }, logs, J.longOrNull(v["unitsConsumed"]), accounts))
    }

    /** Sends exact signed bytes. Preflight on (simulation at the node too); retries are ours (same bytes only). */
    fun sendTransaction(tx: ByteArray): String = J.str(call("sendTransaction",
        """[${JsonOut.str(Base64.getEncoder().encodeToString(tx))},{"encoding":"base64","skipPreflight":false,"preflightCommitment":"confirmed","maxRetries":0}]"""))

    fun getSignatureStatuses(sigs: List<String>, searchHistory: Boolean): List<SignatureStatus?> {
        val v = J.arr(value(call("getSignatureStatuses", """[[${sigs.joinToString(",") { JsonOut.str(it) }}],{"searchTransactionHistory":$searchHistory}]""")))
        if (v.size != sigs.size) J.bad("status count")
        return v.map { s -> s?.let { val o = J.obj(it); SignatureStatus(J.long(o["slot"]), o["err"]?.let { e -> errText(e) }, o["confirmationStatus"] as? String) } }
    }

    fun getSignaturesForAddress(k: SolanaPublicKey, limit: Int = 25): List<SignatureInfo> =
        J.arr(call("getSignaturesForAddress", """[${q(k)},{"limit":$limit,"commitment":"confirmed"}]""")).map {
            val o = J.obj(it)
            val sig = J.str(o["signature"])
            if (!Cluster.isSafeBase58Token(sig)) J.bad("signature")
            SignatureInfo(sig, J.long(o["slot"]), o["err"]?.let { e -> errText(e) }, J.longOrNull(o["blockTime"]), o["confirmationStatus"] as? String)
        }

    fun getTransaction(sig: String): TransactionDetail? {
        val r = call("getTransaction", """[${JsonOut.str(sig)},{"encoding":"json","commitment":"confirmed","maxSupportedTransactionVersion":1}]""", 1024 * 1024) ?: return null
        val o = J.obj(r); val meta = J.obj(o["meta"]); val msg = J.obj(J.obj(o["transaction"])["message"])
        val staticKeys = J.arr(msg["accountKeys"]).map { J.str(it) }
        val loaded = meta["loadedAddresses"]?.let { J.obj(it) }
        val loadedWritable = loaded?.get("writable")?.let { J.arr(it).map { key -> J.str(key) } }.orEmpty()
        val loadedReadonly = loaded?.get("readonly")?.let { J.arr(it).map { key -> J.str(key) } }.orEmpty()
        val keys = staticKeys + loadedWritable + loadedReadonly
        if (keys.isEmpty() || keys.distinct().size != keys.size) J.bad("account keys")
        fun bal(n: String): List<Long> = J.arr(meta[n]).map {
            J.long(it).also { value -> if (value < 0L) J.bad("negative balance") }
        }
        fun tok(n: String) = (meta[n] as? List<*>)?.map { t ->
            val to = J.obj(t); val ui = J.obj(to["uiTokenAmount"])
            val rawIndex = J.long(to["accountIndex"])
            if (rawIndex !in 0 until keys.size.toLong()) J.bad("token account index")
            val amount = J.str(ui["amount"]).toLongOrNull() ?: J.bad("amount")
            val decimals = J.long(ui["decimals"])
            if (amount < 0L || decimals !in 0..255) J.bad("token balance")
            Triple(rawIndex.toInt(), to, amount) to decimals.toInt()
        } ?: emptyList()
        val preBalances = bal("preBalances")
        val postBalances = bal("postBalances")
        if (preBalances.size != keys.size || postBalances.size != keys.size) J.bad("transaction balance count")
        val pre = tok("preTokenBalances"); val post = tok("postTokenBalances")
        val idx = (pre.map { it.first.first } + post.map { it.first.first }).toSet()
        val changes = idx.map { i ->
            val a = pre.firstOrNull { it.first.first == i }; val b = post.firstOrNull { it.first.first == i }
            val src = (b ?: a)!!
            TokenBalanceChange(J.str(src.first.second["mint"]), src.first.second["owner"] as? String, a?.first?.third ?: 0, b?.first?.third ?: 0, src.second)
        }
        val fee = J.long(meta["fee"])
        if (fee < 0L) J.bad("negative transaction fee")
        return TransactionDetail(fee, meta["err"]?.let { errText(it) }, J.longOrNull(o["blockTime"]), keys, preBalances, postBalances, changes)
    }

    /** Recent per-slot minimum priority fees (micro-lamports per CU) for transactions locking [writable]. */
    fun getRecentPrioritizationFees(writable: List<SolanaPublicKey>): List<Long> {
        require(writable.size <= 128)
        return J.arr(call("getRecentPrioritizationFees", "[[${writable.joinToString(",") { q(it) }}]]")).take(300).map { J.long(J.obj(it)["prioritizationFee"]) }
    }

    fun getAccountInfo(k: SolanaPublicKey): AccountData? = getAccountInfoSnapshot(k).value
    fun getAccountInfoSnapshot(k: SolanaPublicKey, minContextSlot: Long? = null): RpcSnapshot<AccountData?> {
        val r = call("getAccountInfo", """[${q(k)},{"encoding":"base64","commitment":"confirmed"${minSlotOpt(minContextSlot)}}]""")
        return RpcSnapshot(contextSlot(r), value(r)?.let { account(k, it) })
    }

    /**
     * Accounts in request order. Sent in batches of [MULTIPLE_ACCOUNTS_BATCH]: the public fallback endpoint
     * (PublicNode) rejects more than 10 keys per call, so larger requests used to fail exactly when the primary was
     * rate-limited and the fallback was needed (found by the live Mainnet gate).
     */
    fun getMultipleAccounts(keys: List<SolanaPublicKey>): List<AccountData?> = getMultipleAccountsSnapshot(keys).value
    fun getMultipleAccountsSnapshot(keys: List<SolanaPublicKey>, minContextSlot: Long? = null): RpcSnapshot<List<AccountData?>> {
        if (keys.isEmpty()) return RpcSnapshot(null, emptyList())
        require(keys.size <= 100)
        var minSlotSeen: Long? = null
        val list = keys.chunked(MULTIPLE_ACCOUNTS_BATCH).flatMap { batch ->
            val r = call("getMultipleAccounts", """[[${batch.joinToString(",") { q(it) }}],{"encoding":"base64","commitment":"confirmed"${minSlotOpt(minContextSlot)}}]""", 4 * 1024 * 1024)
            contextSlot(r)?.let { s -> minSlotSeen = if (minSlotSeen == null) s else minOf(minSlotSeen!!, s) }
            val v = J.arr(value(r))
            if (v.size != batch.size) J.bad("account count")
            v.mapIndexed { i, a -> a?.let { account(batch[i], it) } }
        }
        return RpcSnapshot(minSlotSeen, list)
    }

    fun getTokenAccountsByOwner(owner: SolanaPublicKey, program: SolanaPublicKey): List<AccountData> =
        J.arr(value(call("getTokenAccountsByOwner", """[${q(owner)},{"programId":${q(program)}},{"encoding":"base64","commitment":"confirmed"}]""", 4 * 1024 * 1024))).map {
            val o = J.obj(it); account(SolanaPublicKey.fromBase58(J.str(o["pubkey"])), o["account"])
        }

    /** Stake accounts whose withdrawer is [withdrawer] (memcmp at offset 44 of StakeStateV2). */
    fun getStakeAccountsByWithdrawer(stakeProgram: SolanaPublicKey, withdrawer: SolanaPublicKey): List<AccountData> =
        J.arr(call("getProgramAccounts", """[${q(stakeProgram)},{"encoding":"base64","commitment":"confirmed","filters":[{"dataSize":200},{"memcmp":{"offset":44,"bytes":${q(withdrawer)}}}]}]""", 4 * 1024 * 1024)).map {
            val o = J.obj(it); account(SolanaPublicKey.fromBase58(J.str(o["pubkey"])), o["account"])
        }

    fun getVoteAccounts(): List<ValidatorInfo> {
        val r = J.obj(call("getVoteAccounts", """[{"commitment":"confirmed","keepUnstakedDelinquents":false}]""", 24 * 1024 * 1024))
        fun list(n: String, delinquent: Boolean) = J.arr(r[n]).map {
            val o = J.obj(it)
            val commission = J.long(o["commission"]).toInt(); if (commission > 100) J.bad("commission")
            if (commission < 0) J.bad("commission")
            // Optional fields: absent ⇒ unknown; present but malformed ⇒ the whole answer is rejected (strict parser).
            // Real mainnet answers contain sentinel rows ([u64::MAX, u64::MAX, u64::MAX]) on some vote accounts; a row
            // must be well-formed JSON (3 unsigned integers) but rows that don't fit (saturated) are dropped, never
            // used: the whole list must not fail because one delinquent validator carries a sentinel (found in 5.0).
            val credits = (o["epochCredits"]?.let { J.arr(it) } ?: emptyList()).mapNotNull { e ->
                val t = J.arr(e); if (t.size != 3) J.bad("epochCredits")
                val r = Triple(J.longSat(t[0]), J.longSat(t[1]), J.longSat(t[2]))
                if (r.first == Long.MAX_VALUE || r.second == Long.MAX_VALUE || r.third == Long.MAX_VALUE) null
                else EpochCredit(r.first, r.second, r.third)
            }.takeLast(10)
            val bps = J.longOrNull(o["inflationRewardsCommissionBps"])?.also { if (it !in 0..10_000) J.bad("commissionBps") }?.toInt()
            ValidatorInfo(SolanaPublicKey.fromBase58(J.str(o["votePubkey"])), SolanaPublicKey.fromBase58(J.str(o["nodePubkey"])),
                commission, J.longSat(o["activatedStake"]), J.long(o["lastVote"]), delinquent, credits, bps)
        }
        return list("current", false) + list("delinquent", true)
    }

    /** Current annual inflation rates (fractions of total supply); only the validator share is used. */
    fun getInflationRate(): InflationRate {
        val o = J.obj(call("getInflationRate"))
        return InflationRate(J.fractionPpb(o["validator"]), J.long(o["epoch"]))
    }

    /** Total SOL supply in lamports (the non-circulating account list is never requested). */
    fun getSupply(): Long {
        val v = J.obj(value(call("getSupply", """[{"commitment":"confirmed","excludeNonCirculatingAccountsList":true}]""")))
        return J.long(v["total"])
    }

    fun getEpochInfo(): EpochInfo {
        val o = J.obj(call("getEpochInfo", """[{"commitment":"confirmed"}]"""))
        return EpochInfo(J.long(o["epoch"]), J.long(o["slotIndex"]), J.long(o["slotsInEpoch"]), J.long(o["absoluteSlot"]), J.long(o["blockHeight"]))
    }

    fun getInflationReward(keys: List<SolanaPublicKey>, epoch: Long): List<InflationReward?> {
        if (keys.isEmpty()) return emptyList()
        val v = J.arr(call("getInflationReward", """[[${keys.joinToString(",") { q(it) }}],{"epoch":$epoch,"commitment":"confirmed"}]"""))
        if (v.size != keys.size) J.bad("reward count")
        return v.map { x -> x?.let { val o = J.obj(it); InflationReward(J.long(o["epoch"]), J.long(o["amount"]), J.long(o["postBalance"]), J.longOrNull(o["commission"])?.toInt()) } }
    }

    private fun account(k: SolanaPublicKey, v: Any?): AccountData {
        val o = J.obj(v)
        val d = J.arr(o["data"]); if (d.size != 2 || d[1] != "base64") J.bad("encoding")
        val raw = try { b64.decode(J.str(d[0])) } catch (_: IllegalArgumentException) { J.bad("base64") }
        return AccountData(k, J.long(o["lamports"]), SolanaPublicKey.fromBase58(J.str(o["owner"])), J.bool(o["executable"]), raw)
    }

    /** Compact, bounded text for an RPC `err` value (shown to the user as technical detail). */
    private fun errText(e: Any?): String = when (e) {
        is String -> e
        is Map<*, *> -> e.entries.joinToString(",") { "${it.key}:${errText(it.value)}" }
        is List<*> -> e.joinToString(",") { errText(it) }
        is MiniJson.Num -> e.text
        null -> "null"
        else -> e.toString()
    }.take(200)

    companion object {
        /** Largest getMultipleAccounts batch every default endpoint accepts. */
        const val MULTIPLE_ACCOUNTS_BATCH = 10
        /** Syntax-only check for user-provided endpoints. Network identity is checked separately (genesis). */
        fun validateUrl(input: String): String? {
            val t = input.trim()
            if (t.length > 512 || !t.startsWith("https://")) return null
            val u = try { URI(t) } catch (_: Exception) { return null }
            val host = u.host?.removePrefix("[")?.removeSuffix("]")?.lowercase() ?: return null
            if (u.scheme != "https" || u.rawUserInfo != null || u.rawFragment != null ||
                u.port !in -1..65535 || isLocalHost(host) || isPrivateIpLiteral(host)
            ) return null
            if (t.any { it.isWhitespace() || it.code > 0x7e }) return null
            return t
        }

        private fun isLocalHost(host: String): Boolean {
            val h = host.trimEnd('.')
            return h.isEmpty() || h == "localhost" || h.endsWith(".localhost") ||
                h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".home.arpa")
        }

        /** True when [address] is loopback, private, link-local, CGNAT, documentation, multicast, or IPv4-mapped/NAT64 special-use. */
        fun isDisallowedAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress
            ) return true
            val bytes = address.address
            if (bytes.size == 4) {
                val a = bytes[0].toInt() and 0xff
                val b = bytes[1].toInt() and 0xff
                val c = bytes[2].toInt() and 0xff
                return a == 0 || a == 10 || a == 127 || a >= 224 ||
                    (a == 100 && b in 64..127) ||
                    (a == 169 && b == 254) ||
                    (a == 172 && b in 16..31) ||
                    (a == 192 && b == 0 && (c == 0 || c == 2)) ||
                    (a == 192 && b == 168) ||
                    (a == 198 && (b in 18..19 || (b == 51 && c == 100))) ||
                    (a == 203 && b == 0 && c == 113)
            }
            if (bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xff
                val b1 = bytes[1].toInt() and 0xff
                // fc00::/7 (ULA), fe80::/10 (link-local), ff00::/8 (multicast)
                if ((b0 and 0xfe) == 0xfc || (b0 == 0xfe && (b1 and 0xc0) == 0x80) || b0 == 0xff) return true
                // 2001:db8::/32 documentation
                if (b0 == 0x20 && b1 == 0x01 && (bytes[2].toInt() and 0xff) == 0x0d && (bytes[3].toInt() and 0xff) == 0xb8) return true
                // IPv4-mapped ::ffff:x.x.x.x or IPv4-compatible ::x.x.x.x
                val allZeroPrefix10 = (0 until 10).all { bytes[it] == 0.toByte() }
                if (allZeroPrefix10 && (
                        (bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()) ||
                            (bytes[10] == 0.toByte() && bytes[11] == 0.toByte())
                        )
                ) {
                    return isDisallowedAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
                }
                // NAT64 well-known prefix 64:ff9b::/96
                if (b0 == 0x00 && b1 == 0x64 && (bytes[2].toInt() and 0xff) == 0xff && (bytes[3].toInt() and 0xff) == 0x9b &&
                    (4 until 12).all { bytes[it] == 0.toByte() }
                ) {
                    return isDisallowedAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
                }
            }
            return false
        }

        /** Reject private/special-use IP literals at syntax validation time; DNS names are resolved and pinned in [HttpsRpcTransport]. */
        private fun isPrivateIpLiteral(host: String): Boolean {
            val numeric = host.contains(':') || host.matches(Regex("[0-9.]+")) ||
                host.matches(Regex("(?i)(0x[0-9a-f]+|[0-9a-f]+\\.[0-9a-f.]+)"))
            if (!numeric) return false
            val address = try { InetAddress.getByName(host) } catch (_: Exception) { return true }
            return isDisallowedAddress(address)
        }
    }
}
