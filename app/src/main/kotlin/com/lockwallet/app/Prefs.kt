package com.lockwallet.app

import android.content.Context
import com.lockwallet.custody.local.keystore.SealedRecords
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.rpc.Cluster
import com.lockwallet.data.rpc.NetworkConfig
import java.io.File

/**
 * Non-secret preferences (theme, price, selection). Send-policy settings, the recipient history and the
 * RPC endpoints (a custom primary or SPR URL may carry an API key in the query) are additionally sealed
 * with a hardware-backed key when [records] is given (ADR 0025). Excluded from backup.
 */
class Prefs(context: Context, private val records: SealedRecords? = null) {
    private val sp = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var dark: Boolean
        get() = safeRead(true) { sp.getBoolean("dark", true) }
        set(v) { sp.edit().putBoolean("dark", v).apply() }
    var priceEnabled: Boolean
        get() = safeRead(true) { sp.getBoolean("price", true) }
        set(v) { sp.edit().putBoolean("price", v).apply() }
    var fiat: Fiat
        get() = safeRead(Fiat.entries.first()) { Fiat.entries.firstOrNull { it.name == sp.getString("fiat", "BRL") } ?: Fiat.entries.first() }
        set(v) { sp.edit().putString("fiat", v.name).apply() }

    /** Preferred starting unit for the home balance. Tapping the balance toggles this value. */
    var balanceInSol: Boolean
        get() = safeRead(false) { sp.getBoolean("balanceInSol", false) }
        set(v) { sp.edit().putBoolean("balanceInSol", v).apply() }

    /** User images are kept under noBackupFilesDir, separate from wallet custody and excluded from backup. */
    val profilePhotos = ProfilePhotoStore(File(context.noBackupFilesDir, "profile-photos"))

    /**
     * Mainnet endpoints (2.0.0: the only network). Custom URLs are stored only after a genesis check.
     * M-43: a custom primary may carry an API key in the query (`?api-key=`), so it is sealed with
     * [SealedRecords] like `sp.*`/recipients (ADR 0025) instead of lying in `ui.xml` in plaintext; a
     * damaged or forged value falls back to the default endpoint instead of being used.
     */
    var network: NetworkConfig
        get() = safeRead(NetworkConfig.MAINNET_DEFAULT) {
            val d = NetworkConfig.MAINNET_DEFAULT
            return NetworkConfig(Cluster.MAINNET, storedRpcPrimary() ?: d.primaryUrl, d.secondaryUrl)
        }
        set(v) {
            require(v.cluster == Cluster.MAINNET)
            val d = NetworkConfig.MAINNET_DEFAULT
            sealedPut("rpc.primary", v.primaryUrl.takeIf { it != d.primaryUrl }, alsoRemove = "rpc.secondary")
        }
    val customRpc: Boolean get() = storedRpcPrimary() != null

    /** Stored custom primary RPC URL, or null when absent, reset to default, or damaged/forged. */
    private fun storedRpcPrimary(): String? =
        sealedGet("rpc.primary")?.takeIf { !it.startsWith("\u0000") }

    /**
     * Dedicated Privacy Rings (Helius) endpoint — only stored after validation (HTTPS, Helius host,
     * api-key, Mainnet genesis). Kept apart from the common RPC so /v1/spr traffic (indexer and prover)
     * never goes through the app-wide primary, and the common RPC never silently becomes a privacy
     * endpoint (ADR 0023, decision 6).
     */
    var sprEndpoint: String?
        get() {
            // M-43: sealed like the primary (a Helius URL always carries an api-key in the query);
            // a damaged or forged value reads as "not configured", never as an endpoint.
            sealedGet("rpc.spr")?.let { if (it.startsWith("\u0000")) return null else return it }
            // One-shot 5.0.7 migration: a Helius URL configured as the common primary before this
            // dedicated field existed becomes the SPR endpoint (the common primary stays untouched).
            val legacy = storedRpcPrimary() ?: return null
            if (isHeliusSprUrl(legacy)) { sealedPut("rpc.spr", legacy); return legacy }
            return null
        }
        set(v) { sealedPut("rpc.spr", v) }
    val customSpr: Boolean get() = sprEndpoint != null

    /** Onboarding choices that are not secrets (biometric prompt skipped, backup reminder dismissed, haptics). */
    var haptics: Boolean
        get() = safeRead(true) { sp.getBoolean("haptics", true) }
        set(v) { sp.edit().putBoolean("haptics", v).apply() }
    var hideBalance: Boolean
        get() = safeRead(false) { sp.getBoolean("hideBalance", false) }
        set(v) { sp.edit().putBoolean("hideBalance", v).apply() }

    var selectedWallet: String?
        get() = safeRead(null) { sp.getString("wallet", null) }
        set(v) { sp.edit().putString("wallet", v).apply() }

    /**
     * Wallet ids with a verified off-device backup (LWRP export read back and opened). Phrase wallets need none.
     * M-49: sealed like the recipients history — in plaintext, forging one wallet id here silences the
     * only backup warning of a key-imported wallet (ADR 0025 lists only theme/language/selection/
     * hidden items as acceptable plaintext; `backedUp` is not among them). A damaged or forged
     * sealed record reads as empty, so the warning is shown (fail-closed).
     */
    var backedUp: Set<String>
        get() = if (records == null) safeRead(emptySet()) { sp.getStringSet("backedUp", emptySet())!!.toSet() } else {
            sealedGet(BACKED_UP_SEALED)?.takeIf { !it.startsWith("\u0000") }?.split('\n')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        }
        set(v) {
            if (records == null) sp.edit().putStringSet("backedUp", v).apply()
            else sealedPut(BACKED_UP_SEALED, v.sorted().joinToString("\n"), alsoRemove = "backedUp")
        }

    /** Destinations the user already sent to (public addresses; new-address and address-poisoning checks). */
    var recipients: Set<String>
        get() = if (records == null) safeRead(emptySet()) { sp.getStringSet("recipients", emptySet())!!.toSet() } else {
            // A damaged or forged sealed history reads as empty: every destination is then treated as new (stricter).
            sealedGet(RECIPIENTS_SEALED)?.takeIf { !it.startsWith("\u0000") }?.split('\n')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        }
        set(v) {
            val capped = v.take(500).toSet()
            if (records == null) sp.edit().putStringSet("recipients", capped).apply()
            else sealedPut(RECIPIENTS_SEALED, capped.sorted().joinToString("\n"), alsoRemove = "recipients", async = true)
        }

    /** Token accounts the user chose to hide (never deleted; spec §13.6 "nunca descartar silenciosamente"). */
    var hiddenTokens: Set<String>
        get() = safeRead(emptySet()) { sp.getStringSet("hidden", emptySet())!!.toSet() }
        set(v) { sp.edit().putStringSet("hidden", v).apply() }

    /** Minutes without touching the screen before the open wallet locks itself (leaving the app always locks). */
    var idleLockMinutes: Int
        get() = safeRead(5) { sp.getInt("idleLock", 5).takeIf { it in IDLE_LOCK_OPTIONS } ?: 5 }
        set(v) { require(v in IDLE_LOCK_OPTIONS); sp.edit().putInt("idleLock", v).apply() }

    /** Large amounts (≥ 1 million) in compact notation ("R$ 1,25 bi"); off ⇒ always the full value. */
    var compactAmounts: Boolean
        get() = safeRead(true) { sp.getBoolean("compactAmounts", true) }
        set(v) { sp.edit().putBoolean("compactAmounts", v).apply() }
    /** Interface animations (navigation, sheets, numbers). Off ⇒ instant transitions; the system setting also applies. */
    var animations: Boolean
        get() = safeRead(true) { sp.getBoolean("animations", true) }
        set(v) { sp.edit().putBoolean("animations", v).apply() }

    /** Explicit app language tag (`null` = Automatic from Android's preferred LocaleList). */
    var languageTag: String?
        get() = safeRead(null) { sp.getString("lang", null) }
        set(v) {
            sp.edit().apply {
                if (v.isNullOrBlank()) remove("lang") else putString("lang", v)
            }.apply()
        }

    /** Optional send protections (address book, allowlist mode, daily limit, new-address confirmation). */
    val sendPolicy = com.lockwallet.app.policy.SendPolicy(object : com.lockwallet.app.policy.SendPolicy.Store {
        // A value of the wrong type (tampered file) reads as damaged, never as absent: the policy then fails closed.
        override fun get(key: String): String? = sealedGet(key)
        override fun put(key: String, value: String?) = sealedPut(key, value)
    })

    /** True once this installation's records are sealed: plaintext found afterwards is a forgery, not legacy data. */
    private var sealedMode = false

    private fun sealedGet(key: String): String? {
        val raw = runCatching { sp.getString(key, null) }.getOrElse { return DAMAGED } ?: return null
        val r = records ?: return raw
        if (!r.isSealed(raw)) return if (sealedMode) DAMAGED else raw
        return runCatching { r.open(key, raw) }.getOrElse { DAMAGED }
    }

    private fun sealedPut(key: String, value: String?, alsoRemove: String? = null, async: Boolean = false) {
        val e = sp.edit()
        if (value == null) e.remove(key) else e.putString(key, encode(key, value))
        if (alsoRemove != null) e.remove(alsoRemove)
        if (async) e.apply() else e.commit()
    }

    private fun encode(key: String, value: String): String {
        val r = records ?: return value
        return try { r.seal(key, value) } catch (_: Exception) {
            // Before migration the 5.10.0 behaviour is kept; after it, a record that cannot be sealed is stored
            // unreadable so the policy fails closed instead of silently reverting to plaintext.
            if (sealedMode) SealedRecords.UNREADABLE else value
        }
    }

    /** One preference commit seals every existing plaintext record; only afterwards is the hardware marker created. */
    private fun migrateToSealed() {
        val r = records ?: return
        try {
            if (r.migrated) { sealedMode = true; return }
            val all = sp.all
            val e = sp.edit()
            // M-43: the RPC endpoints join the sealed records — a custom URL may carry an API key.
            for ((k, v) in all) if ((k.startsWith("sp.") || k == "rpc.primary" || k == "rpc.spr") && v is String && !r.isSealed(v)) e.putString(k, r.seal(k, v))
            @Suppress("UNCHECKED_CAST")
            (all["recipients"] as? Set<String>)?.let { old ->
                e.putString(RECIPIENTS_SEALED, r.seal(RECIPIENTS_SEALED, old.take(500).sorted().joinToString("\n")))
                e.remove("recipients")
            }
            if (!e.commit()) return
            r.markMigrated()
            sealedMode = true
        } catch (_: Exception) {
            // Stay on the previous format; the next start retries.
        }
    }

    init {
        // Local records of features no longer in the app are removed on first start, never read.
        val retired = sp.all.keys.filter { it.startsWith("pnl.") || it.startsWith("vh.") || it.startsWith("connect.") || it.startsWith("sv.") }
        if (retired.isNotEmpty()) sp.edit().apply { retired.forEach { remove(it) } }.apply()
        migrateToSealed()
        migrateBackedUpToSealed()
    }

    /**
     * M-50: `SharedPreferences.get*` throws `ClassCastException` when a stored value has the
     * wrong type (tampered file). Reads on the start path must degrade to the default instead of
     * crash-looping the app — the natural recovery (clear data) would also destroy the vault.
     * Defaults are the fail-closed ones: `backedUp` reads as empty (backup warning shown),
     * `idleLockMinutes` as 5, network as the Mainnet default.
     */
    private inline fun <T> safeRead(default: T, read: () -> T): T = runCatching(read).getOrDefault(default)

    /**
     * M-49: one-shot migration of the legacy plaintext `backedUp` set into its sealed record.
     * `migrateToSealed()` cannot do it: it only handles `sp.*` keys and `recipients`, and it
     * returns early once the hardware marker exists. A wrong-typed leftover is dropped (it was
     * unreadable anyway); the getter then fails closed to empty, so the warning stays on.
     */
    private fun migrateBackedUpToSealed() {
        val r = records ?: return
        try {
            if (!sp.contains("backedUp")) return
            @Suppress("UNCHECKED_CAST")
            val legacy = sp.all["backedUp"] as? Set<String>
            val e = sp.edit()
            if (legacy != null && legacy.isNotEmpty()) {
                e.putString(BACKED_UP_SEALED, r.seal(BACKED_UP_SEALED, legacy.sorted().joinToString("\n")))
            }
            e.remove("backedUp")
            e.apply()
        } catch (_: Exception) {
            // Next start retries; the getter fails closed to empty (warning shown) meanwhile.
        }
    }

    private companion object {
        const val RECIPIENTS_SEALED = "recipients.s"
        const val BACKED_UP_SEALED = "backedUp.s"
        const val DAMAGED = "\u0000damaged"
    }
}

val IDLE_LOCK_OPTIONS = listOf(1, 2, 5, 10)

/** Mirrors the native gate (helius_service_url): HTTPS, Helius host and a non-empty api-key query. */
internal fun isHeliusSprUrl(url: String): Boolean {
    val u = try { java.net.URI(url.trim()) } catch (_: Exception) { return false }
    if (u.scheme != "https" || u.rawUserInfo != null || u.rawFragment != null) return false
    val host = u.host?.lowercase() ?: return false
    if (host != "helius-rpc.com" && !host.endsWith(".helius-rpc.com")) return false
    return u.rawQuery?.split('&')?.any { it.startsWith("api-key=") && it.length > "api-key=".length } == true
}
