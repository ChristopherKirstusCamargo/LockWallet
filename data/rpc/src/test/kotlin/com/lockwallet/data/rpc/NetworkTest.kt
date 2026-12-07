package com.lockwallet.data.rpc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NetworkTest {
    private val mainnet = "\"${Cluster.MAINNET.genesisHash}\""

    @Test fun customUrlSyntax() {
        assertNotNull(RpcClient.validateUrl("https://rpc.example.com/path?key=1"))
        // M-43: a Helius URL must keep working — the api-key query is how the API authenticates —
        // but the key must never leak through the config's string form.
        val helius = "https://mainnet.helius-rpc.com/?api-key=FAKEKEY-NETWORK-0001"
        assertNotNull(RpcClient.validateUrl(helius))
        val cfg = NetworkConfig(Cluster.MAINNET, helius, NetworkConfig.MAINNET_DEFAULT.secondaryUrl)
        assertEquals(helius, cfg.primaryUrl)
        assertFalse(cfg.toString(), cfg.toString().contains("api-key"))
        assertFalse(cfg.toString(), cfg.toString().contains("FAKEKEY"))
        assertTrue(cfg.toString(), cfg.toString().contains("mainnet.helius-rpc.com"))
        for (bad in listOf(
            "http://rpc.example.com", "https://", "https://user:pw@host", "https://h/#f", "ftp://h",
            "https://h /x", "https://exämple.com", "x".repeat(600),
            "https://localhost", "https://node.local", "https://service.internal",
            "https://127.0.0.1", "https://10.0.0.2", "https://172.16.0.1",
            "https://192.168.1.1", "https://169.254.169.254", "https://[::1]"
        ))
            assertNull(bad, RpcClient.validateUrl(bad))
    }

    @Test fun probeChecksGenesis() {
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        f.on("https://c.example", "getGenesisHash") { "\"${Cluster.TESTNET.genesisHash}\"" }
        f.on("https://d.example", "getGenesisHash") { "\"11111111111111111111111111111111\"" }
        val n = NetworkManager(NetworkConfig.MAINNET_DEFAULT, f)
        assertEquals(EndpointCheck.Ok, n.check(FakeRpc.A, Cluster.MAINNET))
        assertEquals(EndpointCheck.OtherNetwork(Cluster.DEVNET.genesisHash, Cluster.DEVNET), n.check(FakeRpc.B, Cluster.MAINNET))
        assertEquals(Cluster.TESTNET, (n.check("https://c.example", Cluster.MAINNET) as EndpointCheck.OtherNetwork).known)
        assertEquals(null, (n.check("https://d.example", Cluster.MAINNET) as EndpointCheck.OtherNetwork).known)
        assertEquals(EndpointCheck.Unreachable, n.check("https://down.example", Cluster.MAINNET))
        assertEquals(EndpointCheck.BadUrl, n.check("http://x", Cluster.MAINNET))
    }

    @Test fun onlyMainnetIsUsable() {
        assertTrue(Cluster.MAINNET.usable); assertTrue(Cluster.entries.filter { it.usable } == listOf(Cluster.MAINNET))
        assertNull(Cluster.DEVNET.defaultUrl); assertNull(Cluster.TESTNET.defaultUrl); assertNull(Cluster.DEVNET.explorerTx("s"))
        val d = NetworkConfig.MAINNET_DEFAULT
        assertTrue(d.primaryUrl.startsWith("https://") && d.secondaryUrl!!.startsWith("https://") && d.primaryUrl != d.secondaryUrl)
        // A "mainnet" endpoint that actually serves Devnet is refused before any call.
        val f = FakeRpc(); f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }; f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":1},"value":5}""" }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, null), f)
        try { n.primary(); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.WRONG_NETWORK, e.kind) }
        assertEquals(0, f.count("getBalance"))
    }

    @Test fun genesisIsRecheckedAfterOneMinuteUsingMonotonicClock() {
        val f = FakeRpc()
        var now = 0L
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, null), f, nowMs = { now })
        n.primary(); n.primary()
        assertEquals(1, f.count("getGenesisHash"))
        now = NetworkManager.GENESIS_REVERIFY_MS + 1
        n.primary()
        assertEquals(2, f.count("getGenesisHash"))
        now = 0L // A backwards clock must force a fresh genesis check, never extend the cache.
        n.primary()
        assertEquals(3, f.count("getGenesisHash"))
    }

    @Test fun wrongGenesisBlocksAllCalls() {
        val f = FakeRpc(); f.on(FakeRpc.A, "getGenesisHash") { "\"${Cluster.TESTNET.genesisHash}\"" }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, null), f)
        try { ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.WRONG_NETWORK, e.kind) }
    }

    @Test fun fallbackToSecondaryOnAnyReadFailureButNeverToAnotherNetwork() {
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":1},"value":42}""" }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {})
        assertEquals(42L, ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM))
        // Public endpoints block some methods ("Request blocked", -32602): the secondary answers.
        f.on(FakeRpc.A, "getBalance") { throw RpcException(RpcException.Kind.RPC_ERROR, "Request blocked", -32602) }
        assertEquals(42L, ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM))
        // Garbage from the primary: the secondary answers.
        f.on(FakeRpc.A, "getBalance") { "{" }
        assertEquals(42L, ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM))
        // Secondary on another network is never used.
        f.on(FakeRpc.B, "getGenesisHash") { "\"${Cluster.DEVNET.genesisHash}\"" }
        val n2 = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {})
        try { ChainReader(n2).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
    }

    @Test fun rateLimitedEverywhereBacksOffOnceThenRetries() {
        val f = FakeRpc(); var slept = 0L; var n429 = 0
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }; f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        f.on(FakeRpc.A, "getBalance") { if (n429++ == 0) throw RpcException(RpcException.Kind.RATE_LIMITED, "429") else """{"context":{"slot":1},"value":7}""" }
        f.on(FakeRpc.B, "getBalance") { throw RpcException(RpcException.Kind.RATE_LIMITED, "429") }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = { slept += it })
        assertEquals(7L, ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM))
        assertEquals(NetworkManager.RATE_LIMIT_BACKOFF_MS, slept)
    }

    @Test fun rateLimitedPrimaryWithARefusingFallbackBacksOffBoundedly() {
        val f = FakeRpc(); var slept = 0L; var n429 = 0
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }; f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        f.on(FakeRpc.A, "getBalance") { if (n429++ < 2) throw RpcException(RpcException.Kind.RATE_LIMITED, "429") else """{"context":{"slot":1},"value":9}""" }
        f.on(FakeRpc.B, "getBalance") { throw RpcException(RpcException.Kind.RPC_ERROR, "Request blocked") }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = { slept += it })
        assertEquals(9L, ChainReader(n).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM))
        assertEquals(900L + 1800L, slept)
        // Rate-limited for good: gives up after three waits (6.3 s in total), never loops.
        val g = FakeRpc(); var waited = 0L
        g.on(FakeRpc.A, "getGenesisHash") { mainnet }; g.on(FakeRpc.B, "getGenesisHash") { mainnet }
        g.on(FakeRpc.A, "getBalance") { throw RpcException(RpcException.Kind.RATE_LIMITED, "429") }
        g.on(FakeRpc.B, "getBalance") { throw RpcException(RpcException.Kind.RPC_ERROR, "Request blocked") }
        val m = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), g, sleeper = { waited += it })
        try { ChainReader(m).balance(com.lockwallet.core.solana.ProgramIds.SYSTEM); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.RATE_LIMITED, e.kind) }
        assertEquals(900L + 1800L + 3600L, waited)
        assertEquals(4, g.calls.count { it.first == FakeRpc.A && it.second == "getBalance" })
    }

    @Test fun replyForAnotherRequestIsRejected() {
        val c = RpcClient(FakeRpc.A) { _, _, _ -> """{"jsonrpc":"2.0","id":999,"result":5}""" }
        try { c.getBlockHeight(); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
        val noId = RpcClient(FakeRpc.A) { _, _, _ -> """{"jsonrpc":"2.0","result":5}""" }
        try { noId.getBlockHeight(); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
    }

    @Test fun simulationWithExtraAccountsIsMalformedNotACrash() {
        val c = RpcClient(FakeRpc.A) { _, b, _ ->
            val id = Regex("\"id\":(\\d+)").find(b)!!.groupValues[1]
            """{"jsonrpc":"2.0","id":$id,"result":{"context":{"slot":1},"value":{"err":null,"logs":[],"unitsConsumed":1,"accounts":[null,null,null]}}}"""
        }
        try { c.simulate(ByteArray(10), listOf(com.lockwallet.core.solana.ProgramIds.SYSTEM)); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
    }

    @Test fun strictResponses() {
        val f = FakeRpc(); val c = RpcClient(FakeRpc.A, f)
        for (bad in listOf("""{"context":{},"value":-1}""", """{"context":{},"value":1.5}""", """{"context":{},"value":"5"}""", """{"value":1,"value":2}""", """{"context":{},"value":18446744073709551616}"""))  {
            f.on(FakeRpc.A, "getBalance") { bad }
            try { c.getBalance(com.lockwallet.core.solana.ProgramIds.SYSTEM); fail(bad) } catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
        }
        val err = RpcClient(FakeRpc.A) { _, _, _ -> """{"jsonrpc":"2.0","id":1,"error":{"code":429,"message":"Too many requests"}}""" }
        try { err.getBlockHeight(); fail() } catch (e: RpcException) { assertEquals(RpcException.Kind.RATE_LIMITED, e.kind) }
    }

    @Test fun transactionHistoryRejectsMismatchedBalanceAndTokenIndices() {
        fun response(meta: String): String = """{"jsonrpc":"2.0","id":1,"result":{"blockTime":null,"transaction":{"message":{"accountKeys":["11111111111111111111111111111111"]}},"meta":$meta}}"""
        val mismatch = RpcClient(FakeRpc.A) { _, _, _ ->
            response("""{"fee":5000,"err":null,"preBalances":[10,20],"postBalances":[5,20],"preTokenBalances":[],"postTokenBalances":[]}""")
        }
        try { mismatch.getTransaction("sig"); fail("balance length mismatch accepted") }
        catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }

        val badIndex = RpcClient(FakeRpc.A) { _, _, _ ->
            response("""{"fee":5000,"err":null,"preBalances":[10],"postBalances":[5],"preTokenBalances":[{"accountIndex":2,"mint":"11111111111111111111111111111111","uiTokenAmount":{"amount":"1","decimals":0}}],"postTokenBalances":[]}""")
        }
        try { badIndex.getTransaction("sig"); fail("out-of-range token index accepted") }
        catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
    }

    @Test fun securitySensitiveAccountReadsRequireMatchingIndependentRpcSnapshots() {
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        val good = """{"context":{"slot":1},"value":[{"lamports":1,"owner":"11111111111111111111111111111111","executable":false,"data":["AQ==","base64"]}]}"""
        f.on(FakeRpc.A, "getMultipleAccounts") { good }
        f.on(FakeRpc.B, "getMultipleAccounts") { good }
        val manager = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {})
        val key = com.lockwallet.core.solana.ProgramIds.SYSTEM
        assertEquals(1, manager.getMultipleAccountsVerified(listOf(key)).size)

        // Same owner and balance but different raw mint bytes must be rejected.
        f.on(FakeRpc.B, "getMultipleAccounts") { good.replace("AQ==", "Ag==") }
        try {
            manager.getMultipleAccountsVerified(listOf(key))
            fail("RPC disagreement was accepted")
        } catch (e: RpcException) {
            assertEquals(RpcException.Kind.MALFORMED, e.kind)
        }

        // With no independent endpoint, the security-sensitive read must fail closed.
        val single = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, null), f, sleeper = {})
        try {
            single.getMultipleAccountsVerified(listOf(key))
            fail("single-RPC security read was accepted")
        } catch (e: RpcException) {
            assertEquals(RpcException.Kind.TRANSPORT, e.kind)
        }
    }

    @Test fun explorerLinksAreMainnet() {
        assertEquals("https://explorer.solana.com/tx/abc", Cluster.MAINNET.explorerTx("abc"))
        assertEquals("https://explorer.solana.com/address/x", Cluster.MAINNET.explorerAddress("x"))
        for (bad in listOf("", "../evil", "abc?foo=1", "abc#frag", "abc/def", "a b", "0OIl")) {
            assertNull(bad, Cluster.MAINNET.explorerTx(bad))
            assertNull(bad, Cluster.MAINNET.explorerAddress(bad))
        }
        // Hostile RPC returning a path-injection signature in getSignaturesForAddress must be rejected.
        val hostileSig = RpcClient(FakeRpc.A) { _, _, _ ->
            """{"jsonrpc":"2.0","id":1,"result":[{"signature":"../../evil?x=1","slot":1,"err":null,"blockTime":1800000000,"confirmationStatus":"finalized"}]}"""
        }
        try { hostileSig.getSignaturesForAddress(com.lockwallet.core.solana.ProgramIds.SYSTEM); fail("non-Base58 signature accepted") }
        catch (e: RpcException) { assertEquals(RpcException.Kind.MALFORMED, e.kind) }
    }

    @Test fun dnsRebindingGuardBlocksAllPrivateReservedAndMappedIpRanges() {
        fun ip(raw: String) = java.net.InetAddress.getByName(raw)
        // AS-1: private, loopback, CGNAT, link-local, documentation, ULA, IPv4-mapped, NAT64 must all be rejected.
        for (blocked in listOf(
            "0.0.0.0", "127.0.0.1", "10.1.2.3", "100.64.0.1", "100.127.255.254",
            "169.254.169.254", "172.16.0.1", "172.31.255.254", "192.168.1.10",
            "192.0.2.1", "198.51.100.5", "203.0.113.9", "224.0.0.1", "240.0.0.1",
            "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1", "2001:db8::1",
        )) {
            assertTrue("expected blocked: $blocked", RpcClient.isDisallowedAddress(ip(blocked)))
        }
        // Raw 16-byte IPv6 forms for IPv4-mapped (::ffff:127.0.0.1) and NAT64 (64:ff9b::10.0.0.1).
        val mappedLoopback = java.net.InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1)
        )
        val nat64Private = java.net.InetAddress.getByAddress(
            byteArrayOf(0x00, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1)
        )
        assertTrue(RpcClient.isDisallowedAddress(mappedLoopback))
        assertTrue(RpcClient.isDisallowedAddress(nat64Private))

        // Genuine public unicast IPv4 / IPv6 addresses are allowed.
        for (pub in listOf("1.1.1.1", "8.8.8.8", "2606:4700:4700::1111")) {
            org.junit.Assert.assertFalse("expected public: $pub", RpcClient.isDisallowedAddress(ip(pub)))
        }

        // Endpoint independence check rejects shared registrable base domains and trailing-dot tricks.
        assertTrue(NetworkManager.areIndependentEndpoints(MAINNET_PRIMARY, MAINNET_SECONDARY))
        org.junit.Assert.assertFalse(NetworkManager.areIndependentEndpoints("https://rpc.evil.com", "https://rpc.evil.com."))
        org.junit.Assert.assertFalse(NetworkManager.areIndependentEndpoints("https://a.evil.com", "https://b.evil.com"))
        org.junit.Assert.assertFalse(NetworkManager.areIndependentEndpoints("https://a.evil.com.br", "https://b.evil.com.br"))
    }

    @Test fun verifiedBalanceCrossChecksIndependentEndpointsAndBlocksMismatch() {
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":100},"value":5000000}""" }
        f.on(FakeRpc.B, "getBalance") { """{"context":{"slot":100},"value":5000000}""" }
        val reader = ChainReader(NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {}))
        val key = com.lockwallet.core.solana.ProgramIds.SYSTEM
        val ok = reader.balanceVerified(key)
        assertEquals(5_000_000L, ok.value)
        assertTrue(ok.crossChecked)

        // AS-2: hostile primary reporting inflated balance is caught by secondary and rejected!
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":100},"value":999000000000}""" }
        try {
            reader.balanceVerified(key)
            fail("inflated primary balance accepted despite secondary disagreement")
        } catch (e: RpcException) {
            assertEquals(RpcException.Kind.MALFORMED, e.kind)
        }

        // When secondary is temporarily down, single-source read returns crossChecked = false so UI warns.
        f.handlers[FakeRpc.B]!!.remove("getBalance")
        f.on(FakeRpc.A, "getBalance") { """{"context":{"slot":100},"value":5000000}""" }
        val degraded = reader.balanceVerified(key)
        assertEquals(5_000_000L, degraded.value)
        org.junit.Assert.assertFalse(degraded.crossChecked)
    }

    @Test fun r2ValidateResolvedHostRetainsMultiplePublicIpsAndBlocksPrivateOrReboundIps() {
        fun ip(raw: String) = java.net.InetAddress.getByName(raw)
        var currentRecords = listOf(ip("1.1.1.1"), ip("1.0.0.1"), ip("1.1.1.1"))
        val transport = HttpsRpcTransport(dns = DnsResolver { currentRecords })

        // Deduplicates while preserving ordered failover IPs.
        val initial = transport.validateResolvedHost("https://rpc.custom-node.example/v1")
        assertEquals(listOf(ip("1.1.1.1"), ip("1.0.0.1")), initial)

        // Partial rotation retains only the previously pinned intersection.
        currentRecords = listOf(ip("1.0.0.1"), ip("9.9.9.9"))
        val rotated = transport.validateResolvedHost("https://rpc.custom-node.example/v1")
        assertEquals(listOf(ip("1.0.0.1")), rotated)

        // Complete mid-session DNS swap to an unpinned public IP is rejected.
        currentRecords = listOf(ip("8.8.8.8"))
        try {
            transport.validateResolvedHost("https://rpc.custom-node.example/v1")
            fail("mid-session DNS swap should be rejected")
        } catch (e: RpcException) {
            assertEquals(RpcException.Kind.TRANSPORT, e.kind)
        }

        // Mixed public + private/loopback DNS answers are always rejected fail-closed.
        transport.clearPinnedHosts()
        for (poisoned in listOf(
            listOf(ip("1.1.1.1"), ip("127.0.0.1")),
            listOf(ip("1.1.1.1"), ip("192.168.1.50")),
            listOf(ip("169.254.169.254")),
            emptyList(),
        )) {
            currentRecords = poisoned
            try {
                transport.validateResolvedHost("https://rpc.custom-node.example/v1")
                fail("poisoned DNS answer $poisoned should be rejected")
            } catch (e: RpcException) {
                assertEquals(RpcException.Kind.TRANSPORT, e.kind)
            }
        }
    }

    @Test fun r2PinnedIpSslSocketFactoryEnforcesIpSetSocketStateSniAndHostnameVerification() {
        fun ip(raw: String) = java.net.InetAddress.getByName(raw)
        val approved = listOf(ip("1.1.1.1"), ip("1.0.0.1"))

        // Constructor refuses empty or disallowed IPs up front.
        assertTrue(runCatching {
            PinnedIpSslSocketFactory(
                delegate = javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory(),
                sniHost = "rpc.example.com",
                approvedAddresses = listOf(ip("127.0.0.1")),
                connectTimeoutMs = 2_000,
            )
        }.isFailure)

        val dummySession = java.lang.reflect.Proxy.newProxyInstance(
            javax.net.ssl.SSLSession::class.java.classLoader,
            arrayOf(javax.net.ssl.SSLSession::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "isValid" -> true
                "getProtocol" -> "TLSv1.3"
                "getCipherSuite" -> "TLS_AES_256_GCM_SHA384"
                else -> null
            }
        } as javax.net.ssl.SSLSession

        class FakeConnectedSocket(
            private val remoteIp: java.net.InetAddress,
            private val connectedFlag: Boolean = true,
            var closedFlag: Boolean = false,
        ) : java.net.Socket() {
            override fun isConnected(): Boolean = connectedFlag
            override fun isClosed(): Boolean = closedFlag
            override fun close() { closedFlag = true }
            override fun getRemoteSocketAddress(): java.net.SocketAddress = java.net.InetSocketAddress(remoteIp, 443)
            override fun getInetAddress(): java.net.InetAddress = remoteIp
            override fun getPort(): Int = 443
        }

        class FakeSslSocket : javax.net.ssl.SSLSocket() {
            var handshakeStarted = false
            var closedFlag = false
            private var sslParams = javax.net.ssl.SSLParameters()
            override fun getSSLParameters(): javax.net.ssl.SSLParameters = sslParams
            override fun setSSLParameters(params: javax.net.ssl.SSLParameters) { sslParams = params }
            override fun startHandshake() { handshakeStarted = true }
            override fun close() { closedFlag = true }
            override fun isClosed(): Boolean = closedFlag
            override fun getSession(): javax.net.ssl.SSLSession = dummySession
            override fun getSupportedCipherSuites(): Array<String> = emptyArray()
            override fun getEnabledCipherSuites(): Array<String> = emptyArray()
            override fun setEnabledCipherSuites(suites: Array<String>?) {}
            override fun getSupportedProtocols(): Array<String> = arrayOf("TLSv1.3")
            override fun getEnabledProtocols(): Array<String> = arrayOf("TLSv1.3")
            override fun setEnabledProtocols(protocols: Array<String>?) {}
            override fun addHandshakeCompletedListener(listener: javax.net.ssl.HandshakeCompletedListener?) {}
            override fun removeHandshakeCompletedListener(listener: javax.net.ssl.HandshakeCompletedListener?) {}
            override fun setUseClientMode(mode: Boolean) {}
            override fun getUseClientMode(): Boolean = true
            override fun setNeedClientAuth(need: Boolean) {}
            override fun getNeedClientAuth(): Boolean = false
            override fun setWantClientAuth(want: Boolean) {}
            override fun getWantClientAuth(): Boolean = false
            override fun setEnableSessionCreation(flag: Boolean) {}
            override fun getEnableSessionCreation(): Boolean = true
        }

        var lastSsl: FakeSslSocket? = null
        val fakeDelegate = object : javax.net.ssl.SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = emptyArray()
            override fun getSupportedCipherSuites(): Array<String> = emptyArray()
            override fun createSocket(s: java.net.Socket?, host: String?, port: Int, autoClose: Boolean): java.net.Socket =
                FakeSslSocket().also { lastSsl = it }
            override fun createSocket(host: String?, port: Int): java.net.Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket =
                throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress?, port: Int): java.net.Socket = throw UnsupportedOperationException()
            override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): java.net.Socket =
                throw UnsupportedOperationException()
        }

        var acceptCertHostname = true
        val factory = PinnedIpSslSocketFactory(
            delegate = fakeDelegate,
            sniHost = "rpc.example.com",
            approvedAddresses = approved,
            connectTimeoutMs = 2_000,
            hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> acceptCertHostname && host == "rpc.example.com" },
        )

        // 1) Unconnected createSocket() is unconditionally blocked.
        assertTrue(runCatching { factory.createSocket() }.exceptionOrNull() is java.io.IOException)

        // 2) Unconnected or closed underlying sockets are rejected.
        val unconnected = FakeConnectedSocket(ip("1.1.1.1"), connectedFlag = false)
        assertTrue(runCatching { factory.createSocket(unconnected, "rpc.example.com", 443, true) }.exceptionOrNull() is java.io.IOException)
        assertTrue(unconnected.closedFlag)

        val alreadyClosed = FakeConnectedSocket(ip("1.1.1.1"), connectedFlag = true, closedFlag = true)
        assertTrue(runCatching { factory.createSocket(alreadyClosed, "rpc.example.com", 443, true) }.exceptionOrNull() is java.io.IOException)

        // 3) Socket connected to unapproved public IP or private IP is rejected and closed (blocks HttpsURLConnection DNS-rebinding bypass!).
        val reboundPublic = FakeConnectedSocket(ip("9.9.9.9"))
        assertTrue(runCatching { factory.createSocket(reboundPublic, "rpc.example.com", 443, true) }.exceptionOrNull() is java.io.IOException)
        assertTrue(reboundPublic.closedFlag)

        val reboundPrivate = FakeConnectedSocket(ip("127.0.0.1"))
        assertTrue(runCatching { factory.createSocket(reboundPrivate, "rpc.example.com", 443, true) }.exceptionOrNull() is java.io.IOException)
        assertTrue(reboundPrivate.closedFlag)

        // 4) InetAddress overload with unapproved IP fails immediately before TCP connect.
        assertTrue(runCatching { factory.createSocket(ip("8.8.8.8"), 443) }.exceptionOrNull() is java.io.IOException)

        // 5) Host mismatch on wrapper overload is rejected and closes underlying socket.
        val wrongHostSock = FakeConnectedSocket(ip("1.1.1.1"))
        assertTrue(runCatching { factory.createSocket(wrongHostSock, "attacker.example.com", 443, true) }.exceptionOrNull() is java.io.IOException)
        assertTrue(wrongHostSock.closedFlag)

        // 6) Approved IP + matching host enforces HTTPS endpoint ID, SNI, handshake, and HostnameVerifier.
        val validRaw = FakeConnectedSocket(ip("1.1.1.1"))
        val tlsSock = factory.createSocket(validRaw, "rpc.example.com", 443, true) as FakeSslSocket
        assertTrue(tlsSock.handshakeStarted)
        assertEquals("HTTPS", tlsSock.sslParameters.endpointIdentificationAlgorithm)
        assertEquals(listOf(javax.net.ssl.SNIHostName("rpc.example.com")), tlsSock.sslParameters.serverNames)

        // 7) Certificate / hostname verification failure aborts and closes the TLS socket.
        acceptCertHostname = false
        val badCertRaw = FakeConnectedSocket(ip("1.0.0.1"))
        val err = runCatching { factory.createSocket(badCertRaw, "rpc.example.com", 443, true) }.exceptionOrNull()
        assertTrue(err is javax.net.ssl.SSLPeerUnverifiedException)
        assertTrue(lastSsl!!.closedFlag)
    }

    /** M-18: a malformed pubkey from the RPC is MALFORMED (never an unchecked crash) and the fallback still answers. */
    @Test fun malformedPubkeyFromRpcIsMalformedAndFallsBackToSecondary() {
        val f = FakeRpc()
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        val badOwner = """{"lamports":1,"owner":"!!!!","data":["","base64"],"executable":false,"rentEpoch":0}"""
        f.on(FakeRpc.A, "getAccountInfo") { """{"context":{"slot":1},"value":$badOwner}""" }
        f.on(FakeRpc.B, "getAccountInfo") { """{"context":{"slot":1},"value":{"lamports":7,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":false,"rentEpoch":0}}""" }
        val c = RpcClient(FakeRpc.A, f)
        val e = runCatching { c.getAccountInfo(com.lockwallet.core.solana.ProgramIds.SYSTEM) }.exceptionOrNull()
        assertTrue("expected RpcException MALFORMED, got $e", e is RpcException && e.kind == RpcException.Kind.MALFORMED)

        // The same garbled answer on the primary must not defeat withFallback: the secondary answers.
        f.on(FakeRpc.A, "getVoteAccounts") { """{"current":[{"votePubkey":"!!!!","nodePubkey":"11111111111111111111111111111111","activatedStake":1,"commission":5,"lastVote":1}],"delinquent":[]}""" }
        f.on(FakeRpc.B, "getVoteAccounts") { """{"current":[{"votePubkey":"${com.lockwallet.core.solana.ProgramIds.SYSTEM.toBase58()}","nodePubkey":"11111111111111111111111111111111","activatedStake":1,"commission":5,"lastVote":1}],"delinquent":[]}""" }
        val n = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {})
        assertEquals(1, ChainReader(n).validators().size)
        assertEquals(1, f.calls.count { it.first == FakeRpc.B && it.second == "getVoteAccounts" })
    }

    /** L-29: a reply that is not JSON-RPC 2.0 is malformed, even when id/result look usable. */
    @Test fun rpcReplyWithoutJsonrpc20IsRejected() {
        val v10 = RpcClient(FakeRpc.A) { _, _, _ -> """{"jsonrpc":"1.0","id":1,"result":5}""" }
        val e1 = runCatching { v10.getBlockHeight() }.exceptionOrNull()
        assertTrue("expected RpcException MALFORMED, got $e1", e1 is RpcException && e1.kind == RpcException.Kind.MALFORMED)
        val noField = RpcClient(FakeRpc.A) { _, _, _ -> """{"id":1,"result":5}""" }
        val e2 = runCatching { noField.getBlockHeight() }.exceptionOrNull()
        assertTrue("expected RpcException MALFORMED, got $e2", e2 is RpcException && e2.kind == RpcException.Kind.MALFORMED)
        val ok = RpcClient(FakeRpc.A) { _, _, _ -> """{"jsonrpc":"2.0","id":1,"result":5}""" }
        assertEquals(5L, ok.getBlockHeight())
    }

    /** L-31: account keys, token mints and owners in getTransaction must be real pubkeys, not display strings. */
    @Test fun transactionDetailRejectsNonPubkeyFields() {
        fun response(meta: String, keys: String): String =
            """{"jsonrpc":"2.0","id":1,"result":{"blockTime":null,"transaction":{"message":{"accountKeys":$keys}},"meta":$meta}}"""
        val sys = "11111111111111111111111111111111"
        val goodMeta = """{"fee":5000,"err":null,"preBalances":[10],"postBalances":[5],"preTokenBalances":[],"postTokenBalances":[]}"""
        for (badKeys in listOf("""["!!!!"]""", """["$sys","not-base58"]""", """["$sys","${"1".repeat(31)}"]""")) {
            val c = RpcClient(FakeRpc.A) { _, _, _ -> response(goodMeta, badKeys) }
            val e = runCatching { c.getTransaction("sig") }.exceptionOrNull()
            assertTrue("keys $badKeys accepted", e is RpcException && e.kind == RpcException.Kind.MALFORMED)
        }
        val badMintMeta = """{"fee":5000,"err":null,"preBalances":[10],"postBalances":[5],"preTokenBalances":[],"postTokenBalances":[{"accountIndex":0,"mint":"!!!!","owner":"$sys","uiTokenAmount":{"amount":"1","decimals":0}}]}"""
        val badMint = RpcClient(FakeRpc.A) { _, _, _ -> response(badMintMeta, """["$sys"]""") }
        val eMint = runCatching { badMint.getTransaction("sig") }.exceptionOrNull()
        assertTrue("bad mint accepted", eMint is RpcException && eMint.kind == RpcException.Kind.MALFORMED)
        val badOwnerMeta = """{"fee":5000,"err":null,"preBalances":[10],"postBalances":[5],"preTokenBalances":[],"postTokenBalances":[{"accountIndex":0,"mint":"$sys","owner":"!!!!","uiTokenAmount":{"amount":"1","decimals":0}}]}"""
        val badOwner = RpcClient(FakeRpc.A) { _, _, _ -> response(badOwnerMeta, """["$sys"]""") }
        val eOwner = runCatching { badOwner.getTransaction("sig") }.exceptionOrNull()
        assertTrue("bad owner accepted", eOwner is RpcException && eOwner.kind == RpcException.Kind.MALFORMED)
        val good = RpcClient(FakeRpc.A) { _, _, _ -> response(goodMeta, """["$sys"]""") }
        assertEquals(5000L, good.getTransaction("sig")!!.fee)
    }

    /** L-30: a DNS resolver that never answers fails the call within the timeout instead of hanging it. */
    @Test fun dnsLookupTimeoutFailsClosed() {
        fun ip(raw: String) = java.net.InetAddress.getByName(raw)
        val startedNs = System.nanoTime()
        val hanging = HttpsRpcTransport(timeoutMs = 100, dns = DnsResolver { Thread.sleep(60_000); listOf(ip("1.1.1.1")) })
        val e = runCatching { hanging.validateResolvedHost("https://rpc.custom-node.example/v1") }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        assertTrue("expected RpcException TRANSPORT, got $e", e is RpcException && e.kind == RpcException.Kind.TRANSPORT)
        assertTrue("DNS timeout took ${elapsedMs}ms, expected well under 10s", elapsedMs < 10_000L)
    }

    /** L-30: an already-expired global deadline refuses to connect at all (no TCP attempt). */
    @Test fun pinnedFactoryRefusesToConnectPastGlobalDeadline() {
        fun ip(raw: String) = java.net.InetAddress.getByName(raw)
        var delegateCalled = false
        val neverDelegate = object : javax.net.ssl.SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = emptyArray()
            override fun getSupportedCipherSuites(): Array<String> = emptyArray()
            override fun createSocket(s: java.net.Socket?, host: String?, port: Int, autoClose: Boolean): java.net.Socket =
                throw UnsupportedOperationException("must not be reached").also { delegateCalled = true }
            override fun createSocket(host: String?, port: Int): java.net.Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket =
                throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress?, port: Int): java.net.Socket = throw UnsupportedOperationException()
            override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): java.net.Socket =
                throw UnsupportedOperationException()
        }
        val factory = PinnedIpSslSocketFactory(
            delegate = neverDelegate,
            sniHost = "rpc.example.com",
            approvedAddresses = listOf(ip("1.1.1.1")),
            connectTimeoutMs = 2_000,
            deadlineNs = System.nanoTime() - 1L,
        )
        val e = runCatching { factory.createSocket(ip("1.1.1.1"), 443) }.exceptionOrNull()
        assertTrue("expected deadline IOException, got $e", e is java.io.IOException && e.message?.contains("deadline") == true)
        assertTrue(!delegateCalled)
    }
}
