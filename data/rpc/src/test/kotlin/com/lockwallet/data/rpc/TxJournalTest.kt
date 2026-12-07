package com.lockwallet.data.rpc

import com.lockwallet.core.solana.tx.TransactionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Regressions for the v5.13.0 T1 triage: M-09 (per-wallet journal purge on wallet deletion) and
 * M-10 (a failed save must not abandon the temp file holding a full journal copy).
 */
class TxJournalTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hmac(key: ByteArray): (ByteArray) -> ByteArray = { data ->
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }

    private fun record(sig: String, wallet: String) = TxRecord(
        signature = sig,
        cluster = Cluster.MAINNET,
        wallet = wallet,
        kind = TxKind.SEND_SOL,
        summary = "Send",
        counterparty = null,
        amountUnits = 1_000L,
        decimals = 9,
        mint = null,
        signedTxB64 = "AAAA",
        lastValidBlockHeight = 100L,
        feeLamports = 5_000L,
        state = TransactionState.SIGNED,
        createdAtMs = 1_000L,
        updatedAtMs = 1_000L,
        lastBroadcastMs = 1_000L,
        broadcasts = 0,
        detail = null,
    )

    @Test fun deleteForWalletDropsOnlyThatWalletsRecords() {
        val f = File(tmp.root, "tx-journal.json")
        val journal = TxJournal(f, mac = hmac(ByteArray(32) { 0x42 }))
        journal.put(record("sigA1", "WalletA"))
        journal.put(record("sigA2", "WalletA"))
        journal.put(record("sigB1", "WalletB"))
        assertEquals(3, journal.all().size)
        journal.deleteForWallet("WalletA")
        assertEquals(listOf("sigB1"), journal.all().map { it.signature })
        // No match: the file is left alone (same bytes, no rewrite).
        val before = f.readBytes()
        journal.deleteForWallet("WalletNobody")
        assertTrue(before.contentEquals(f.readBytes()))
    }

    @Test fun clearRemovesJournalAndSidecars() {
        val f = File(tmp.root, "tx-journal.json")
        val journal = TxJournal(f, mac = hmac(ByteArray(32) { 0x42 }))
        journal.put(record("sigA1", "WalletA"))
        File(tmp.root, "tx-journal.json.tmp").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(f.exists())
        journal.clear()
        assertFalse(f.exists())
        assertFalse(File(tmp.root, "tx-journal.json.tmp").exists())
        assertFalse(File(tmp.root, "tx-journal.json.epoch").exists())
        assertEquals(emptyList<TxRecord>(), journal.all())
    }

    @Test fun failedReadBackDoesNotAbandonTheTempFile() {
        // A MAC that answers differently on every call makes the save's own read-back fail.
        var calls = 0
        val flakyMac: (ByteArray) -> ByteArray = { data ->
            calls++
            if (calls == 1) hmac(ByteArray(32) { 0x42 })(data) else ByteArray(32) { 0x00 }
        }
        val f = File(tmp.root, "tx-journal.json")
        val journal = TxJournal(f, mac = flakyMac)
        val ex = runCatching { journal.put(record("sigA1", "WalletA")) }.exceptionOrNull()
        assertTrue(ex is IllegalStateException)
        assertFalse("a failed save must not leave the temp journal behind", File(tmp.root, "tx-journal.json.tmp").exists())
    }

    @Test fun staleTempFileIsDroppedByTheNextSave() {
        val f = File(tmp.root, "tx-journal.json")
        val journal = TxJournal(f, mac = null)
        File(tmp.root, "tx-journal.json.tmp").writeBytes(byteArrayOf(9, 9, 9))
        journal.put(record("sigA1", "WalletA"))
        assertFalse(File(tmp.root, "tx-journal.json.tmp").exists())
        assertEquals(1, journal.all().size)
    }
}
