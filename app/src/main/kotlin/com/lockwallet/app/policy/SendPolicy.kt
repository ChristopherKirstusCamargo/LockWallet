package com.lockwallet.app.policy

import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional send protections (Ajustes > Segurança). Pure logic over a small key-value [Store]; every time is the
 * network clock (finalized block time, see NetworkManager.networkTimeMs) passed in by the caller, never the device
 * clock, so moving the phone's date does not shorten a cooldown.
 *
 * Rules, in one place:
 *  - Tightening is immediate: turning a protection on, lowering the limit, adding a contact.
 *  - Loosening waits [COOLDOWN_MS] after a PIN-authorized request: turning allowlist mode off, raising or removing
 *    the daily limit. A pending change can be cancelled at any time.
 *  - With allowlist mode on, a contact added less than [COOLDOWN_MS] ago is not yet usable.
 *  - The daily limit is a rolling 24 h window over SOL that leaves the wallet (SOL sends, confidential transfers
 *    and withdrawals to another address). Staking moves SOL to the user's own stake accounts and is not counted.
 *  - Token (SPL/Token-2022) sends never count toward the SOL limit (M-15): while a SOL daily limit is set, each
 *    mint has its own daily cap in native token units, recorded per mint in the same rolling 24 h window.
 *    With no cap set for a mint, sending that token is blocked. Without a SOL daily limit, token sends follow
 *    the allowlist only, as before. A token cap cannot be expressed in SOL without a reliable per-mint price
 *    feed, which this app does not have (prices are SOL-only); see the M-15 remediation report for the
 *    valuation proposal.
 *
 * Limits (documented, not hidden): the store is app-private preferences. Someone with root on the unlocked device
 * can edit it; these protections are about an unlocked phone in the wrong hands and about mistakes, not root.
 */
class SendPolicy(private val store: Store) {
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String?)
    }

    enum class ContactKind { PUBLIC, SHIELDED }
    data class Contact(
        val address: String,
        val name: String,
        val addedAtMs: Long,
        val kind: ContactKind = ContactKind.PUBLIC,
        /** When the contact was last renamed (null = never). V-02 CTSW: a rename within the cooldown window
         *  keeps the "fresh contact" defences (typed tail on first send) for another 24 h. */
        val editedAtMs: Long? = null,
    )
    data class Pending(val kind: Kind, val value: Long, val effectiveAtMs: Long)
    enum class Kind { ALLOWLIST_OFF, LIMIT_CHANGE }

    sealed interface Verdict {
        data object Allowed : Verdict
        data class Blocked(val reason: String) : Verdict
    }

    // ---------------------------------------------------------------- address book

    fun contacts(): List<Contact> = parseBook().first

    /**
     * M-25: true when the stored address book cannot be parsed in full (corrupt JSON, or an entry with a
     * missing/mistyped field). The readable entries are still returned by [contacts]; the damaged ones are
     * simply not recognised as contacts (fail closed), and — critically — no mutation may overwrite the
     * stored book while this is true, or the damaged entries would be silently deleted. See [save] and
     * [discardDamagedEntries].
     */
    val contactsDamaged: Boolean get() = parseBook().second

    /** Parses the stored book entry by entry: one bad entry no longer discards the whole book. */
    private fun parseBook(): Pair<List<Contact>, Boolean> {
        val raw = store.get(K_BOOK) ?: return emptyList() to false
        val a = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList() to true
        }
        var damaged = false
        val out = ArrayList<Contact>(a.length())
        for (i in 0 until a.length()) {
            try {
                a.getJSONObject(i).let { o ->
                    val kind = if (o.optString("k") == "S") ContactKind.SHIELDED else ContactKind.PUBLIC
                    // "e" (last rename, V-02 CTSW) is optional: older books simply have no rename time.
                    val edited = o.optString("e").toLongOrNull()?.takeIf { it > 0L }
                    out += Contact(o.getString("a"), o.getString("n"), o.getLong("t"), kind, edited)
                }
            } catch (_: Exception) {
                damaged = true
            }
        }
        return out to damaged
    }

    fun contact(address: String): Contact? = contacts().firstOrNull { it.address == address }

    fun addContact(
        address: String,
        name: String,
        nowMs: Long,
        kind: ContactKind = ContactKind.PUBLIC,
    ): Contact {
        val clean = sanitizeLabel(name, MAX_NAME)
        require(clean.isNotEmpty()) { "Informe um nome para o contato." }
        val list = contacts()
        require(list.none { it.address == address }) { "Este endereço já está nos contatos." }
        require(list.size < MAX_CONTACTS) { "Limite de $MAX_CONTACTS contatos atingido." }
        val c = Contact(address, clean, nowMs, kind)
        save(list + c)
        return c
    }

    fun renameContact(address: String, name: String, nowMs: Long = 0L) {
        val clean = sanitizeLabel(name, MAX_NAME)
        require(clean.isNotEmpty()) { "Informe um nome para o contato." }
        // V-02 CTSW: a rename re-arms the 24 h "fresh contact" window ([nowMs] is the verified network time;
        // callers without a clock keep the previous value, which can only be more conservative).
        save(contacts().map { if (it.address == address) it.copy(name = clean, editedAtMs = if (nowMs > 0L) nowMs else it.editedAtMs) else it })
    }

    /** Removing a contact only tightens the policy, so it needs no cooldown. */
    fun removeContact(address: String) = save(contacts().filterNot { it.address == address })

    /**
     * M-25 repair: drops only the entries that cannot be parsed, keeping every readable contact.
     * No-op when the book is intact. The damaged entries are already invisible to the policy (they are
     * not recognised as contacts), so discarding them cannot loosen anything — it only unblocks future
     * additions, which stay PIN-gated. The user triggers this explicitly from the Contacts screen.
     */
    fun discardDamagedEntries() {
        if (!contactsDamaged) return
        saveUnchecked(contacts())
    }

    /**
     * M-25: never overwrite a damaged book. A write built from [contacts] would silently delete every
     * unreadable entry (the old behaviour: one bad entry made the book read as empty, and the next add
     * saved only the new contact). Callers surface the [IllegalArgumentException] message to the user.
     */
    private fun save(list: List<Contact>) {
        if (contactsDamaged) throw IllegalArgumentException(
            "A agenda de contatos está danificada e não pode ser alterada sem perder contatos. Descarte as entradas danificadas na tela de contatos para continuar.",
        )
        saveUnchecked(list)
    }

    private fun saveUnchecked(list: List<Contact>) {
        val a = JSONArray()
        list.forEach {
            val k = if (it.kind == ContactKind.SHIELDED) "S" else "P"
            val o = JSONObject().put("a", it.address).put("n", it.name).put("t", it.addedAtMs).put("k", k)
            it.editedAtMs?.let { e -> o.put("e", e) }
            a.put(o)
        }
        store.put(K_BOOK, a.toString())
    }

    // ---------------------------------------------------------------- settings

    /** Any stored value counts as on (only "off" removes the key): a damaged value never silently disables it. */
    val allowlistOnly: Boolean get() = store.get(K_ALLOW) != null
    /**
     * Daily limit in lamports; 0 = off (key absent). A damaged or non-positive stored value fails closed to 1 lamport
     * (sending SOL is blocked until a new limit is requested; loosening it then goes through the usual cooldown).
     */
    val dailyLimitLamports: Long get() {
        val raw = store.get(K_LIMIT) ?: return 0L
        return raw.toLongOrNull()?.takeIf { it > 0L } ?: 1L
    }
    /** Type the last characters of an address the wallet has never sent to before signing. On by default. */
    var confirmNewAddress: Boolean
        get() = store.get(K_CONFIRM_NEW) != "0"
        set(v) { store.put(K_CONFIRM_NEW, if (v) "1" else "0") }

    fun pending(): Pending? = runCatching {
        val o = JSONObject(store.get(K_PENDING) ?: return null)
        Pending(Kind.valueOf(o.getString("k")), o.getLong("v"), o.getLong("t"))
    }.getOrNull()

    fun enableAllowlist() {
        store.put(K_ALLOW, "1")
        if (pending()?.kind == Kind.ALLOWLIST_OFF) store.put(K_PENDING, null)
    }

    /** Call only after a PIN authorization. Returns when the change takes effect. */
    fun requestAllowlistOff(nowMs: Long): Long {
        check(allowlistOnly)
        return schedule(Kind.ALLOWLIST_OFF, 0L, nowMs)
    }

    /**
     * New daily limit (0 = off). Lowering (or enabling when off) applies now; raising or removing needs a prior
     * PIN authorization and applies after the cooldown. Returns the effective time.
     */
    fun requestLimit(newLimit: Long, nowMs: Long): Long {
        require(newLimit >= 0L)
        val cur = dailyLimitLamports
        val tighter = newLimit > 0L && (cur == 0L || newLimit < cur)
        if (tighter) {
            store.put(K_LIMIT, newLimit.toString())
            if (pending()?.kind == Kind.LIMIT_CHANGE) store.put(K_PENDING, null)
            return nowMs
        }
        // L-24: re-saving the current limit re-affirms it, so a pending LIMIT_CHANGE is annulled instead of
        // silently applying 24 h later after the user judged it cancelled.
        if (newLimit == cur) {
            if (pending()?.kind == Kind.LIMIT_CHANGE) store.put(K_PENDING, null)
            return nowMs
        }
        return schedule(Kind.LIMIT_CHANGE, newLimit, nowMs)
    }

    /** True when the request needs a PIN first (anything that loosens the policy). */
    fun limitChangeLoosens(newLimit: Long): Boolean {
        val cur = dailyLimitLamports
        return !(newLimit > 0L && (cur == 0L || newLimit <= cur))
    }

    fun cancelPending() = store.put(K_PENDING, null)

    private fun schedule(kind: Kind, value: Long, nowMs: Long): Long {
        // L-24: a single pending slot must never silently discard a loosening of another kind (a requested limit
        // raise dropped without a word when allowlist-off is requested next, or vice-versa). Same-kind
        // re-requests keep replacing the pending change — that is the specified behaviour
        // (SendCooldownBypassTest "raise-twice"/"re-request"): the newest request counts and restarts the clock.
        // A pending change of a different kind is refused instead: the UI shows the pending change with
        // "Cancelar alteração agendada", and the caller converts this into a user-facing error.
        val existing = pending()
        check(existing == null || existing.kind == kind) {
            "Já existe uma alteração agendada (${existing!!.kind}); cancele-a antes de pedir outra."
        }
        val at = nowMs + COOLDOWN_MS
        store.put(K_PENDING, JSONObject().put("k", kind.name).put("v", value).put("t", at).toString())
        return at
    }

    /** Applies matured pending changes and anchors any unanchored spends/contacts using verified network time (R5). */
    fun settle(nowMs: Long) {
        reconcileUnanchored(nowMs)
        settleTokenPending(nowMs)
        val p = pending() ?: return
        if (nowMs < p.effectiveAtMs) return
        when (p.kind) {
            Kind.ALLOWLIST_OFF -> store.put(K_ALLOW, null)
            Kind.LIMIT_CHANGE -> store.put(K_LIMIT, p.value.takeIf { it > 0L }?.toString())
        }
        store.put(K_PENDING, null)
    }

    /**
     * Reconciles confirmed spends and offline-added contacts that could not obtain verified dual-RPC network time
     * when recorded (R5). Anchoring to the first verified [nowMs] ensures a confirmed spend is never forgotten
     * due to a forward-skewed device clock, and an offline contact never bypasses the 24 h cooldown via a rolled-back clock.
     */
    fun reconcileUnanchored(nowMs: Long) {
        if (store.get(K_UNANCHORED) != null) {
            val pendingLamports = unanchoredSpendLamports()
            store.put(K_UNANCHORED, null)
            if (pendingLamports > 0L) {
                recordSpend(pendingLamports, nowMs)
            }
        }
        reconcileUnanchoredTokenSpends(nowMs)
        val currentContacts = contacts()
        // M-25: never re-save a damaged book (the write would drop the unreadable entries). Unanchored
        // contacts simply stay unanchored — and therefore "new" (fail closed) — until the book is repaired.
        if (contactsDamaged) return
        if (currentContacts.any { it.addedAtMs == UNANCHORED_CONTACT_TIME || it.editedAtMs == UNANCHORED_CONTACT_TIME }) {
            save(currentContacts.map { c ->
                when {
                    c.addedAtMs == UNANCHORED_CONTACT_TIME -> c.copy(addedAtMs = nowMs)
                    c.editedAtMs == UNANCHORED_CONTACT_TIME -> c.copy(editedAtMs = nowMs)
                    else -> c
                }
            })
        }
    }

    /**
     * Signatures (Base58) of signed SOL sends whose daily-limit debit is already recorded (M-16).
     * The set makes the pre-broadcast spend recording idempotent across retries of the same signed
     * bytes (Ed25519 signatures are deterministic) and lets journal recomposition skip debits that
     * were already counted, so a debit is never counted twice. A damaged value reads as empty:
     * recomposition may then over-count (fails closed toward the limit) and the next mark heals it.
     */
    fun recordedSpendSignatures(): Set<String> = runCatching {
        val raw = store.get(K_RECORDED) ?: return emptySet()
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotEmpty() } }.toSet()
    }.getOrDefault(emptySet())

    fun isSpendRecorded(signature: String): Boolean = signature in recordedSpendSignatures()

    /** Marks [signature]'s debit as recorded, keeping the most recent [MAX_RECORDED_SPENDS]. */
    fun markSpendRecorded(signature: String) {
        if (signature.isEmpty()) return
        val updated = (listOf(signature) + recordedSpendSignatures().filter { it != signature }).take(MAX_RECORDED_SPENDS)
        val a = JSONArray()
        updated.forEach { a.put(it) }
        store.put(K_RECORDED, a.toString())
    }

    // ---------------------------------------------------------------- spending window

    /**
     * Unanchored confirmed spend lamports awaiting a verified network clock (R5).
     * Any damaged/tampered value fails closed to [CORRUPT_SPEND].
     */
    fun unanchoredSpendLamports(): Long {
        val raw = store.get(K_UNANCHORED) ?: return 0L
        val parsed = raw.toLongOrNull()
        if (parsed == null || parsed < 0L) {
            store.put(K_UNANCHORED, CORRUPT_SPEND.toString())
            return CORRUPT_SPEND
        }
        return parsed
    }

    /**
     * Persists a confirmed outgoing spend when verified network time is temporarily unreachable, without ever
     * consulting `System.currentTimeMillis()` (R5). Counts immediately toward [spentInWindow] and is anchored
     * to the first verified network timestamp in [settle].
     */
    fun recordUnanchoredSpend(lamports: Long) {
        if (lamports <= 0L) return
        val cur = unanchoredSpendLamports()
        val sum = if (cur > Long.MAX_VALUE - lamports) Long.MAX_VALUE else cur + lamports
        store.put(K_UNANCHORED, sum.toString())
    }

    /** Recorded spends; a damaged log is replaced by one "window full" entry at [nowMs] (fails closed for 24 h). */
    private fun spends(nowMs: Long): List<Pair<Long, Long>> {
        val raw = store.get(K_SPENT) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i -> a.getJSONArray(i).let { it.getLong(0) to it.getLong(1) } }
        }.getOrElse {
            listOf(nowMs to CORRUPT_SPEND).also { write(it) }
        }
    }

    private fun write(list: List<Pair<Long, Long>>) {
        val a = JSONArray()
        list.forEach { a.put(JSONArray().put(it.first).put(it.second)) }
        store.put(K_SPENT, a.toString())
    }

    /** Saturating sum (including unanchored spends): no amount combination can wrap around and reopen the window. */
    fun spentInWindow(nowMs: Long): Long {
        val anchored = spends(nowMs).filter { it.first > nowMs - WINDOW_MS && it.first <= nowMs + CLOCK_SKEW_MS }
            .fold(0L) { acc, e -> val v = e.second.coerceAtLeast(0L); if (acc > Long.MAX_VALUE - v) Long.MAX_VALUE else acc + v }
        val unanchored = unanchoredSpendLamports()
        return if (anchored > Long.MAX_VALUE - unanchored) Long.MAX_VALUE else anchored + unanchored
    }

    /** Remaining allowance; null when no limit is set. */
    fun remaining(nowMs: Long): Long? = dailyLimitLamports.takeIf { it > 0L }?.let { (it - spentInWindow(nowMs)).coerceAtLeast(0L) }

    fun recordSpend(lamports: Long, nowMs: Long) {
        if (lamports <= 0L) return
        var all = spends(nowMs).filter { it.first > nowMs - WINDOW_MS } + (nowMs to lamports)
        // Bounded log without forgetting money: the oldest entries are merged (summed, stamped with the newest merged
        // time, so they stay in the window at least as long). Dropping them would let many tiny sends erase a large one.
        if (all.size > MAX_SPENDS) {
            val sorted = all.sortedBy { it.first }
            val merge = sorted.take(sorted.size - MAX_SPENDS + 1)
            val sum = merge.fold(0L) { acc, e -> val v = e.second.coerceAtLeast(0L); if (acc > Long.MAX_VALUE - v) Long.MAX_VALUE else acc + v }
            all = listOf(merge.last().first to sum) + sorted.drop(merge.size)
        }
        write(all)
    }

    // ---------------------------------------------------------------- per-mint token window (M-15)
    //
    // Token sends never count toward the SOL limit, so each mint gets its own daily cap in native token units
    // ([K_TLIMIT]) and its own spend log ([K_TSPENT]) in the same rolling 24 h window, on the same verified
    // network clock. Same rules as the SOL ledger, mirrored per mint: saturating sums, bounded log with merge
    // (never forgetting money), damaged log fails closed to a full window for 24 h, and spends recorded without
    // a verified clock are stamped [TOKEN_UNANCHORED_TIME] and anchored by [reconcileUnanchored] (R5).
    // NOTE the inverted zero: for SOL, 0 = limit off (unlimited); for a token, 0 / absent = no allowance,
    // i.e. blocked while a SOL daily limit is set. Raising a token cap (including setting the first one) is
    // therefore a loosening and waits [COOLDOWN_MS] after a PIN authorization, exactly like raising the SOL
    // limit; lowering it or removing it (0) applies immediately.

    /** A confirmed token spend awaiting a verified network clock (R5): counted at once, anchored in [settle]. */
    fun recordUnanchoredTokenSpend(mint: String, units: Long) = recordTokenSpend(mint, units, TOKEN_UNANCHORED_TIME)

    /** Daily token cap for [mint] in native token units; 0 = none set (fail closed: no allowance). */
    fun dailyTokenLimitUnits(mint: String): Long {
        if (mint.isBlank()) return 0L
        val caps = runCatching { JSONObject(store.get(K_TLIMIT) ?: "{}") }.getOrNull() ?: return 0L
        return caps.optLong(mint, 0L).takeIf { it > 0L } ?: 0L
    }

    /** Pending (cooling-down) token-cap change for [mint], if any. */
    fun tokenPending(mint: String): TokenPending? {
        if (mint.isBlank()) return null
        val pend = runCatching { JSONObject(store.get(K_TPENDING) ?: "{}") }.getOrNull() ?: return null
        val o = pend.optJSONObject(mint) ?: return null
        return TokenPending(o.optLong("v", -1L), o.optLong("t", -1L)).takeIf { it.units >= 0L && it.effectiveAtMs > 0L }
    }

    fun cancelTokenPending(mint: String) {
        val pend = runCatching { JSONObject(store.get(K_TPENDING) ?: "{}") }.getOrNull() ?: return
        if (pend.remove(mint) != null) store.put(K_TPENDING, pend.toString())
    }

    /** True when setting [newLimit] for [mint] loosens the policy (needs PIN + cooldown). */
    fun tokenLimitChangeLoosens(mint: String, newLimit: Long): Boolean = newLimit > dailyTokenLimitUnits(mint)

    /**
     * New daily token cap for [mint] (0 = remove the cap, i.e. block the token while a SOL limit is set).
     * Lowering or removing applies now; raising (including the first cap) needs a prior PIN authorization and
     * applies after the cooldown. Returns when the change takes effect.
     */
    fun requestTokenLimit(mint: String, newLimit: Long, nowMs: Long): Long {
        require(mint.isNotBlank()) { "Token inválido." }
        require(newLimit >= 0L)
        val cur = dailyTokenLimitUnits(mint)
        val tighter = newLimit == 0L || (cur > 0L && newLimit < cur)
        if (tighter) {
            setTokenLimit(mint, newLimit)
            cancelTokenPending(mint)
            return nowMs
        }
        if (newLimit == cur) return nowMs
        val at = nowMs + COOLDOWN_MS
        val pend = runCatching { JSONObject(store.get(K_TPENDING) ?: "{}") }.getOrNull() ?: JSONObject()
        pend.put(mint, JSONObject().put("v", newLimit).put("t", at))
        store.put(K_TPENDING, pend.toString())
        return at
    }

    private fun setTokenLimit(mint: String, units: Long) {
        val caps = runCatching { JSONObject(store.get(K_TLIMIT) ?: "{}") }.getOrNull() ?: JSONObject()
        if (units > 0L) caps.put(mint, units) else caps.remove(mint)
        store.put(K_TLIMIT, caps.toString())
    }

    /** Applies matured per-mint token-cap changes. A damaged pending map fails closed: nothing loosens. */
    private fun settleTokenPending(nowMs: Long) {
        val pend = runCatching { JSONObject(store.get(K_TPENDING) ?: "{}") }.getOrNull() ?: return
        val keys = pend.keys().asSequence().toList()
        var changed = false
        for (mint in keys) {
            val o = pend.optJSONObject(mint) ?: continue
            val v = o.optLong("v", -1L)
            val at = o.optLong("t", -1L)
            if (v < 0L || at <= 0L) {
                // Malformed entry: drop it without applying (applying is the dangerous direction).
                pend.remove(mint)
                changed = true
                continue
            }
            if (nowMs < at) continue
            setTokenLimit(mint, v)
            pend.remove(mint)
            changed = true
        }
        if (changed) store.put(K_TPENDING, pend.toString())
    }

    /** True when a token pending change or an unanchored token spend still needs a verified network clock. */
    fun needsTokenSettle(): Boolean {
        val pend = runCatching { JSONObject(store.get(K_TPENDING) ?: "{}") }.getOrNull()
        if (pend == null) return true // damaged token log: settle rewrites it fail-closed.
        if (pend.length() > 0) return true
        val spent = runCatching { JSONObject(store.get(K_TSPENT) ?: "{}") }.getOrNull() ?: return true
        for (mint in spent.keys()) {
            val arr = spent.optJSONArray(mint) ?: continue
            for (i in 0 until arr.length()) {
                if (arr.optJSONArray(i)?.optLong(0) == TOKEN_UNANCHORED_TIME) return true
            }
        }
        return false
    }

    /** Anchors unanchored per-mint token spends to the first verified network timestamp (R5). */
    private fun reconcileUnanchoredTokenSpends(nowMs: Long) {
        val raw = store.get(K_TSPENT) ?: return
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj == null) {
            store.put(K_TSPENT, JSONObject().put(TOKEN_CORRUPT_KEY, corruptEntry(nowMs)).toString())
            return
        }
        var changed = false
        for (mint in obj.keys().asSequence().toList()) {
            val arr = obj.optJSONArray(mint) ?: continue
            for (i in 0 until arr.length()) {
                val e = arr.optJSONArray(i) ?: continue
                if (e.optLong(0) == TOKEN_UNANCHORED_TIME) {
                    e.put(0, nowMs)
                    changed = true
                }
            }
        }
        if (changed) store.put(K_TSPENT, obj.toString())
    }

    private fun corruptEntry(nowMs: Long): JSONArray =
        JSONArray().put(JSONArray().put(nowMs).put(CORRUPT_SPEND))

    /** Recorded token spends for [mint]; a damaged log is replaced by one "window full" entry (fails closed). */
    private fun tokenSpends(nowMs: Long, mint: String): List<Pair<Long, Long>> {
        val obj = runCatching { JSONObject(store.get(K_TSPENT) ?: "{}") }.getOrNull()
        if (obj == null) {
            store.put(K_TSPENT, JSONObject().put(TOKEN_CORRUPT_KEY, corruptEntry(nowMs)).toString())
            return listOf(nowMs to CORRUPT_SPEND)
        }
        if (hasCorruptTokenEntry(obj, nowMs)) return listOf(nowMs to CORRUPT_SPEND)
        val arr = obj.optJSONArray(mint) ?: return emptyList()
        return runCatching {
            (0 until arr.length()).map { i -> arr.getJSONArray(i).let { it.getLong(0) to it.getLong(1) } }
        }.getOrElse {
            obj.put(mint, corruptEntry(nowMs))
            store.put(K_TSPENT, obj.toString())
            listOf(nowMs to CORRUPT_SPEND)
        }
    }

    private fun hasCorruptTokenEntry(obj: JSONObject, nowMs: Long): Boolean {
        val arr = obj.optJSONArray(TOKEN_CORRUPT_KEY) ?: return false
        for (i in 0 until arr.length()) {
            val e = arr.optJSONArray(i) ?: continue
            val t = e.optLong(0)
            if (t == TOKEN_UNANCHORED_TIME || (t > nowMs - WINDOW_MS && t <= nowMs + CLOCK_SKEW_MS)) return true
        }
        return false
    }

    private fun writeTokenSpends(obj: JSONObject) = store.put(K_TSPENT, obj.toString())

    /** Saturating sum of [mint] units spent in the rolling window (unanchored spends always count). */
    fun tokenSpentInWindow(mint: String, nowMs: Long): Long {
        if (mint.isBlank()) return 0L
        return tokenSpends(nowMs, mint)
            .filter { it.first == TOKEN_UNANCHORED_TIME || (it.first > nowMs - WINDOW_MS && it.first <= nowMs + CLOCK_SKEW_MS) }
            .fold(0L) { acc, e -> val v = e.second.coerceAtLeast(0L); if (acc > Long.MAX_VALUE - v) Long.MAX_VALUE else acc + v }
    }

    /** Remaining daily allowance for [mint] in native units; null when no cap is set. */
    fun tokenRemaining(mint: String, nowMs: Long): Long? =
        dailyTokenLimitUnits(mint).takeIf { it > 0L }?.let { (it - tokenSpentInWindow(mint, nowMs)).coerceAtLeast(0L) }

    fun recordTokenSpend(mint: String, units: Long, nowMs: Long) {
        if (mint.isBlank() || units <= 0L) return
        val obj = runCatching { JSONObject(store.get(K_TSPENT) ?: "{}") }.getOrNull()
        if (obj == null) {
            store.put(K_TSPENT, JSONObject().put(TOKEN_CORRUPT_KEY, corruptEntry(nowMs)).toString())
            return
        }
        // With an unanchored (sentinel) timestamp the window filter cannot apply: keep every entry, so
        // recording a spend without a verified clock never drops the mint's real history.
        val kept = if (nowMs == TOKEN_UNANCHORED_TIME) tokenSpends(nowMs, mint)
            else tokenSpends(nowMs, mint).filter { it.first > nowMs - WINDOW_MS || it.first == TOKEN_UNANCHORED_TIME }
        var all = kept + (nowMs to units)
        // Bounded log without forgetting money: the oldest entries are merged (same rule as the SOL ledger).
        if (all.size > MAX_SPENDS) {
            val sorted = all.sortedBy { it.first }
            val merge = sorted.take(sorted.size - MAX_SPENDS + 1)
            val sum = merge.fold(0L) { acc, e -> val v = e.second.coerceAtLeast(0L); if (acc > Long.MAX_VALUE - v) Long.MAX_VALUE else acc + v }
            all = listOf(merge.last().first to sum) + sorted.drop(merge.size)
        }
        val a = JSONArray()
        all.forEach { a.put(JSONArray().put(it.first).put(it.second)) }
        obj.put(mint, a)
        writeTokenSpends(obj)
    }

    // ---------------------------------------------------------------- decision

    /**
     * Checks a public SOL send of [lamports] to [destination]. Token sends use [checkToken]: they never count
     * toward the SOL limit and have their own per-mint cap (M-15). [ownAddresses] are the user's own
     * public 32-byte wallets, always allowed in allowlist mode. Never matches 97-byte shielded contacts.
     */
    fun check(destination: String, lamports: Long, nowMs: Long, ownAddresses: Set<String>): Verdict {
        settle(nowMs)
        if (allowlistOnly && destination !in ownAddresses) {
            val c = contacts().firstOrNull { it.address == destination && it.kind == ContactKind.PUBLIC }
                ?: return Verdict.Blocked(
                    "Modo somente contatos ativo: adicione este endereço aos contatos. Ele poderá receber 24 h depois de adicionado."
                )
            if (c.addedAtMs > nowMs || nowMs - c.addedAtMs < COOLDOWN_MS) return Verdict.Blocked(
                "Contato adicionado há menos de 24 h. Com o modo somente contatos ativo, ele fica disponível 24 h após ser adicionado."
            )
        }
        return checkDailyLimit(lamports, nowMs)
    }

    /**
     * Checks a public token (SPL/Token-2022) send of [amountUnits] of [mint] to [destination] (M-15).
     * The allowlist applies exactly as for SOL. The amount never touches the SOL limit: while a SOL daily
     * limit is set, the mint's own daily cap in native units applies — no cap set means no allowance, so
     * the send is blocked. Without a SOL daily limit the token cap is inactive and only the allowlist
     * applies, as before. A zero-amount send consumes nothing and follows the allowlist only.
     */
    fun checkToken(destination: String, mint: String, amountUnits: Long, nowMs: Long, ownAddresses: Set<String>): Verdict {
        settle(nowMs)
        if (allowlistOnly && destination !in ownAddresses) {
            val c = contacts().firstOrNull { it.address == destination && it.kind == ContactKind.PUBLIC }
                ?: return Verdict.Blocked(
                    "Modo somente contatos ativo: adicione este endereço aos contatos. Ele poderá receber 24 h depois de adicionado."
                )
            if (c.addedAtMs > nowMs || nowMs - c.addedAtMs < COOLDOWN_MS) return Verdict.Blocked(
                "Contato adicionado há menos de 24 h. Com o modo somente contatos ativo, ele fica disponível 24 h após ser adicionado."
            )
        }
        if (amountUnits <= 0L) return Verdict.Allowed
        if (dailyLimitLamports == 0L) return Verdict.Allowed
        val cap = dailyTokenLimitUnits(mint)
        val left = if (cap > 0L) (cap - tokenSpentInWindow(mint, nowMs)).coerceAtLeast(0L) else 0L
        if (amountUnits > left) return Verdict.Blocked(TOKEN_LIMIT_PREFIX + mint + "|" + left)
        return Verdict.Allowed
    }

    /** A pending per-mint token-cap change: [units] takes effect at [effectiveAtMs]. */
    data class TokenPending(val units: Long, val effectiveAtMs: Long)

    /**
     * Checks a confidential transfer of [lamports] SOL to a full 97-byte canonical [canonicalShielded] address.
     * Never matches 32-byte public contacts or embedded Solana keys (fixes LW-RT-04: an attacker cannot embed a
     * trusted 32-byte key alongside rogue nullifier/viewing keys to bypass allowlist mode).
     */
    fun checkShielded(
        canonicalShielded: String,
        lamports: Long,
        nowMs: Long,
        ownShieldedAddresses: Set<String>,
    ): Verdict {
        settle(nowMs)
        if (allowlistOnly && canonicalShielded !in ownShieldedAddresses) {
            val c = contacts().firstOrNull { it.address == canonicalShielded && it.kind == ContactKind.SHIELDED }
                ?: return Verdict.Blocked(
                    "Modo somente contatos ativo: adicione o endereço confidencial completo (97 bytes) aos contatos. Ele poderá receber 24 h depois de adicionado."
                )
            if (c.addedAtMs > nowMs || nowMs - c.addedAtMs < COOLDOWN_MS) return Verdict.Blocked(
                "Contato confidencial adicionado há menos de 24 h. Com o modo somente contatos ativo, ele fica disponível 24 h após ser adicionado."
            )
        }
        return checkDailyLimit(lamports, nowMs)
    }

    private fun checkDailyLimit(lamports: Long, nowMs: Long): Verdict {
        val limit = dailyLimitLamports
        if (limit > 0L && lamports > 0L) {
            val left = (limit - spentInWindow(nowMs)).coerceAtLeast(0L)
            if (lamports > left) return Verdict.Blocked(LIMIT_PREFIX + left)
        }
        return Verdict.Allowed
    }

    companion object {
        const val COOLDOWN_MS = 24L * 60 * 60 * 1000
        const val WINDOW_MS = 24L * 60 * 60 * 1000
        /** Records "in the future" beyond this are ignored, so a past clock glitch cannot pin the window shut. */
        const val CLOCK_SKEW_MS = 10L * 60 * 1000
        const val MAX_CONTACTS = 200
        const val MAX_NAME = 32
        const val MAX_SPENDS = 200
        /** Signatures kept in the recorded-spend set; matches the transaction journal cap. */
        const val MAX_RECORDED_SPENDS = 300

        /** CLIP-BIDI: strips Unicode format/Bidi control characters (category Cf) and ISO controls from labels. */
        fun sanitizeLabel(raw: String, maxLen: Int = MAX_NAME): String = buildString(raw.length) {
            for (ch in raw) {
                if (Character.getType(ch) == Character.FORMAT.toInt() || Character.isISOControl(ch)) continue
                append(ch)
            }
        }.trim().take(maxLen)
        /** Placeholder spend for a damaged log: larger than any limit, so the window counts as full. */
        const val CORRUPT_SPEND = Long.MAX_VALUE / 4
        /** Blocked limit reason starts with this, followed by the remaining lamports (formatted by the UI). */
        const val LIMIT_PREFIX = "limit:"
        /** Sentinel timestamp for a contact saved while offline (allowlist off); anchored on next verified network clock. */
        const val UNANCHORED_CONTACT_TIME = Long.MAX_VALUE - COOLDOWN_MS - 1L
        /** Blocked token-limit reason starts with this, followed by `<mint>|<remaining native units>`. */
        const val TOKEN_LIMIT_PREFIX = "tokenlimit:"
        /** Sentinel timestamp for a token spend recorded without a verified network clock (R5, M-15). */
        const val TOKEN_UNANCHORED_TIME = Long.MAX_VALUE - WINDOW_MS - 1L
        /** Reserved key in [K_TSPENT] marking a damaged token log (window full for 24 h, fails closed). */
        private const val TOKEN_CORRUPT_KEY = "*corrupt*"
        /** Base58 signatures of signed SOL sends whose daily-limit debit is already recorded (M-16). */
        private const val K_RECORDED = "sp.recorded"
        private const val K_BOOK = "sp.book"
        private const val K_ALLOW = "sp.allow"
        private const val K_LIMIT = "sp.limit"
        private const val K_CONFIRM_NEW = "sp.confirmNew"
        private const val K_PENDING = "sp.pending"
        private const val K_SPENT = "sp.spent"
        private const val K_UNANCHORED = "sp.unanchored"
        /** Per-mint daily token caps in native units: `{mint: units}`. */
        private const val K_TLIMIT = "sp.tlimit"
        /** Per-mint token spend log: `{mint: [[timeMs, units], ...]}`. */
        private const val K_TSPENT = "sp.tspent"
        /** Pending per-mint token-cap changes: `{mint: {"v": units, "t": effectiveAtMs}}`. */
        private const val K_TPENDING = "sp.tpending"
    }
}
