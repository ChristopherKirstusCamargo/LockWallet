package com.lockwallet.app.policy

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.LightningMultiplier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Policy and tamper-resistant persistence for **Envio Relâmpago (Carga Rápida)**.
 *
 * Security invariants:
 *  - Persisted to `lightning-policy.json` in app-private noBackup storage with a Keystore-backed
 *    HMAC-SHA256 (`LWLP1\n` + payload + 32-byte MAC). Any missing MAC, bad MAC, or malformed JSON
 *    when a MAC provider is configured fails closed (`tampered = true`, empty trusted list,
 *    administrative edits and rapid sends blocked until explicitly reset after PIN+bio auth).
 *  - Every trusted recipient is validated as a canonical 32-byte Solana Base58 public key before saving.
 *  - Mandatory 1-hour (`COOLDOWN_MS = 3_600_000L`) interval between adding trusted addresses, anchored
 *    to BOTH the Solana network clock (`finalized` block time) AND the device monotonic clock
 *    (`bootCount` + `elapsedRealtimeMs`). Changing the device wall clock forward or backward or
 *    restarting the app cannot bypass or shorten the cooldown.
 *  - Priority multiplier (`2x`, `3x`, `4x`, `5x`) is scoped strictly to Envio Relâmpago and never
 *    shared with or read by Traditional Send.
 *  - Every Envio Relâmpago transfer is capped at `0.5 SOL` (`MAX_LAMPORTS_PER_TRANSFER =
 *    500_000_000L`) per transfer, in both modes (M-14: the cap used to apply only when
 *    biometrics were unavailable). Devices without usable biometrics additionally require PIN
 *    confirmation on every transfer.
 */
class LightningPolicy(
    private val file: File,
    private val mac: ((ByteArray) -> ByteArray)? = null,
) {
    data class TrustedAddress(
        val address: String,
        val label: String,
        val addedAtNetworkMs: Long,
    )

    private data class CooldownAnchor(
        val networkMs: Long,
        val bootCount: Int,
        val elapsedMs: Long,
    )

    private data class Snapshot(
        val addresses: List<TrustedAddress>,
        val multiplier: LightningMultiplier,
        val anchor: CooldownAnchor?,
        val tampered: Boolean,
    )

    private val lock = Any()

    fun isTampered(): Boolean = synchronized(lock) { load().tampered }

    fun trustedAddresses(): List<TrustedAddress> = synchronized(lock) {
        val s = load()
        if (s.tampered) emptyList() else s.addresses
    }

    fun trustedAddress(address: String): TrustedAddress? =
        trustedAddresses().firstOrNull { it.address == address }

    fun multiplier(): LightningMultiplier = synchronized(lock) {
        val s = load()
        if (s.tampered) LightningMultiplier.X2 else s.multiplier
    }

    fun setMultiplier(m: LightningMultiplier) = synchronized(lock) {
        val s = load()
        check(!s.tampered) { TAMPER_MSG }
        save(s.copy(multiplier = m))
    }

    /**
     * Remaining cooldown in milliseconds before a new trusted address can be added.
     *
     * Uses BOTH [nowNetworkMs] (finalized chain time) and monotonic ([nowBootCount], [nowElapsedMs])
     * when available:
     *  - If no address has been added yet, returns `0L`.
     *  - If the policy store was tampered with, returns [COOLDOWN_MS] (fail closed).
     *  - If on the same boot with monotonic clock moving forward, monotonic remaining is
     *    `COOLDOWN_MS - (nowElapsedMs - anchor.elapsedMs)` (cannot be shortened by wall clock).
     *  - Network remaining is `COOLDOWN_MS - (nowNetworkMs - anchor.networkMs)`.
     *  - When both are available, the LARGER remaining duration wins (defeats rolling back or
     *    faking either clock alone).
     *  - If [nowNetworkMs] is null (offline) after a reboot (`nowBootCount != anchor.bootCount` or
     *    `-1` or monotonic rollback), returns [COOLDOWN_MS] (fail closed: network clock required
     *    to prove 1 hour elapsed across a reboot).
     */
    fun remainingCooldownMs(
        nowNetworkMs: Long?,
        nowBootCount: Int,
        nowElapsedMs: Long,
    ): Long = synchronized(lock) {
        val s = load()
        if (s.tampered) return@synchronized COOLDOWN_MS
        val anchor = s.anchor ?: return@synchronized 0L

        val sameBootForward = nowBootCount != -1 &&
            anchor.bootCount != -1 &&
            nowBootCount == anchor.bootCount &&
            nowElapsedMs >= anchor.elapsedMs

        val monoRemaining = if (sameBootForward) {
            val elapsedDelta = nowElapsedMs - anchor.elapsedMs
            (COOLDOWN_MS - elapsedDelta).coerceIn(0L, COOLDOWN_MS)
        } else {
            null
        }

        val netRemaining = if (nowNetworkMs != null) {
            val netDelta = nowNetworkMs - anchor.networkMs
            if (netDelta < 0L) COOLDOWN_MS else (COOLDOWN_MS - netDelta).coerceIn(0L, COOLDOWN_MS)
        } else {
            null
        }

        when {
            netRemaining != null && monoRemaining != null -> maxOf(netRemaining, monoRemaining)
            netRemaining != null -> netRemaining
            monoRemaining != null -> monoRemaining
            else -> COOLDOWN_MS // Rebooted or unknown boot counter while offline -> fail closed.
        }
    }

    /**
     * Adds a validated Solana address with [label], enforcing the 1-hour dual-clock cooldown.
     * Requires a verified [nowNetworkMs] from Solana RPC so offline wall-clock tricks cannot work.
     */
    fun addTrustedAddress(
        rawAddress: String,
        rawLabel: String,
        nowNetworkMs: Long,
        nowBootCount: Int,
        nowElapsedMs: Long,
    ): TrustedAddress = synchronized(lock) {
        val s = load()
        check(!s.tampered) { TAMPER_MSG }
        val cleanAddr = rawAddress.trim()
        val key = SolanaPublicKey.fromBase58OrNull(cleanAddr)
            ?: throw IllegalArgumentException("Endereço Solana inválido.")
        val canonicalAddr = key.toBase58()
        require(canonicalAddr == cleanAddr) { "Endereço Solana inválido." }

        val cleanLabel = SendPolicy.sanitizeLabel(rawLabel, MAX_LABEL)
        require(cleanLabel.isNotEmpty()) { "Informe uma identificação para o endereço." }
        require(s.addresses.none { it.address == canonicalAddr }) { "Este endereço já está cadastrado." }
        require(s.addresses.size < MAX_ADDRESSES) { "Limite de $MAX_ADDRESSES endereços confiáveis atingido." }

        val rem = remainingCooldownMs(nowNetworkMs, nowBootCount, nowElapsedMs)
        require(rem == 0L) {
            "Aguarde ${formatRemaining(rem)} para cadastrar um novo endereço confiável."
        }

        val entry = TrustedAddress(canonicalAddr, cleanLabel, nowNetworkMs)
        val newAnchor = CooldownAnchor(nowNetworkMs, nowBootCount, nowElapsedMs)
        save(s.copy(addresses = s.addresses + entry, anchor = newAnchor))
        entry
    }

    fun renameTrustedAddress(address: String, rawLabel: String) = synchronized(lock) {
        val s = load()
        check(!s.tampered) { TAMPER_MSG }
        val cleanLabel = SendPolicy.sanitizeLabel(rawLabel, MAX_LABEL)
        require(cleanLabel.isNotEmpty()) { "Informe uma identificação para o endereço." }
        require(s.addresses.any { it.address == address }) { "Endereço confiável não encontrado." }
        save(s.copy(addresses = s.addresses.map { if (it.address == address) it.copy(label = cleanLabel) else it }))
    }

    fun removeTrustedAddress(address: String) = synchronized(lock) {
        val s = load()
        check(!s.tampered) { TAMPER_MSG }
        require(s.addresses.any { it.address == address }) { "Endereço confiável não encontrado." }
        save(s.copy(addresses = s.addresses.filterNot { it.address == address }))
    }

    /**
     * M-09: wipes the whole policy store (trusted recipients, multiplier, cooldown anchor) when the
     * last wallet is deleted from the device. Never called for a single-wallet deletion while other
     * wallets remain: the policy is app-wide, not per-wallet.
     */
    fun clear() = synchronized(lock) {
        runCatching { File(file.parentFile, file.name + ".tmp").delete() }
        runCatching { file.delete() }
    }

    private fun load(): Snapshot {
        if (!file.exists()) {
            return Snapshot(emptyList(), LightningMultiplier.X2, null, tampered = false)
        }
        val bytes = try {
            if (file.length() > MAX_FILE_BYTES) return tamperedSnapshot()
            file.readBytes()
        } catch (_: Exception) {
            return tamperedSnapshot()
        }
        if (bytes.size > MAX_FILE_BYTES) return tamperedSnapshot()

        val macProvider = mac
        val payloadBytes = if (macProvider != null) {
            val prefix = MAGIC.toByteArray(Charsets.UTF_8)
            if (bytes.size < prefix.size + MAC_LEN) return tamperedSnapshot()
            for (i in prefix.indices) if (bytes[i] != prefix[i]) return tamperedSnapshot()
            val payload = bytes.copyOfRange(prefix.size, bytes.size - MAC_LEN)
            val tag = bytes.copyOfRange(bytes.size - MAC_LEN, bytes.size)
            val expected = runCatching { macProvider(payload) }.getOrNull() ?: return tamperedSnapshot()
            if (expected.size != MAC_LEN || !MessageDigest.isEqual(expected, tag)) return tamperedSnapshot()
            payload
        } else {
            val prefix = MAGIC.toByteArray(Charsets.UTF_8)
            if (bytes.size >= prefix.size + MAC_LEN && bytes.copyOfRange(0, prefix.size).contentEquals(prefix)) {
                bytes.copyOfRange(prefix.size, bytes.size - MAC_LEN)
            } else {
                bytes
            }
        }

        return parseJson(String(payloadBytes, Charsets.UTF_8)) ?: tamperedSnapshot()
    }

    private fun parseJson(text: String): Snapshot? = runCatching {
        val root = JSONObject(text)
        val multName = root.optString("multiplier", LightningMultiplier.X2.name)
        val mult = LightningMultiplier.entries.firstOrNull { it.name == multName } ?: return null
        val arr = root.optJSONArray("addresses") ?: JSONArray()
        if (arr.length() > MAX_ADDRESSES) return null
        val addrs = ArrayList<TrustedAddress>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val addr = o.getString("a")
            val key = SolanaPublicKey.fromBase58OrNull(addr) ?: return null
            if (key.toBase58() != addr || !seen.add(addr)) return null
            val label = o.getString("l").trim()
            if (label.isEmpty() || label.length > MAX_LABEL) return null
            val addedAt = o.getLong("t")
            addrs += TrustedAddress(addr, label, addedAt)
        }
        val anchor = if (root.has("anchor") && !root.isNull("anchor")) {
            val ao = root.getJSONObject("anchor")
            CooldownAnchor(ao.getLong("net"), ao.getInt("boot"), ao.getLong("el"))
        } else {
            null
        }
        if (addrs.isNotEmpty() && anchor == null) return null
        Snapshot(addrs, mult, anchor, tampered = false)
    }.getOrNull()

    private fun save(s: Snapshot) {
        val root = JSONObject()
        root.put("multiplier", s.multiplier.name)
        val arr = JSONArray()
        s.addresses.forEach { a ->
            arr.put(JSONObject().put("a", a.address).put("l", a.label).put("t", a.addedAtNetworkMs))
        }
        root.put("addresses", arr)
        s.anchor?.let { an ->
            root.put("anchor", JSONObject().put("net", an.networkMs).put("boot", an.bootCount).put("el", an.elapsedMs))
        }
        val payload = root.toString().toByteArray(Charsets.UTF_8)
        val bytes = if (mac != null) {
            val tag = mac.invoke(payload)
            require(tag.size == MAC_LEN) { "invalid Keystore MAC length" }
            MAGIC.toByteArray(Charsets.UTF_8) + payload + tag
        } else {
            payload
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        runCatching { tmp.delete() } // M-10: drop a stale temp file from an interrupted save
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        // M-10: a failed move used to abandon the temp file (a full copy of the policy) on disk.
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun tamperedSnapshot() = Snapshot(emptyList(), LightningMultiplier.X2, null, tampered = true)

    companion object {
        const val COOLDOWN_MS = 60L * 60L * 1000L // 1 hour mandatory interval
        const val MAX_LAMPORTS_PER_TRANSFER = 500_000_000L // 0.5 SOL hard cap on every Envio Relâmpago transfer (M-14)
        const val MAX_ADDRESSES = 50
        const val MAX_LABEL = 32
        private const val MAGIC = "LWLP1\n"
        private const val MAC_LEN = 32
        private const val MAX_FILE_BYTES = 262_144
        private const val TAMPER_MSG = "Armazenamento do Envio Relâmpago corrompido ou adulterado."

        fun formatRemaining(ms: Long): String {
            val totalSec = ((ms + 999L) / 1000L).coerceAtLeast(1L)
            val min = totalSec / 60L
            val sec = totalSec % 60L
            return when {
                min >= 60L -> "1 h"
                min > 0L -> "${min} min ${sec} s"
                else -> "${sec} s"
            }
        }
    }
}
