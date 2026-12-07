package com.lockwallet.data.rpc

import com.lockwallet.core.solana.tx.TransactionState
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

enum class TxKind { SEND_SOL, SEND_TOKEN, CLOSE_TOKEN, STAKE_CREATE, STAKE_DEACTIVATE, STAKE_WITHDRAW, STAKE_SPLIT, STAKE_MERGE, PRIVACY_RING }

/**
 * Persisted record of a signed transaction (spec §13.2): written atomically BEFORE the first submit, with the
 * exact signed bytes reused for every rebroadcast. Contains only public data (signed transactions become public
 * once sent; until then they are bearer instruments — the file lives in no-backup app storage).
 */
data class TxRecord(
    val signature: String,
    val cluster: Cluster,
    val wallet: String,
    val kind: TxKind,
    val summary: String,
    val counterparty: String?,
    val amountUnits: Long?,
    val decimals: Int?,
    val mint: String?,
    val signedTxB64: String?,
    val lastValidBlockHeight: Long?,
    val feeLamports: Long?,
    val state: TransactionState,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val lastBroadcastMs: Long,
    val broadcasts: Int,
    val detail: String?,
    /** True only when both configured, genesis-verified RPC sources agreed on this status. */
    val statusVerified: Boolean = false,
) {
    /** Unknown or single-source terminal results must never unlock a replacement payment. */
    val unresolved: Boolean get() =
        state in setOf(TransactionState.SIGNED, TransactionState.SUBMITTED, TransactionState.PROCESSED, TransactionState.CONFIRMED, TransactionState.UNKNOWN) ||
            (state in setOf(TransactionState.FAILED, TransactionState.FINALIZED) && !statusVerified)
}

/**
 * Keystore-authenticated transaction journal in production. Legacy raw JSON remains readable,
 * but unauthenticated statusVerified claims are downgraded before they can affect transaction recovery.
 * A null MAC provider is reserved for isolated JVM tests; the app always injects the vault Keystore MAC.
 */
class TxJournal(
    private val file: File,
    private val mac: ((ByteArray) -> ByteArray)? = null,
) {
    companion object {
        const val MAX = 300
        private const val MAGIC = "LWTXJ1\n"
        private const val MAGIC_V2 = "LWTXJ2\n"
        private const val MAX_FILE_BYTES = 3_000_000
        private const val MAC_LEN = 32
    }
    private val lock = Any()
    private val epochFile = File(file.parentFile, file.name + ".epoch")
    private var highestEpoch: Long = 0L

    fun all(): List<TxRecord> = synchronized(lock) { load() }

    fun put(r: TxRecord) = synchronized(lock) {
        val list = load().filterNot { it.signature == r.signature && it.cluster == r.cluster } + r
        save(list.sortedBy { it.createdAtMs }.takeLast(MAX))
    }

    /**
     * M-09: drops every record of one wallet (matched by the wallet address stored in the record)
     * when that wallet is deleted from the device. Records of other wallets are untouched; when
     * nothing matches, the file is left alone (no epoch bump, no rewrite).
     */
    fun deleteForWallet(walletAddress: String) = synchronized(lock) {
        val list = load()
        val kept = list.filterNot { it.wallet == walletAddress }
        if (kept.size != list.size) save(kept)
    }

    /** M-09/M-10: removes the journal file and its temp/epoch sidecars entirely. */
    fun clear() = synchronized(lock) {
        runCatching { tmpFile().delete() }
        runCatching { epochFile.delete() }
        runCatching { file.delete() }
    }

    private fun tmpFile() = File(file.parentFile, file.name + ".tmp")

    private fun load(): List<TxRecord> {
        if (!file.exists()) return emptyList()
        if (file.length() > MAX_FILE_BYTES) throw IllegalStateException("journal too large")
        return decodeJournal(file.readBytes())
    }

    private fun readEpochWatermark(): Long {
        val macFn = mac ?: return highestEpoch
        if (!epochFile.exists()) return highestEpoch
        return runCatching {
            val parts = epochFile.readText(Charsets.UTF_8).trim().split('\n')
            if (parts.size != 2) return@runCatching highestEpoch
            val epoch = parts[0].toLongOrNull()?.takeIf { it > 0L } ?: return@runCatching highestEpoch
            val supplied = Base64.getDecoder().decode(parts[1])
            val expected = macFn("LWTXE1\n$epoch".toByteArray(Charsets.UTF_8))
            if (expected.size == MAC_LEN && supplied.size == MAC_LEN && MessageDigest.isEqual(expected, supplied)) {
                maxOf(highestEpoch, epoch)
            } else {
                highestEpoch
            }
        }.getOrDefault(highestEpoch)
    }

    private fun writeEpochWatermark(epoch: Long) {
        val macFn = mac ?: return
        val tag = macFn("LWTXE1\n$epoch".toByteArray(Charsets.UTF_8))
        if (tag.size != MAC_LEN) throw IllegalStateException("journal MAC length")
        val content = "$epoch\n${Base64.getEncoder().encodeToString(tag)}".toByteArray(Charsets.UTF_8)
        epochFile.parentFile?.mkdirs()
        val tmp = File(epochFile.parentFile, epochFile.name + ".tmp")
        runCatching { tmp.delete() } // M-10: drop a stale temp file from an interrupted write
        FileOutputStream(tmp).use { out -> out.write(content); out.fd.sync() }
        try {
            Files.move(tmp.toPath(), epochFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun decodeJournal(bytes: ByteArray, enforceEpoch: Boolean = true): List<TxRecord> {
        if (bytes.size > MAX_FILE_BYTES) throw IllegalStateException("journal too large")
        val text = String(bytes, Charsets.UTF_8)
        if (text.startsWith(MAGIC_V2)) {
            val parts = text.removePrefix(MAGIC_V2).split('\n')
            if (parts.size != 3 || parts.any { it.isEmpty() }) throw IllegalStateException("journal envelope")
            val epoch = parts[0].toLongOrNull()?.takeIf { it > 0L } ?: throw IllegalStateException("journal envelope")
            val payload = try { Base64.getDecoder().decode(parts[1]) } catch (_: Exception) { throw IllegalStateException("journal envelope") }
            val supplied = try { Base64.getDecoder().decode(parts[2]) } catch (_: Exception) { throw IllegalStateException("journal envelope") }
            val expected = try { mac?.invoke("$epoch\n".toByteArray(Charsets.UTF_8) + payload) } catch (_: Exception) { null }
                ?: throw IllegalStateException("journal authentication unavailable")
            if (expected.size != MAC_LEN || supplied.size != MAC_LEN || !MessageDigest.isEqual(expected, supplied)) {
                throw IllegalStateException("journal authentication failed")
            }
            if (enforceEpoch) {
                val watermark = readEpochWatermark()
                if (epoch < watermark) throw IllegalStateException("journal rollback detected")
                highestEpoch = maxOf(highestEpoch, epoch)
            }
            return decodeRecords(payload, trusted = true)
        }
        if (!text.startsWith(MAGIC)) {
            if (enforceEpoch && readEpochWatermark() > 0L) throw IllegalStateException("journal rollback detected")
            return decodeRecords(bytes, trusted = mac == null)
        }
        if (enforceEpoch && readEpochWatermark() > 0L) throw IllegalStateException("journal rollback detected")
        val parts = text.removePrefix(MAGIC).split('\n')
        if (parts.size != 2 || parts.any { it.isEmpty() }) throw IllegalStateException("journal envelope")
        val payload = try { Base64.getDecoder().decode(parts[0]) } catch (_: Exception) { throw IllegalStateException("journal envelope") }
        val supplied = try { Base64.getDecoder().decode(parts[1]) } catch (_: Exception) { throw IllegalStateException("journal envelope") }
        val expected = try { mac?.invoke(payload) } catch (_: Exception) { null }
            ?: throw IllegalStateException("journal authentication unavailable")
        if (expected.size != MAC_LEN || supplied.size != MAC_LEN || !MessageDigest.isEqual(expected, supplied)) {
            throw IllegalStateException("journal authentication failed")
        }
        return decodeRecords(payload, trusted = true)
    }

    private fun decodeRecords(bytes: ByteArray, trusted: Boolean): List<TxRecord> {
        val root = try { J.arr(MiniJson.parse(String(bytes, Charsets.UTF_8))) }
            catch (_: Exception) { throw IllegalStateException("journal corrupted") }
        if (root.size > MAX) throw IllegalStateException("journal record limit")
        // Records of a kind this version does not know (written by an older build) are dropped, never misread.
        // RT-N08: wrap decode() so invalid enum names (e.g. "state":"BOGUS") throw IllegalStateException cleanly.
        return try {
            root.mapNotNull { o -> J.obj(o).takeIf { m -> TxKind.entries.any { it.name == m["kind"] } }?.let { decode(it) } }.map { record ->
                if (trusted) record else record.copy(
                    // Old JSON can claim FINALIZED/FAILED/EXPIRED without evidence. Force on-chain reconciliation.
                    state = if (record.state.terminal) TransactionState.UNKNOWN else record.state,
                    statusVerified = false,
                )
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("journal corrupted")
        }
    }

    private fun save(list: List<TxRecord>) {
        require(list.size <= MAX) { "journal record limit" }
        val payload = encode(list).toByteArray(Charsets.UTF_8)
        var nextEpoch = highestEpoch
        val bytes = if (mac == null) payload else {
            nextEpoch = maxOf(highestEpoch, readEpochWatermark()) + 1L
            val macInput = "$nextEpoch\n".toByteArray(Charsets.UTF_8) + payload
            val tag = try { mac.invoke(macInput) } catch (_: Exception) { null }
                ?: throw IllegalStateException("journal authentication unavailable")
            if (tag.size != MAC_LEN) throw IllegalStateException("journal MAC length")
            (MAGIC_V2 + nextEpoch + "\n" + Base64.getEncoder().encodeToString(payload) + "\n" + Base64.getEncoder().encodeToString(tag))
                .toByteArray(Charsets.UTF_8)
        }
        if (bytes.size > MAX_FILE_BYTES) throw IllegalStateException("journal too large")
        file.parentFile?.mkdirs()
        // M-10: a stale temp file from an interrupted save is garbage, never live data — drop it
        // before writing, so a crash can never leave a full journal copy abandoned on disk.
        val tmp = tmpFile()
        runCatching { tmp.delete() }
        FileOutputStream(tmp).use { out -> out.write(bytes); out.fd.sync() }
        // M-10: a failed read-back used to throw without even deleting the temp file, abandoning
        // the full journal (with signed transactions) on disk indefinitely. The read-back can
        // fail two ways — a decoded list that differs, or a decode that throws — both drop the temp.
        val readBackOk = try {
            decodeJournal(tmp.readBytes(), enforceEpoch = false) == list
        } catch (_: Exception) {
            false
        }
        if (!readBackOk) { tmp.delete(); throw IllegalStateException("journal read-back") }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        if (mac != null) {
            highestEpoch = nextEpoch
            writeEpochWatermark(nextEpoch)
        }
    }
    private fun encode(list: List<TxRecord>): String = list.joinToString(",", "[", "]") { r ->
        fun s(v: String?) = v?.let { JsonOut.str(it) } ?: "null"
        fun n(v: Long?) = v?.toString() ?: "null"
        """{"sig":${s(r.signature)},"cluster":${s(r.cluster.name)},"wallet":${s(r.wallet)},"kind":${s(r.kind.name)},"summary":${s(r.summary)},""" +
            """"cp":${s(r.counterparty)},"amount":${n(r.amountUnits)},"dec":${n(r.decimals?.toLong())},"mint":${s(r.mint)},"tx":${s(r.signedTxB64)},""" +
            """"lvbh":${n(r.lastValidBlockHeight)},"fee":${n(r.feeLamports)},"state":${s(r.state.name)},"created":${r.createdAtMs},"updated":${r.updatedAtMs},""" +
            """"lastb":${r.lastBroadcastMs},"nb":${r.broadcasts},"detail":${s(r.detail)},"proof":${r.statusVerified}}"""
    }

    private fun decode(o: Map<String, Any?>): TxRecord {
        fun s(k: String) = o[k] as? String
        fun n(k: String) = o[k]?.let { J.long(it) }
        return TxRecord(J.str(o["sig"]), Cluster.valueOf(J.str(o["cluster"])), J.str(o["wallet"]), TxKind.valueOf(J.str(o["kind"])), J.str(o["summary"]),
            s("cp"), n("amount"), n("dec")?.toInt(), s("mint"), s("tx"), n("lvbh"), n("fee"), TransactionState.valueOf(J.str(o["state"])),
            J.long(o["created"]), J.long(o["updated"]), J.long(o["lastb"]), J.long(o["nb"]).toInt(), s("detail"), o["proof"] == true)
    }
}
