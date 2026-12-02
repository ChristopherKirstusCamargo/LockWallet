package com.lockwallet.data.rpc

import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.core.solana.tx.WireTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class RedTeam590RegressionTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hmac(key: ByteArray): (ByteArray) -> ByteArray = { data ->
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }

    @Test fun rtN02InvalidUnicodeEscapeThrowsJsonExceptionNotNumberFormat() {
        for (bad in listOf("\"\\uzzzz\"", "\"\\u12\"", "\"\\u+123\"", "\"\\u-001\"")) {
            val ex = runCatching { MiniJson.parse(bad) }.exceptionOrNull()
            assertTrue("Expected MiniJson.JsonException for $bad, got $ex", ex is MiniJson.JsonException)
        }
    }

    @Test fun rtN08LegacyJournalWithInvalidEnumThrowsIllegalStateException() {
        val f = tmp.newFile("legacy-bogus.json")
        f.writeText(
            """[{"sig":"1111","cluster":"MAINNET","wallet":"11111111111111111111111111111111","kind":"SEND_SOL",""" +
                """"summary":"x","cp":null,"amount":1,"dec":null,"mint":null,"tx":null,"lvbh":1,"fee":5000,""" +
                """"state":"BOGUS","created":1,"updated":1,"lastb":1,"nb":1,"detail":null,"proof":false}]"""
        )
        val journal = TxJournal(f, mac = null)
        val ex = runCatching { journal.all() }.exceptionOrNull()
        assertTrue("Expected IllegalStateException, got $ex", ex is IllegalStateException)
    }

    @Test fun rtN06JournalRejectsRollbackOfAuthenticatedEpoch() {
        val f = File(tmp.root, "tx.journal")
        val macFn = hmac(ByteArray(32) { 0x42 })
        val journal = TxJournal(f, mac = macFn)
        val base = TxRecord(
            signature = "sig1",
            cluster = Cluster.MAINNET,
            wallet = ProgramIds.SYSTEM.toBase58(),
            kind = TxKind.SEND_SOL,
            summary = "Send 1",
            counterparty = ProgramIds.SYSTEM.toBase58(),
            amountUnits = 1_000L,
            decimals = 9,
            mint = null,
            signedTxB64 = null,
            lastValidBlockHeight = 100L,
            feeLamports = 5_000L,
            state = TransactionState.SIGNED,
            createdAtMs = 1_000L,
            updatedAtMs = 1_000L,
            lastBroadcastMs = 1_000L,
            broadcasts = 0,
            detail = null,
        )
        journal.put(base)
        val snapshotEpoch1 = f.readBytes()
        assertTrue(String(snapshotEpoch1, Charsets.UTF_8).startsWith("LWTXJ2\n"))

        journal.put(base.copy(state = TransactionState.SUBMITTED, broadcasts = 1, updatedAtMs = 2_000L))
        assertEquals(TransactionState.SUBMITTED, journal.all().single().state)

        // Attacker restores epoch-1 snapshot with valid MAC: must fail closed on epoch watermark.
        f.writeBytes(snapshotEpoch1)
        val ex = runCatching { journal.all() }.exceptionOrNull()
        assertTrue("Expected rollback detection, got $ex", ex is IllegalStateException)
    }

    @Test fun rtN05ReconcileStopsRebroadcastingPastMaxRebroadcasts() {
        val f = FakeRpc()
        val mainnet = "\"${Cluster.MAINNET.genesisHash}\""
        f.on(FakeRpc.A, "getGenesisHash") { mainnet }
        f.on(FakeRpc.B, "getGenesisHash") { mainnet }
        f.on(FakeRpc.A, "getSignatureStatuses") { """{"context":{"slot":1},"value":[null]}""" }
        f.on(FakeRpc.B, "getSignatureStatuses") { """{"context":{"slot":1},"value":[null]}""" }
        f.on(FakeRpc.A, "getBlockHeight") { "200" }
        f.on(FakeRpc.B, "getBlockHeight") { "200" }
        // Hostile primary lies isBlockhashValid=true forever; secondary reports false.
        f.on(FakeRpc.A, "isBlockhashValid") { """{"context":{"slot":1},"value":true}""" }
        f.on(FakeRpc.B, "isBlockhashValid") { """{"context":{"slot":1},"value":false}""" }

        val net = NetworkManager(NetworkConfig(Cluster.MAINNET, FakeRpc.A, FakeRpc.B), f, sleeper = {})
        val journal = TxJournal(File(tmp.root, "coord.journal"))
        val coord = TxCoordinator(net, journal, now = { 10_000L })

        val payer = SolanaPublicKey.of(ByteArray(32) { 1 })
        val recipient = SolanaPublicKey.of(ByteArray(32) { 3 })
        val msgBytes = LegacyMessage.compile(
            payer,
            Blockhash(ByteArray(32) { 2 }),
            listOf(SystemIx.transfer(payer, recipient, 1_000L)),
        ).serialize()
        val dummyWire = WireTransaction.assemble(msgBytes, listOf(ByteArray(64) { 9 }))
        val rec = TxRecord(
            signature = "sigMax",
            cluster = Cluster.MAINNET,
            wallet = payer.toBase58(),
            kind = TxKind.SEND_SOL,
            summary = "Send",
            counterparty = recipient.toBase58(),
            amountUnits = 1_000L,
            decimals = 9,
            mint = null,
            signedTxB64 = java.util.Base64.getEncoder().encodeToString(dummyWire),
            lastValidBlockHeight = 150L,
            feeLamports = 5_000L,
            state = TransactionState.UNKNOWN,
            createdAtMs = 1_000L,
            updatedAtMs = 1_000L,
            lastBroadcastMs = 1_000L,
            broadcasts = TxCoordinator.MAX_REBROADCASTS,
            detail = null,
        )
        journal.put(rec)
        val out = coord.reconcile(rec)
        assertEquals(0, f.count("sendTransaction"))
        assertTrue(out.detail!!.contains("divergente"))
    }

    @Test fun rtN04ReadFixedBodyDoesNotPreallocateTruncatedContentLength() {
        val transport = HttpsRpcTransport()
        val truncated = ByteArrayInputStream(byteArrayOf(1, 2, 3))
        val ex = runCatching { transport.readFixedBody(truncated, 100_000_000) }.exceptionOrNull()
        assertTrue(ex is EOFException)
    }

    @Test fun rtN01UsesBuiltInAnchorDetectsTwoCustomEndpoints() {
        val f = FakeRpc()
        val builtIn = NetworkManager(NetworkConfig.MAINNET_DEFAULT, f)
        assertTrue(builtIn.usesBuiltInAnchor())
        val twoCustom = NetworkManager(NetworkConfig(Cluster.MAINNET, "https://a.evil.com", "https://b.evil2.org"), f)
        assertFalse(twoCustom.usesBuiltInAnchor())
    }
}
