package com.lockwallet.data.rpc

import com.lockwallet.core.solana.SolanaPublicKey

/**
 * Solana Network Manager: Mainnet only for production transactions. Devnet/Testnet identifiers remain solely
 * to recognise and reject endpoints that report another genesis hash.
 */
/**
 * Solana clusters known by genesis hash. Since 2.0.0 the app runs on Mainnet only (ADR 0020): Devnet/Testnet stay
 * here solely so a custom endpoint that points at them is recognised and refused (and for unit-test fixtures);
 * they have no endpoint, no faucet and cannot be selected by the app.
 */
enum class Cluster(val label: String, val genesisHash: String, val defaultUrl: String?, val defaultSecondaryUrl: String?) {
    MAINNET("Solana", "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d", MAINNET_PRIMARY, MAINNET_SECONDARY),
    DEVNET("Devnet", "EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG", null, null),
    TESTNET("Testnet", "4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY", null, null),
    ;
    /** Only Mainnet can be used for real transactions. */
    val usable: Boolean get() = this == MAINNET

    fun explorerTx(signature: String): String? =
        if (usable && isSafeBase58Token(signature)) "https://explorer.solana.com/tx/$signature" else null
    fun explorerAddress(address: String): String? =
        if (usable && isSafeBase58Token(address)) "https://explorer.solana.com/address/$address" else null

    companion object {
        private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        internal fun isSafeBase58Token(s: String): Boolean = s.length in 1..128 && s.all { it in BASE58 }
        fun byGenesis(g: String): Cluster? = entries.firstOrNull { it.genesisHash == g }
    }
}

/** Default public endpoints (no API key, no account): Solana Foundation + PublicNode as independent fallback. */
const val MAINNET_PRIMARY = "https://api.mainnet-beta.solana.com"
const val MAINNET_SECONDARY = "https://solana-rpc.publicnode.com"

/** Selected network: primary endpoint plus an optional secondary used for fallback, broadcast and reconciliation. */
data class NetworkConfig(val cluster: Cluster, val primaryUrl: String, val secondaryUrl: String?) {
    companion object {
        fun preset(c: Cluster) = NetworkConfig(c, requireNotNull(c.defaultUrl) { "cluster has no endpoint" }, c.defaultSecondaryUrl)
        val MAINNET_DEFAULT: NetworkConfig get() = preset(Cluster.MAINNET)
    }

    /**
     * Never prints the full URL: a custom endpoint may carry an API key in the query (`?api-key=`),
     * and the data-class `toString()` would otherwise leak it into any log line that interpolates
     * the config (M-43). Equality, `hashCode` and `copy` are unaffected.
     */
    override fun toString(): String {
        fun redacted(url: String?) = url?.substringBefore('?')?.substringBefore('#')
        return "NetworkConfig(cluster=$cluster, primaryUrl=${redacted(primaryUrl)}, secondaryUrl=${redacted(secondaryUrl)})"
    }
}

/** Outcome of probing a custom endpoint before it is saved. */
sealed interface EndpointCheck {
    data object Ok : EndpointCheck
    data object BadUrl : EndpointCheck
    data object Unreachable : EndpointCheck
    data class OtherNetwork(val genesis: String, val known: Cluster?) : EndpointCheck
}

class NetworkManager(config: NetworkConfig, private val transport: RpcTransport, private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
                     private val sleeper: (Long) -> Unit = { Thread.sleep(it) }) {
    companion object {
        const val RATE_LIMIT_BACKOFF_MS = 900L
        const val RATE_LIMIT_RETRIES = 3
        const val GENESIS_REVERIFY_MS = 60_000L
        /** Maximum allowed divergence between primary and secondary finalized block clocks (seconds). */
        const val MAX_CLOCK_DIVERGENCE_SEC = 600L
        /** Maximum allowed slot gap when cross-checking confirmed state across two independent RPCs. */
        const val MAX_SNAPSHOT_SLOT_DELTA = 150L

        private val TWO_LABEL_CC_TLDS = setOf("com.br", "org.br", "net.br", "co.uk", "org.uk", "com.au", "co.jp", "co.in")

        /** Canonical lowercase host stripped of trailing dots and IPv6 brackets. */
        fun canonicalHost(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val u = try { java.net.URI(url.trim()) } catch (_: Exception) { return null }
            return u.host?.removePrefix("[")?.removeSuffix("]")?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        }

        private fun registrableBase(host: String): String {
            val parts = host.split('.').filter { it.isNotEmpty() }
            if (parts.size <= 2) return host
            val tail2 = parts.takeLast(2).joinToString(".")
            return if (tail2 in TWO_LABEL_CC_TLDS && parts.size >= 3) parts.takeLast(3).joinToString(".") else tail2
        }

        /**
         * True only when [urlA] and [urlB] belong to genuinely distinct hosts/domains (rejects identical hosts,
         * trailing-dot/case variations, and subdomains sharing the same registrable domain such as rpc1.evil.com / rpc2.evil.com).
         */
        fun areIndependentEndpoints(urlA: String?, urlB: String?): Boolean {
            val a = canonicalHost(urlA) ?: return false
            val b = canonicalHost(urlB) ?: return false
            if (a == b || a.endsWith(".$b") || b.endsWith(".$a")) return false
            val labelsA = a.count { it == '.' } + 1
            val labelsB = b.count { it == '.' } + 1
            if (labelsA >= 3 || labelsB >= 3) {
                if (registrableBase(a) == registrableBase(b)) return false
            }
            return true
        }
    }
    @Volatile var config: NetworkConfig = config
        private set
    private val verified = HashMap<String, Long>()

    /**
     * V-16 NTPR (red team 5.6.0, nota 3,0): a fallback endpoint IS configured but is NOT independent of the
     * (custom) primary — same host or registrable domain — so [secondaryOrNull] silently ignores it and the
     * wallet loses double evidence for expiry and UNKNOWN records. The settings screen warns the user instead
     * of leaving the degradation silent.
     */
    val secondarySuppressedByPrimary: Boolean
        get() = config.secondaryUrl != null && !areIndependentEndpoints(config.primaryUrl, config.secondaryUrl)

    /**
     * RT-N01: true when at least one configured endpoint is a built-in public Mainnet anchor rather than
     * two user-supplied custom endpoints (which could be controlled by a single operator).
     */
    fun usesBuiltInAnchor(): Boolean {
        val builtInHosts = setOf(canonicalHost(MAINNET_PRIMARY), canonicalHost(MAINNET_SECONDARY))
        return canonicalHost(config.primaryUrl) in builtInHosts ||
            canonicalHost(config.secondaryUrl) in builtInHosts
    }

    fun select(c: NetworkConfig) {
        config = c
        if (transport is HttpsRpcTransport) transport.clearPinnedHosts()
        synchronized(verified) { verified.clear() }
    }

    /** Probe a URL for [cluster]: HTTPS syntax, reachable, and genesis hash equal to the cluster's. */
    fun check(url: String, cluster: Cluster): EndpointCheck {
        val u = RpcClient.validateUrl(url) ?: return EndpointCheck.BadUrl
        val g = try { RpcClient(u, transport).getGenesisHash() } catch (_: RpcException) { return EndpointCheck.Unreachable }
        return if (g == cluster.genesisHash) EndpointCheck.Ok else EndpointCheck.OtherNetwork(g.take(64), Cluster.byGenesis(g))
    }

    /** Client for the primary endpoint, genesis-verified (re-checked every minute). */
    fun primary(): RpcClient = verifiedClient(config.primaryUrl)
    /**
     * Anti-coercion network clock in epoch milliseconds (LW-RT-03):
     *  - Requires TWO independent, genesis-verified endpoints ([primary] and [secondaryOrNull]) on distinct hosts/domains.
     *  - Both endpoints must return positive finalized block times within [MAX_CLOCK_DIVERGENCE_SEC].
     *  - Fails closed if either endpoint is missing/unreachable or if their clocks diverge.
     *  - Returns the earlier (`min`) of the two validated timestamps so a malicious node cannot advance cooldowns.
     */
    fun networkTimeMs(): Long {
        if (!areIndependentEndpoints(config.primaryUrl, config.secondaryUrl)) {
            throw RpcException(RpcException.Kind.WRONG_NETWORK, "endpoints de tempo não são independentes")
        }
        val pTime = runCatching { primary().let { c -> c.getBlockTime(c.getSlot()) } }.getOrNull()?.takeIf { it > 0L }
            ?: throw RpcException(RpcException.Kind.TRANSPORT, "horário primário da rede indisponível")
        val sClient = secondaryOrNull()
            ?: throw RpcException(RpcException.Kind.TRANSPORT, "horário secundário independente indisponível")
        val sTime = runCatching { sClient.let { c -> c.getBlockTime(c.getSlot()) } }.getOrNull()?.takeIf { it > 0L }
            ?: throw RpcException(RpcException.Kind.TRANSPORT, "horário secundário da rede indisponível")
        if (kotlin.math.abs(pTime - sTime) > MAX_CLOCK_DIVERGENCE_SEC) {
            throw RpcException(RpcException.Kind.MALFORMED, "horários da rede divergentes")
        }
        return minOf(pTime, sTime) * 1000L
    }

    fun secondaryOrNull(): RpcClient? {
        val sec = config.secondaryUrl ?: return null
        if (!areIndependentEndpoints(config.primaryUrl, sec)) return null
        return try { verifiedClient(sec) } catch (_: RpcException) { null }
    }

    /**
     * Slot-aware dual-RPC verification (AS-2): queries both independent genesis-verified endpoints at identical
     * `"confirmed"` commitment, reconciles transient 1–few-slot lag via `minContextSlot` (bounded to 1 retry),
     * rejects excessive slot gaps (> [MAX_SNAPSHOT_SLOT_DELTA]), and fails closed on any material disagreement.
     */
    fun <T> readVerified(fetch: (RpcClient, Long?) -> RpcSnapshot<T>, equalsValue: (T, T) -> Boolean = { a, b -> a == b }): T {
        val pClient = primary()
        val sClient = secondaryOrNull()
            ?: throw RpcException(RpcException.Kind.TRANSPORT, "independent RPC unavailable")
        var pSnap = fetch(pClient, null)
        var sSnap = fetch(sClient, null)
        val pSlot0 = pSnap.slot
        val sSlot0 = sSnap.slot
        if (!equalsValue(pSnap.value, sSnap.value) && pSlot0 != null && sSlot0 != null && pSlot0 != sSlot0 &&
            kotlin.math.abs(pSlot0 - sSlot0) <= MAX_SNAPSHOT_SLOT_DELTA
        ) {
            val targetSlot = maxOf(pSlot0, sSlot0)
            if (pSlot0 < targetSlot) pSnap = runCatching { fetch(pClient, targetSlot) }.getOrDefault(pSnap)
            else sSnap = runCatching { fetch(sClient, targetSlot) }.getOrDefault(sSnap)
        }
        val ps = pSnap.slot
        val ss = sSnap.slot
        if (ps != null && ss != null && kotlin.math.abs(ps - ss) > MAX_SNAPSHOT_SLOT_DELTA) {
            throw RpcException(RpcException.Kind.MALFORMED, "independent RPC slots too far apart")
        }
        if (!equalsValue(pSnap.value, sSnap.value)) {
            throw RpcException(RpcException.Kind.MALFORMED, "independent RPC snapshots disagree")
        }
        return pSnap.value
    }

    fun getBalanceVerified(key: SolanaPublicKey): Long =
        readVerified({ c, minSlot -> c.getBalanceSnapshot(key, minSlot) })

    fun getAccountInfoVerified(key: SolanaPublicKey): AccountData? =
        readVerified({ c, minSlot -> c.getAccountInfoSnapshot(key, minSlot) })

    /**
     * Security-sensitive account read: both independently configured, genesis-verified RPCs must return
     * byte-for-byte identical account snapshots (with bounded `minContextSlot` reconciliation for slot lag).
     */
    fun getMultipleAccountsVerified(keys: List<SolanaPublicKey>): List<AccountData?> {
        if (keys.isEmpty()) return emptyList()
        return readVerified({ c, minSlot -> c.getMultipleAccountsSnapshot(keys, minSlot) })
    }

    /**
     * Read path: runs [block] on the primary; on any failure except a wrong-network endpoint it falls back to the
     * (genesis-verified) secondary — public endpoints rate-limit and block some methods, and a garbled answer from
     * one node must not stop the app. When the primary is rate-limited and the fallback cannot answer, it retries the
     * primary with a short bounded backoff.
     * Never used for sendTransaction (see [broadcastClients]).
     */
    fun <T> withFallback(block: (RpcClient) -> T): T {
        val first = try { return block(primary()) } catch (e: RpcException) { if (e.kind == RpcException.Kind.WRONG_NETWORK) throw e; e }
        val s = secondaryOrNull() ?: return retryAfterRateLimit(first, block)
        return try { block(s) } catch (e2: RpcException) {
            if (e2.kind == RpcException.Kind.WRONG_NETWORK) throw e2
            if (e2.kind == RpcException.Kind.RATE_LIMITED) retryAfterRateLimit(e2, block) else retryAfterRateLimit(first, block)
        }
    }

    /**
     * Bounded exponential backoff on the primary (0.9 s, 1.8 s, 3.6 s): the public fallback refuses some methods
     * outright (e.g. token accounts by owner), so a briefly rate-limited primary is the only source for them.
     */
    private fun <T> retryAfterRateLimit(e: RpcException, block: (RpcClient) -> T): T {
        if (e.kind != RpcException.Kind.RATE_LIMITED) throw e
        var last = e
        for (attempt in 0 until RATE_LIMIT_RETRIES) {
            sleeper(RATE_LIMIT_BACKOFF_MS shl attempt)
            try { return block(primary()) } catch (r: RpcException) { if (r.kind != RpcException.Kind.RATE_LIMITED) throw r; last = r }
        }
        throw last
    }

    /** Every configured, genesis-verified endpoint (primary first) for broadcasting the same signed bytes. */
    fun broadcastClients(): List<RpcClient> = listOfNotNull(try { primary() } catch (_: RpcException) { null }, secondaryOrNull())

    private fun verifiedClient(url: String): RpcClient {
        val c = RpcClient(url, transport)
        val last = synchronized(verified) { verified[url] }
        val now = nowMs()
        if (last == null || now < last || now - last > GENESIS_REVERIFY_MS) {
            if (c.getGenesisHash() == config.cluster.genesisHash) synchronized(verified) { verified[url] = nowMs() }
            else throw RpcException(RpcException.Kind.WRONG_NETWORK, "unexpected genesis hash")
        }
        return c
    }
}
