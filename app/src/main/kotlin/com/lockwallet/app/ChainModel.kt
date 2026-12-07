package com.lockwallet.app

import java.util.concurrent.atomic.AtomicLong

import com.lockwallet.app.ui.Compact
import com.lockwallet.app.ui.Fmt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.TxText
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.Ed25519Curve
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.custody.local.UnlockedWallet
import com.lockwallet.custody.local.api.CustodyProviderId
import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.storage.WalletState
import com.lockwallet.data.rpc.ChainReader
import com.lockwallet.data.rpc.Cluster
import com.lockwallet.data.rpc.EndpointCheck
import com.lockwallet.data.rpc.NetworkConfig
import com.lockwallet.data.rpc.NetworkManager
import com.lockwallet.data.rpc.PreparedTx
import com.lockwallet.data.rpc.PreparedPrivacyTx
import com.lockwallet.data.rpc.RpcClient
import com.lockwallet.data.rpc.RpcException
import com.lockwallet.data.rpc.RpcTransport
import com.lockwallet.data.rpc.TransactionDetail
import com.lockwallet.data.rpc.TxCoordinator
import com.lockwallet.data.rpc.reconcileIntentWithOps
import com.lockwallet.data.rpc.withAutoBudget
import com.lockwallet.data.rpc.TxIntent
import com.lockwallet.data.rpc.TxJournal
import com.lockwallet.data.rpc.TxKind
import com.lockwallet.data.rpc.TxRecord
import com.lockwallet.data.rpc.TokenHolding
import com.lockwallet.data.rpc.StakeView
import com.lockwallet.data.rpc.EpochInfo
import com.lockwallet.data.rpc.ValidatorInfo
import com.lockwallet.core.solana.ix.StakeIx
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.core.solana.state.StakeLifecycle
import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.ix.AtaIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.state.TokenState
import com.lockwallet.core.solana.MalformedException
import com.lockwallet.core.solana.ParsedShieldedAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

/** Something loaded from the chain: never a placeholder value (spec: nothing invented). */
sealed interface Loadable<out T> {
    data object Idle : Loadable<Nothing>
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T, val atMs: Long) : Loadable<T>
    data class Failed<T>(val message: String, val last: T?) : Loadable<T>
}
fun <T> Loadable<T>.valueOrNull(): T? = when (this) { is Loadable.Ready -> value; is Loadable.Failed -> last; else -> null }

/** Extra review context computed by the app (address poisoning, new account, residual balance…). */
/**
 * Review screen content. [confirmSuffix], when set, is the tail of a never-used destination that the user must type
 * before signing (Ajustes > Segurança > Confirmar endereço novo).
 */
data class ReviewInfo(val title: String, val lines: List<Pair<String, String>>, val warnings: List<String>, val ackText: String?,
                      val confirmSuffix: String? = null)

data class PrivacyReviewInfo(
    val operation: String,
    val amountLamports: Long,
    val counterparty: String,
    val visibility: String,
    val lastValidBlockHeight: Long,
    val typedCounterparty: String? = null,
    val shieldedCounterparty: String? = null,
    /** V-17 WDLQ (red team 5.6.0, nota 4,8): the withdrawal runs the SAME destination defences as a normal
     *  send — lookalike warning, new-destination acknowledgement and the typed tail. */
    val warnings: List<String> = emptyList(),
    val ackText: String? = null,
    val confirmSuffix: String? = null,
)

data class Activity(val signature: String, val title: String, val amount: String?, val status: String, val timeMs: Long?, val url: String?, val failed: Boolean, val local: TxRecord?)

/**
 * Chain-facing state of the app (Phase D/E/F): network, balances, activity, prepared transaction and records.
 * All network work runs on Dispatchers.IO; Compose state is assigned on the caller (main) side.
 */
/** How long a validator snapshot stays fresh on screen before it is re-read. */
const val VALIDATORS_TTL_MS = 60_000L

/**
 * M-27: issuer-chosen symbols/names are untrusted display data. A malicious mint can claim the symbol
 * "SOL", "USDC" or "USDT"; the review hero already refused those, but the "Valor" line, the intent
 * summary and "O que será assinado" rendered the raw name. One shared rule: only a short alphanumeric
 * symbol that is not a well-known currency code is shown as-is; anything else renders as the neutral
 * "Token" (the mint address is always shown alongside it in the review).
 */
internal fun safeTokenDisplayName(raw: String): String {
    val ok = raw.length in 1..12 &&
        raw.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-" } &&
        raw.uppercase() !in setOf("SOL", "USDC", "USDT")
    return if (ok) raw else "Token"
}

class ChainModel(private val c: AppController, private val prefs: Prefs, transport: RpcTransport?, dataDir: File?) {
    class UserError(message: String) : Exception(message)

    private val offline = RpcTransport { _, _, _ -> throw RpcException(RpcException.Kind.TRANSPORT, "offline") }
    val net = NetworkManager(prefs.network, transport ?: offline)
    private val journal = TxJournal(
        File(dataDir ?: File(System.getProperty("java.io.tmpdir"), "lw-${System.nanoTime()}"), "tx-journal.json"),
        mac = { payload -> c.provider.transactionJournalMac(payload) },
    )
    val lightningPolicy = com.lockwallet.app.policy.LightningPolicy(
        File(dataDir ?: File(System.getProperty("java.io.tmpdir"), "lw-${System.nanoTime()}"), "lightning-policy.json"),
        mac = { payload -> c.provider.lightningPolicyMac(payload) },
    )
    val coordinator = TxCoordinator(net, journal)
    val reader = ChainReader(net)

    var config by mutableStateOf(net.config)
    var balance by mutableStateOf<Loadable<Long>>(Loadable.Idle)
    var activity by mutableStateOf<List<Activity>>(emptyList())
    var prepared by mutableStateOf<PreparedTx?>(null)
    var review by mutableStateOf<ReviewInfo?>(null)
    var lightningVersion by mutableStateOf(0)
        private set
    var lightningPrepared by mutableStateOf<PreparedTx?>(null)
    var lightningSelectedDest by mutableStateOf<String?>(null)
    /** H-07: set when the Lightning pre-flight balance read was single-source (or a custom primary is in
     *  use); shown in the biometric prompt / PIN screen before signing, as an extra pre-sign warning
     *  alongside the Lightning Review (M-24). Cleared on lock/cancel and at the start of every new
     *  [sendLightningSol]. */
    var lightningVerifiedWarning by mutableStateOf<String?>(null)
    /** M-24: Review content for the Lightning flow — same evidence as the traditional Review. */
    var lightningReview by mutableStateOf<ReviewInfo?>(null)
    var lightningEstimatedBudget by mutableStateOf<com.lockwallet.data.rpc.ComputeBudget?>(null)
    var lightningAllBudgets by mutableStateOf<Map<com.lockwallet.data.rpc.LightningMultiplier, com.lockwallet.data.rpc.ComputeBudget>>(
        com.lockwallet.data.rpc.TxCoordinator.floorLightningBudgets()
    )
    var lightningQuotesLive by mutableStateOf(false)
    var lightningFeeError by mutableStateOf<String?>(null)
    /** H-08: destination defences computed by the last [sendLightningSol] attempt for [lightningDestChecksAddress]
     *  (lookalike warnings, new-destination acknowledgement, typed tail). The Lightning send screen shows
     *  them; the model re-verifies the confirmation before authorizing. Cleared on cancel/lock/submit. */
    var lightningDestChecksAddress by mutableStateOf<String?>(null)
        private set
    var lightningDestWarnings by mutableStateOf<List<String>>(emptyList())
        private set
    var lightningDestAck by mutableStateOf<String?>(null)
        private set
    var lightningDestSuffix by mutableStateOf<String?>(null)
        private set
    private fun clearLightningDestChecks() {
        lightningDestChecksAddress = null
        lightningDestWarnings = emptyList()
        lightningDestAck = null
        lightningDestSuffix = null
    }
    /** Serializes final policy check + signing + spend recording across all send paths (LW-RT-02). */
    private val spendMutex = kotlinx.coroutines.sync.Mutex()
    var privacyAddress by mutableStateOf<String?>(null)
        private set
    var privacyBalanceLamports by mutableStateOf<Long?>(null)
        private set
    var privacyUtxoCount by mutableStateOf<Int?>(null)
        private set
    var privacyPrepared by mutableStateOf<PreparedPrivacyTx?>(null)
        private set
    var privacyReview by mutableStateOf<PrivacyReviewInfo?>(null)
        private set
    var privacyNotice by mutableStateOf<String?>(null)
        private set
    private var privacySession: UnlockedWallet? = null
    private var privacyShieldedDest: String? = null
    /** Invalidates an in-flight Default Ring open whenever the app locks or the screen is left. */
    private val privacyLifecycleEpoch = AtomicLong(0L)
    var notice by mutableStateOf<String?>(null)
    var tokens by mutableStateOf<Loadable<List<TokenHolding>>>(Loadable.Idle)
    var hidden by mutableStateOf(prefs.hiddenTokens)
    var stakes by mutableStateOf<Loadable<Pair<List<StakeView>, EpochInfo>>>(Loadable.Idle)
    var validators by mutableStateOf<Loadable<List<ValidatorInfo>>>(Loadable.Idle)
    val records = mutableStateMapOf<String, TxRecord>()
    /** mint → symbol, from verified on-chain metadata only (Phase E). Values are sanitized by [safeTokenDisplayName]. */
    val tokenSymbols = mutableStateMapOf<String, String>()
    val tokenLabel: (SolanaPublicKey) -> String = { m -> tokenSymbols[m.toBase58()] ?: (m.toBase58().take(4) + "…") }
    private var retry: (suspend () -> Unit)? = null
    /** M-24: re-prepares the Lightning transfer from the Lightning Review screen. */
    private var lightningRetry: (suspend () -> Unit)? = null
    /**
     * L-89: transaction-detail cache. Mutated from `Dispatchers.IO` (`loadActivity`, inside `net { }`) while
     * `select()`/`applyConfig()` clear it on the Main thread — and three refresh loops can run `refreshHome()`
     * concurrently. A plain HashMap is not thread-safe there. A synchronized map (not ConcurrentHashMap: this
     * cache stores explicit nulls for "fetched, no detail", which ConcurrentHashMap forbids) keeps the exact
     * `containsKey`/null semantics; values are immutable and the map is never iterated.
     */
    private val details = java.util.Collections.synchronizedMap(HashMap<String, TransactionDetail?>())

    suspend fun <T> net(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    fun wallet(): WalletInfo? {
        val active = c.wallets.filter { it.state == WalletState.ACTIVE }
        return active.firstOrNull { it.id == prefs.selectedWallet } ?: active.firstOrNull()
    }
    /**
     * Bumped whenever the wallet or network changes. A refresh that started before the change must not write its
     * (other wallet's / other network's) answer into the new state — found in the 5.0 race review.
     */
    @Volatile var generation = 0
        private set

    fun select(id: String) { leavePrivacy(); generation++; prefs.selectedWallet = id; balance = Loadable.Idle; activity = emptyList(); tokens = Loadable.Idle; stakes = Loadable.Idle; validators = Loadable.Idle; details.clear(); onSelect() }

    /**
     * M-09: drops the deleted wallet's transaction journal records (matched by its address).
     * The Lightning policy is app-wide, not per-wallet, so it is only cleared by the caller when
     * the last wallet is gone (see AppController).
     */
    fun forgetWallet(addressBase58: String) { journal.deleteForWallet(addressBase58) }
    /** Hook for token/stake state reset (Phase E/F). */
    internal var onSelect: () -> Unit = {}

    /** Bumped whenever a prepared transaction is discarded (cancelReview/lock): a prepare() that
     *  suspended on RPC must not resurrect its slot afterwards (L-20). */
    private val prepareEpoch = AtomicLong(0L)

    fun onLock() {
        prepareEpoch.incrementAndGet()
        prepared?.let { coordinator.cancel(it) }
        lightningPrepared?.let { coordinator.cancel(it) }
        leavePrivacy()
        prepared = null; review = null; lightningPrepared = null; lightningSelectedDest = null
        lightningVerifiedWarning = null
        lightningReview = null; lightningRetry = null
        lightningEstimatedBudget = null; lightningQuotesLive = false; lightningFeeError = null; retry = null
        clearLightningDestChecks()
    }

    private fun closePrivacySession() {
        privacySession?.close()
        privacySession = null
    }

    /** Clears all private state from Compose and closes the Rust key session. */
    fun leavePrivacy() {
        // Invalidate any openPrivacy() coroutine before releasing the candidate session.
        privacyLifecycleEpoch.incrementAndGet()
        privacyPrepared?.let { coordinator.cancelPrivacy(it) }
        closePrivacySession()
        privacyAddress = null
        privacyBalanceLamports = null
        privacyUtxoCount = null
        privacyPrepared = null
        privacyReview = null
        privacyShieldedDest = null
        privacyNotice = null
    }

    fun enterPrivacy() {
        val w = wallet()
        if (w == null) { c.error = S.NO_WALLET; return }
        if (config.cluster != Cluster.MAINNET) {
            c.error = "O saldo confidencial funciona somente na Mainnet Solana."
            return
        }
        if (w.provider != CustodyProviderId.LOCAL_SECURE) {
            c.error = "Saldo confidencial está disponível apenas para carteiras Local Secure."
            return
        }
        // Fail-closed before asking for the PIN: no dedicated Helius endpoint, no Default Ring.
        if (prefs.sprEndpoint == null) { c.error = S.SPR_NOT_SET; return }
        c.go(Screen.Authorize(AuthPurpose.PrivacyOpen(w.id)))
    }

    /** PIN-unlocked Local Secure session used only while the privacy screen is active. */
    internal suspend fun openPrivacy(session: UnlockedWallet) {
        val w = wallet()
        if (w == null || w.id != session.info.id || w.provider != CustodyProviderId.LOCAL_SECURE) {
            session.close()
            throw UserError("Selecione uma carteira guardada neste aparelho para usar o saldo confidencial.")
        }
        leavePrivacy()
        val openingEpoch = privacyLifecycleEpoch.get()
        // Register before the first suspension so onLock()/leavePrivacy() can close this candidate too.
        privacySession = session
        try {
            if (config.cluster != Cluster.MAINNET) throw UserError("O saldo confidencial funciona somente na Mainnet Solana.")
            // Dedicated SPR endpoint (Helius): Mainnet-verified and fail-closed before any SDK RPC/indexer call.
            val spr = sprUrl()
            val endpoint = net { net.check(spr, Cluster.MAINNET) }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            when (val r = endpoint) {
                EndpointCheck.Ok -> {}
                EndpointCheck.BadUrl -> throw UserError(S.SPR_BAD_URL)
                EndpointCheck.Unreachable -> throw UserError(S.SPR_UNREACHABLE)
                is EndpointCheck.OtherNetwork -> throw UserError(S.urlOther(r.known))
            }
            val address = net { session.privacyShieldedAddress() }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            val scanJson = net { session.privacyScanSol(spr) }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            val scanned = JSONObject(scanJson)
            val amount = scanned.getLong("amountLamports")
            val count = scanned.getInt("utxoCount")
            if (amount < 0L || count < 0) throw UserError("Resposta inválida do saldo confidencial.")
            privacyAddress = address
            privacyBalanceLamports = amount
            privacyUtxoCount = count
            privacyNotice = null
            c.go(Screen.Privacy)
        } catch (e: Exception) {
            // A lifecycle path may already have closed and cleared this session. Do not close a newer session.
            if (privacySession === session) {
                privacySession = null
                session.close()
            }
            val safe = e.message?.takeIf { it.isNotBlank() } ?: "Não foi possível sincronizar o saldo confidencial."
            throw UserError(safe)
        }
    }

    private fun requirePrivacyOpeningCurrent(session: UnlockedWallet, epoch: Long) {
        if (privacyLifecycleEpoch.get() != epoch || privacySession !== session) {
            throw UserError("A sessão confidencial foi encerrada.")
        }
    }

    fun refreshPrivacySol() = c.launchOp {
        val session = privacySession ?: throw UserError("A sessão confidencial foi encerrada.")
        val scanned = JSONObject(net { session.privacyScanSol(sprUrl()) })
        val amount = scanned.getLong("amountLamports")
        val count = scanned.getInt("utxoCount")
        if (amount < 0L || count < 0) throw UserError("Resposta inválida do saldo confidencial.")
        privacyBalanceLamports = amount
        privacyUtxoCount = count
        privacyNotice = null
    }

    private fun discardPendingPrivacy(session: UnlockedWallet) {
        privacyPrepared?.let { coordinator.cancelPrivacy(it) }
        privacyPrepared = null
        privacyReview = null
        privacyShieldedDest = null
        session.privacyCancelPrepared()
    }

    fun preparePrivacyDeposit(amountText: String) = c.launchOp {
        val amount = UserAmount.sol(amountText)
        val session = privacySession ?: throw UserError("A sessão confidencial foi encerrada.")
        discardPendingPrivacy(session)
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        preparePrivacyOperation(
            session.privacyPrepareDepositSol(sprUrl(), amount),
            amount, "deposit_sol", expectedCounterparty = w.address.toBase58(),
        )
    }

    fun preparePrivacyTransfer(recipient: String, amountText: String) = c.launchOp {
        val amount = UserAmount.sol(amountText)
        val session = privacySession ?: throw UserError("A sessão confidencial foi encerrada.")
        val to = recipient.trim()
        val parsedShielded = ParsedShieldedAddress.parseOrNull(to)
            ?.takeIf { it.canonicalBase58 == to }
            ?: throw UserError("Endereço confidencial inválido (esperado Base58 canônico de 97 bytes).")
        discardPendingPrivacy(session)
        preparePrivacyOperation(
            session.privacyPrepareTransferSol(sprUrl(), parsedShielded.canonicalBase58, amount),
            amount,
            "transfer_sol",
            expectedCounterparty = parsedShielded.embeddedSolanaAddress.toBase58(),
            expectedShielded = parsedShielded.canonicalBase58,
            expectedTyped = parsedShielded.canonicalBase58,
        )
    }

    /** V-17 WDLQ: destination defences for the confidential withdrawal — the SAME rules as a normal send
     *  (lookalike warning, new-destination acknowledgement, typed tail). Extracted so the withdrawal path
     *  itself is regression-tested without the native session. */
    internal fun withdrawProtections(to: SolanaPublicKey, w: WalletInfo, nowMs: Long?): Triple<List<String>, String?, String?> {
        val warnings = buildList { poisoning(to, w)?.let { add(it) } }
        val isNew = isNewDestination(to.toBase58(), nowMs)
        return Triple(warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
    }

    /** H-08: poisoning check for a Lightning destination. The known set also includes the other trusted
     *  addresses, so a lookalike of an already-trusted address is caught too. */
    internal fun lightningPoisoning(to: SolanaPublicKey, w: WalletInfo): String? =
        poisoning(to, w, extraKnown = lightningPolicy.trustedAddresses().map { it.address })

    /** H-08: destination defences for Envio Relâmpago — the SAME rules as a normal send (lookalike
     *  warning, new-destination acknowledgement, typed tail). Extracted so the send path itself is
     *  regression-tested without the native session. A lookalike warning on an otherwise known
     *  destination still demands an explicit acknowledgement: unlike the Review screen, Lightning
     *  has no review step where the warning would otherwise be seen. */
    internal fun lightningProtections(to: SolanaPublicKey, w: WalletInfo, nowMs: Long?): Triple<List<String>, String?, String?> {
        val warnings = buildList { lightningPoisoning(to, w)?.let { add(it) } }
        val isNew = isNewDestination(to.toBase58(), nowMs)
        val suffix = confirmSuffixFor(to.toBase58(), isNew)
        val ack = when {
            suffix != null -> null // the typed tail replaces the tick box, as on Review
            isNew -> S.ACK_NEW_RECIPIENT
            warnings.isNotEmpty() -> warnings.first() // acknowledge the warning itself
            else -> null
        }
        return Triple(warnings, ack, suffix)
    }

    fun preparePrivacyWithdraw(recipient: String, amountText: String) = c.launchOp {
        val amount = UserAmount.sol(amountText)
        val session = privacySession ?: throw UserError("A sessão confidencial foi encerrada.")
        // Withdrawing back to this wallet is the normal way to leave the confidential balance; it is allowed.
        val to = SolanaPublicKey.fromBase58OrNull(recipient.trim()) ?: throw UserError(S.BAD_ADDRESS)
        discardPendingPrivacy(session)
        // V-17 WDLQ: the withdrawal destination gets the same protections as a normal send — address-poisoning
        // warning, new-destination acknowledgement and the typed tail (Ajustes > Segurança > Confirmar endereço
        // novo). Previously only the daily limit / "contacts only" verdict ran on this path.
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (withdrawWarnings, withdrawAck, withdrawSuffix) = withdrawProtections(to, w, fetchNetworkTimeOrNull())
        preparePrivacyOperation(
            session.privacyPrepareWithdrawSol(sprUrl(), to.toBase58(), amount),
            amount, "withdraw_sol", expectedCounterparty = to.toBase58(), expectedTyped = to.toBase58(),
            extraWarnings = withdrawWarnings,
            extraAck = withdrawAck,
            extraConfirmSuffix = withdrawSuffix,
        )
    }

    /**
     * Binds what the native side reports back to what the user asked for: the same operation, the same amount and,
     * when known, the same public counterparty or full 97-byte shielded destination. Any mismatch discards the message.
     */
    private suspend fun preparePrivacyOperation(
        message: ByteArray,
        amountLamports: Long,
        expectedOperation: String,
        expectedCounterparty: String? = null,
        expectedShielded: String? = null,
        expectedTyped: String? = null,
        extraWarnings: List<String> = emptyList(),
        extraAck: String? = null,
        extraConfirmSuffix: String? = null,
    ) {
        // L-19: arming a privacy operation discards the traditional and Lightning slots too.
        discardPrepared()
        cancelLightning()
        val session = privacySession ?: run { message.fill(0); throw UserError("A sessão confidencial foi encerrada.") }
        try {
            val parsed = JSONObject(net { session.privacyPreparedReview() })
            val operation = parsed.getString("operation")
            val amount = parsed.getLong("amountLamports")
            val counterparty = parsed.optString("counterparty").takeIf { it.isNotBlank() }
            val shieldedCounterparty = parsed.optString("shieldedCounterparty").takeIf { it.isNotBlank() }
            // The destination exactly as the user typed it (shielded address), so the review can show it verbatim.
            val typedCounterparty = parsed.optString("counterpartyTyped").takeIf { it.isNotBlank() }
            val visibility = parsed.getString("visibility")
            val lastValid = parsed.getLong("lastValidBlockHeight")
            if (amount != amountLamports || amount <= 0L) throw UserError("O valor preparado não corresponde ao pedido.")
            if (operation != expectedOperation) throw UserError("A operação preparada não corresponde ao pedido.")
            if (expectedCounterparty != null && counterparty != expectedCounterparty) throw UserError("O endereço preparado não corresponde ao pedido.")
            if (expectedTyped != null && typedCounterparty != expectedTyped) throw UserError("O endereço digitado diverge da revisão preparada.")
            if (expectedOperation == "transfer_sol") {
                if (shieldedCounterparty.isNullOrBlank() || shieldedCounterparty != expectedShielded || typedCounterparty != shieldedCounterparty) {
                    throw UserError("A identidade confidencial completa (97 bytes) diverge do pedido.")
                }
            }
            val w = wallet() ?: throw UserError(S.NO_WALLET)
            if (w.id != session.info.id) throw UserError("A carteira ativa mudou durante a preparação.")
            val title = when (operation) {
                "deposit_sol" -> "Depósito público de SOL"
                "transfer_sol" -> "Transferência confidencial de SOL"
                "withdraw_sol" -> "Retirada pública de SOL"
                else -> throw UserError("Operação confidencial não reconhecida.")
            }
            val prepared = net {
                coordinator.preparePrivacyV1(
                    w.address, message, operation, title, counterparty, amount, lastValid,
                )
            }
            try {
                enforcePrivacyPolicy(operation, counterparty, shieldedCounterparty, amount, prepared.feeLamports)
            } catch (e: Exception) {
                coordinator.cancelPrivacy(prepared)
                throw e
            }
            privacyPrepared = prepared
            privacyShieldedDest = shieldedCounterparty
            // E-57 / V-06 LVBI: the review shows the E-57-bounded window actually used for relay/retirement,
            // never the raw native-reported value (which a hostile SPR/RPC answer could make absurd).
            privacyReview = PrivacyReviewInfo(operation, amount, counterparty ?: "", visibility, prepared.lastValidBlockHeight, typedCounterparty, shieldedCounterparty,
                extraWarnings, extraAck, extraConfirmSuffix)
            privacyNotice = null
        } catch (e: Exception) {
            // The native side retains the exact reviewed message until it is
            // signed or explicitly cancelled. Any failed review path discards it.
            runCatching { session.privacyCancelPrepared() }
            throw e
        } finally {
            // The coordinator owns its defensive copy; wipe the JNI-returned buffer.
            message.fill(0)
        }
    }

    fun cancelPrivacyReview() {
        privacyPrepared?.let { coordinator.cancelPrivacy(it) }
        privacyPrepared = null
        privacyReview = null
        privacyShieldedDest = null
        privacySession?.let { session -> runCatching { session.privacyCancelPrepared() } }
    }

    fun authorizePrivacy() = c.launchOp {
        val p = privacyPrepared ?: throw UserError("Nenhuma operação confidencial está pronta para assinar.")
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        if (!p.signable || p.wallet != w.address) throw UserError("A operação confidencial não está autorizável.")
        if (!net { coordinator.stillValidPrivacy(p) }) {
            coordinator.cancelPrivacy(p)
            privacyPrepared = null
            privacyReview = null
            privacyShieldedDest = null
            throw UserError(S.BLOCKHASH_EXPIRED)
        }
        enforcePrivacyPolicy(p.operation, p.publicCounterparty, privacyShieldedDest, p.amountLamports, p.feeLamports)
        c.go(Screen.Authorize(AuthPurpose.PrivacySign(w.id)))
    }

    internal suspend fun signPrivacyAndSubmit(session: UnlockedWallet) = spendMutex.withLock {
        val prepared = privacyPrepared
        val opened = privacySession
        val shieldedDest = privacyShieldedDest
        val w = wallet()
        if (prepared == null || opened == null || w == null ||
            session.info.id != w.id ||
            session.info.address != prepared.wallet || opened.info.id != session.info.id
        ) {
            session.close()
            throw UserError("A autorização não corresponde à carteira e operação revisadas.")
        }
        if (!net { coordinator.stillValidPrivacy(prepared) }) {
            session.close()
            coordinator.cancelPrivacy(prepared)
            privacyPrepared = null
            privacyReview = null
            privacyShieldedDest = null
            throw UserError(S.BLOCKHASH_EXPIRED)
        }
        // Re-check optional send protections right before signing, matching signAndSubmit().
        try {
            enforcePrivacyPolicy(prepared.operation, prepared.publicCounterparty, shieldedDest, prepared.amountLamports, prepared.feeLamports)
        } catch (e: Exception) {
            session.close()
            throw e
        }
        val signature = try {
            val handle = net { opened.privacySessionHandle() }
            val messageBytes = prepared.messageBytes
            val approvedHash = prepared.messageHash
            val expectedCp = if (prepared.operation == "transfer_sol") {
                shieldedDest ?: throw UserError("A identidade confidencial completa (97 bytes) não pôde ser conferida.")
            } else {
                prepared.publicCounterparty ?: w.address.toBase58()
            }
            try {
                c.io {
                    session.signPrivacyPrepared(
                        handle,
                        messageBytes,
                        approvedHash,
                        prepared.operation,
                        prepared.amountLamports,
                        expectedCp,
                    )
                }
            } finally {
                messageBytes.fill(0)
                approvedHash.fill(0)
            }
        } catch (e: Exception) {
            leavePrivacy()
            throw e
        } finally {
            closePrivacySession()
            session.close()
        }
        // M-16: record the debit BEFORE the broadcast (see recordPolicySpend). The privacy
        // journal carries no amount by design, so this is the only recording for this send.
        if (privacyCounts(prepared.operation, prepared.publicCounterparty)) {
            recordPolicySpend(prepared.amountLamports, prepared.feeLamports, Base58.encode(signature))
        }
        val record = try {
            net { coordinator.submitPrivacyV1(prepared, signature) }
        } catch (e: Exception) {
            leavePrivacy()
            throw e
        } finally {
            signature.fill(0)
        }
        records[record.signature] = record
        privacyPrepared = null
        privacyReview = null
        privacyShieldedDest = null
        privacyAddress = null
        privacyBalanceLamports = null
        privacyUtxoCount = null
        c.go(Screen.TxStatus(record.signature))
    }

    // ------------------------------------------------------------------ refresh

    /** Background loops: a hostile/garbled RPC answer must never crash the app; the next tick retries. */
    suspend fun safely(block: suspend () -> Unit) {
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
    }

    suspend fun refreshHome() {
        val w = wallet() ?: return
        val g = generation
        if (balance !is Loadable.Ready) balance = if (balance is Loadable.Failed) balance else Loadable.Loading
        val b: Loadable<Long> = try { Loadable.Ready(net { reader.balance(w.address) }, System.currentTimeMillis()) }
            catch (e: RpcException) { Loadable.Failed(S.rpc(e), balance.valueOrNull()) }
        if (g != generation) return
        balance = b
        val a = net { loadActivity(w.address) }
        if (g != generation) return
        activity = a
        refreshTokens()
        refreshStakes() // the total balance includes stake accounts
    }

    suspend fun refreshTokens() {
        val w = wallet() ?: return
        val g = generation
        val t = try {
            val list = net { reader.tokens(w.address) }
            if (g == generation) list.forEach { h -> h.symbol?.let { tokenSymbols[h.state.mint.toBase58()] = safeTokenDisplayName(it) } }
            Loadable.Ready(list, System.currentTimeMillis())
        } catch (e: RpcException) { Loadable.Failed(S.rpc(e), tokens.valueOrNull()) }
        if (g == generation) tokens = t
    }

    private fun loadActivity(me: SolanaPublicKey): List<Activity> {
        val cluster = net.config.cluster
        val local = coordinator.records(me)
        val remote = try { reader.history(me, 15) } catch (_: RpcException) { emptyList() }
        var fetched = 0
        val items = remote.map { s ->
            val d = if (details.containsKey(s.signature)) details[s.signature] else if (fetched++ < 6) {
                (try { reader.detail(s.signature) } catch (_: RpcException) { null }).also { details[s.signature] = it }
            } else null
            val loc = local.firstOrNull { it.signature == s.signature }
            val idx = d?.accountKeys?.indexOf(me.toBase58()) ?: -1
            val delta = if (d != null && idx >= 0) d.postBalances[idx] - d.preBalances[idx] else null
            val tokenDelta = d?.tokenChanges?.firstOrNull { it.owner == me.toBase58() && it.postUnits != it.preUnits }
            val title = loc?.summary ?: when {
                tokenDelta != null -> if (tokenDelta.postUnits > tokenDelta.preUnits) "Token recebido" else "Token enviado"
                delta == null -> "Transação"
                delta > 0 -> "Recebido"
                else -> "Enviado / taxa"
            }
            val amount = tokenDelta?.let { (if (it.postUnits > it.preUnits) "+" else "−") + Compact.units(kotlin.math.abs(it.postUnits - it.preUnits), it.decimals, Compact.enabled) + " " + shortMint(it.mint) }
                ?: delta?.let { (if (it >= 0) "+" else "−") + Compact.sol(kotlin.math.abs(it), Compact.enabled) }
            Activity(s.signature, title, amount, if (s.err != null) "✕ falhou" else (s.confirmationStatus ?: "confirmed").let { TxText.commitment(it) },
                s.blockTime?.times(1000), cluster.explorerTx(s.signature), s.err != null, loc)
        }
        val pendingLocal = local.filter { r -> remote.none { it.signature == r.signature } }.map { r ->
            Activity(r.signature, r.summary, r.amountUnits?.let { a -> "−" + Compact.units(a, r.decimals ?: 9, Compact.enabled) + if (r.mint == null) " SOL" else "" },
                TxText.state(r.state), r.createdAtMs, cluster.explorerTx(r.signature), r.state.name == "FAILED" || r.state.name == "EXPIRED", r)
        }
        return (pendingLocal + items).take(30)
    }

    private fun shortMint(m: String) = tokenSymbols[m] ?: (m.take(4) + "…")

    /** Reconcile every unresolved local record (same signed bytes only). Returns true if something changed. */
    suspend fun reconcileTick(): Boolean {
        val all = net { journal.all() }
        // M-16: recompose daily-limit debits lost by the old post-broadcast recording (runs even
        // when no record is pending — a FINALIZED record is exactly the lost-debit case).
        reconcilePolicySpends(all)
        val pending = all.filter { it.unresolved }
        if (pending.isEmpty()) return false
        var changed = false
        for (r in pending) {
            val n = net { coordinator.reconcile(r) }
            records[n.signature] = n
            if (n.state != r.state) changed = true
        }
        if (changed) { balance = Loadable.Idle; refreshHome(); if (stakes !is Loadable.Idle) refreshStakes() }
        return changed
    }

    /**
     * M-16 defence in depth: recompose the daily-limit debit from the signed-transaction journal.
     * Any SEND_SOL record that was signed — and therefore may have landed on-chain — but whose
     * debit was never recorded (the app died between broadcast and the old post-broadcast
     * recording, or the journal write after `sendTransaction` threw) is counted now. Records
     * already counted are skipped via their signature, so a debit is never counted twice.
     * Only SEND_SOL records count: token sends are not in the SOL limit, and privacy records
     * carry no amount in the journal by design, so their debit relies solely on the
     * pre-broadcast recording in [recordPolicySpend]. Touches the network only when an
     * unrecorded candidate exists; with no verified network clock this tick, nothing is
     * recorded and the next tick retries. Never throws.
     */
    private suspend fun reconcilePolicySpends(all: List<TxRecord>) {
        val recorded = policy.recordedSpendSignatures().toMutableSet()
        // Cheap local pre-check (no network, no clock): only fetch verified network time when an
        // unrecorded, countable debit exists at all. This is a superset of the window filter in
        // [spendRecompositionCandidates]; the pure function below stays authoritative.
        if (all.none { r ->
                r.kind == TxKind.SEND_SOL && r.state.signed &&
                    r.state != TransactionState.EXPIRED &&
                    !(r.state == TransactionState.FAILED && r.statusVerified) &&
                    (r.amountUnits ?: 0L) > 0L && r.signature !in recorded
            }) return
        val nowMs = fetchNetworkTimeOrNull() ?: return
        var recomposed = 0
        for (r in spendRecompositionCandidates(all, recorded, nowMs)) {
            policy.recordUnanchoredSpend(r.amountUnits ?: continue)
            policy.markSpendRecorded(r.signature)
            recorded += r.signature
            recomposed++
        }
        if (recomposed > 0) {
            // Anchor the recomposed debits (and any other pending unanchored spend) to the verified clock.
            policy.reconcileUnanchored(nowMs)
            policyVersion++
        }
    }

    // ------------------------------------------------------------------ send protections

    val policy get() = prefs.sendPolicy
    /** Bumped after every policy change so Compose re-reads it. */
    var policyVersion by mutableStateOf(0)
        private set
    /** Highest verified network clock observed in this session; prevents device-clock rollbacks on fallback paths. */
    @Volatile private var lastNetworkTimeMs: Long = 0L

    private suspend fun fetchNetworkTimeOrNull(): Long? =
        runCatching { net { net.networkTimeMs() } }.getOrNull()?.also { t -> if (t > lastNetworkTimeMs) lastNetworkTimeMs = t }

    /** Network time (finalized block time). Policy decisions fail closed without it. */
    private suspend fun policyNow(): Long = try {
        net { net.networkTimeMs() }.also { t -> if (t > lastNetworkTimeMs) lastNetworkTimeMs = t }
    } catch (_: RpcException) {
        throw UserError("Não foi possível confirmar o horário da rede para aplicar as proteções de envio. Tente de novo.")
    }

    private val ownAddresses: Set<String> get() = c.wallets.map { it.address.toBase58() }.toSet()

    private fun policyActive() =
        policy.allowlistOnly || policy.dailyLimitLamports > 0L || policy.pending() != null || policy.unanchoredSpendLamports() > 0L

    private suspend fun enforcePolicy(intent: TxIntent) {
        if (intent.kind != TxKind.SEND_SOL && intent.kind != TxKind.SEND_TOKEN) return
        val dest = intent.counterparty ?: return
        if (!policyActive()) return
        if (intent.kind == TxKind.SEND_TOKEN) {
            // M-15: token sends never counted toward the SOL limit; they have their own per-mint daily cap
            // in native units (no cap set = blocked while a SOL daily limit is on).
            val mint = intent.mint ?: throw UserError("O token deste envio não pôde ser conferido.")
            verdict(policy.checkToken(dest, mint, intent.amountUnits ?: 0L, policyNow(), ownAddresses))
            return
        }
        // L-23: the daily limit promises a ceiling on SOL leaving the wallet ("Máximo de SOL que pode sair"),
        // so the network fee counts too — a SOL send at exactly the limit would otherwise leave limit + fee.
        val lamports = if (intent.kind == TxKind.SEND_SOL) {
            val amount = intent.amountUnits ?: 0L
            val fee = intent.budget?.totalFeeLamports ?: 0L
            if (amount > Long.MAX_VALUE - fee) Long.MAX_VALUE else amount + fee
        } else 0L
        verdict(policy.check(dest, lamports, policyNow(), ownAddresses))
    }

    /** Envio Relâmpago: the regular send policy (contacts-only + daily limit) for a SOL transfer to [dest]. */
    private suspend fun enforceLightningPolicy(dest: String, lamports: Long, feeLamports: Long = 0L) {
        if (!policyActive()) return
        // L-23: see enforcePolicy — the fee is part of the outflow. Saturating: amount and fee are both bounded
        // (PIN-only cap 0,5 SOL, fee cap 0,005 SOL), so this cannot wrap in practice.
        val total = if (lamports > Long.MAX_VALUE - feeLamports) Long.MAX_VALUE else lamports + feeLamports
        verdict(policy.check(dest, total, policyNow(), ownAddresses))
    }

    /**
     * H-06: the single public address a confidential withdrawal may return to without counting
     * against the daily limit — the active wallet's own address, i.e. the wallet that owns the
     * confidential balance being withdrawn. Every other destination counts in full, including
     * other wallets held in this app: an imported wallet (even the attacker's) used to be exempt
     * because [ownAddresses] listed every wallet, which annulled the daily limit for the whole
     * confidential balance (and, via a prior deposit, for public SOL converted to it).
     * `deposit_sol` stays exempt by design (not a loss: the SOL remains in the user's own
     * confidential balance).
     */
    internal fun privacyReturnAddress(): String? = wallet()?.address?.toBase58()

    /** H-06: extracted (like [withdrawProtections]) so the withdrawal limit decision is
     *  regression-tested without the native privacy session. Fail-closed: a null counterparty
     *  or no active wallet counts. */
    internal fun privacyCounts(operation: String, counterparty: String?): Boolean =
        operation == "transfer_sol" ||
            (operation == "withdraw_sol" && (counterparty == null || counterparty != privacyReturnAddress()))

    private suspend fun enforcePrivacyPolicy(
        operation: String,
        counterparty: String?,
        shieldedCounterparty: String?,
        amount: Long,
        feeLamports: Long = 0L,
    ) {
        if (!policyActive() || operation == "deposit_sol") return
        val now = policyNow()
        // L-23: the fee is part of the outflow whenever the operation itself is counted (see enforcePolicy).
        val counted = if (amount > Long.MAX_VALUE - feeLamports) Long.MAX_VALUE else amount + feeLamports
        when (operation) {
            "transfer_sol" -> {
                val fullShielded = shieldedCounterparty
                    ?.let { ParsedShieldedAddress.parseOrNull(it)?.takeIf { p -> p.canonicalBase58 == it }?.canonicalBase58 }
                    ?: throw UserError("A identidade confidencial completa (97 bytes) não pôde ser conferida.")
                val ownShielded = setOfNotNull(privacyAddress)
                verdict(policy.checkShielded(fullShielded, counted, now, ownShielded))
            }
            "withdraw_sol" -> {
                val dest = counterparty ?: throw UserError("O destino da operação não pôde ser conferido.")
                // H-06: only the return to the active wallet is exempt from the allowlist; any other
                // own wallet (e.g. imported) must be a matured contact in allowlist mode, and always
                // counts against the daily limit (see privacyCounts).
                verdict(policy.check(dest, if (privacyCounts(operation, dest)) counted else 0L, now, setOfNotNull(privacyReturnAddress())))
            }
            else -> throw UserError("Operação confidencial não reconhecida.")
        }
    }

    private fun verdict(v: com.lockwallet.app.policy.SendPolicy.Verdict) {
        policyVersion++
        if (v is com.lockwallet.app.policy.SendPolicy.Verdict.Blocked) {
            val r = v.reason
            if (r.startsWith(com.lockwallet.app.policy.SendPolicy.LIMIT_PREFIX)) {
                val left = r.removePrefix(com.lockwallet.app.policy.SendPolicy.LIMIT_PREFIX).toLongOrNull() ?: 0L
                throw UserError("Acima do limite diário. Disponível nas próximas 24 h: ${Fmt.sol(left)} SOL.")
            }
            if (r.startsWith(com.lockwallet.app.policy.SendPolicy.TOKEN_LIMIT_PREFIX)) {
                // M-15: "tokenlimit:<mint>|<remaining native units>".
                val payload = r.removePrefix(com.lockwallet.app.policy.SendPolicy.TOKEN_LIMIT_PREFIX)
                val mint = payload.substringBefore("|")
                val left = payload.substringAfter("|", "").toLongOrNull() ?: 0L
                val name = tokenSymbols[mint] ?: "token"
                val cap = policy.dailyTokenLimitUnits(mint)
                if (cap <= 0L) throw UserError(
                    "Envio de $name bloqueado: com o limite diário ativo, cada token precisa de um limite diário " +
                        "próprio. Defina-o na tela de envio do token."
                )
                val decimals = tokens.valueOrNull()?.firstOrNull { it.state.mint.toBase58() == mint }?.mint?.decimals
                val leftStr = if (decimals != null) "${Fmt.units(left, decimals)} $name" else "$left unidades de $name"
                throw UserError("Acima do limite diário de $name. Disponível nas próximas 24 h: $leftStr.")
            }
            throw UserError(r)
        }
    }

    /**
     * L-23: records the full SOL outflow — amount + network fee — so the rolling 24 h window sees what really
     * left the wallet. The fee is the prepared transaction's shown fee (the upper bound computed from the exact
     * bytes, never below the protocol fee); recording the bound can only block a later send earlier, never later.
     * [signature] makes the recording idempotent (M-16): retrying the same signed bytes never counts twice.
     */
    private suspend fun recordPolicySpend(amountLamports: Long, feeLamports: Long = 0L, signature: String? = null) {
        val lamports = if (amountLamports > Long.MAX_VALUE - feeLamports) Long.MAX_VALUE else amountLamports + feeLamports
        if (lamports <= 0L) return
        if (signature != null && policy.isSpendRecorded(signature)) return
        // Always recorded (even with no limit set) so a limit enabled later already sees today's sends.
        // M-16: the debit is persisted BEFORE the broadcast, never after it. The old order
        // (broadcast, then a slow dual-RPC clock fetch, then the write) lost the whole debit
        // whenever the process died during the fetch or the journal write after sendTransaction
        // threw. The unanchored ledger is written first — a purely local, synchronous write with
        // no network call in front of it — so the debit survives a process death at any later
        // point; the verified network clock only anchors it afterwards (best effort; settle()
        // anchors it on the next check if the clock is unreachable now). A signed transaction
        // that may land counts as spent, matching the existing conservative rule for UNKNOWN
        // records. [signature] makes the recording idempotent: retrying the same signed bytes
        // (same deterministic Ed25519 signature) never counts the debit twice. A submit that
        // throws before any broadcast may over-count one debit for up to 24 h — fails closed
        // toward the limit, never the other way. Never consult System.currentTimeMillis() (R5).
        policy.recordUnanchoredSpend(lamports)
        if (signature != null) policy.markSpendRecorded(signature)
        val netNow = fetchNetworkTimeOrNull()
        if (netNow != null) policy.reconcileUnanchored(netNow)
        policyVersion++
    }

    /** M-15: mirror of [recordPolicySpend] for a token send, in the mint's native units. */
    private suspend fun recordTokenSpend(mint: String, units: Long) {
        if (units <= 0L) return
        // Always recorded (even with no limit set) so a limit enabled later already sees today's token sends.
        val netNow = fetchNetworkTimeOrNull()
        if (netNow != null) {
            policy.reconcileUnanchored(netNow)
            policy.recordTokenSpend(mint, units, netNow)
        } else {
            policy.recordUnanchoredTokenSpend(mint, units)
        }
        policyVersion++
    }

    /**
     * V-02 CTSW (red team 5.6.0, nota 7,2): a contact only counts as "known" outside its freshness window.
     * A contact created or renamed in the last 24 h (or whose time was never anchored to the verified network
     * clock — [com.lockwallet.app.policy.SendPolicy.UNANCHORED_CONTACT_TIME] — or when no verified clock is
     * available right now) is still a NEW destination: the review demands the acknowledgement and the typed
     * tail, so recreating a trusted-looking contact with someone else's address cannot bypass the confirmation
     * the user was trained to rely on.
     */
    private fun isNewDestination(address: String, nowMs: Long? = null): Boolean {
        val contact = policy.contact(address)
        // H-06: only the active wallet's own address is "known" by construction. Any other wallet
        // held in this app (imported or created) is a new destination until it is in the recipient
        // history or a matured contact — otherwise importing an attacker's wallet would also
        // dispense the acknowledgement and the typed tail.
        if (contact == null) return address !in prefs.recipients && address != privacyReturnAddress()
        val now = nowMs ?: return true // no verified network clock: fail closed, keep the confirmation.
        val freshSince = now - com.lockwallet.app.policy.SendPolicy.COOLDOWN_MS
        return contact.addedAtMs > freshSince || (contact.editedAtMs != null && contact.editedAtMs > freshSince)
    }

    private fun confirmSuffixFor(address: String, isNew: Boolean): String? =
        if (isNew && policy.confirmNewAddress) address.takeLast(4) else null

    private fun contactLine(address: String): List<Pair<String, String>> =
        policy.contact(address)?.let { listOf("Contato" to it.name) } ?: emptyList()

    /** Tightening changes: immediate, no PIN. */
    fun enableAllowlist() { policy.enableAllowlist(); policyVersion++; notice = null }
    fun setConfirmNewAddress(on: Boolean) {
        if (on) { policy.confirmNewAddress = true; policyVersion++ }
        else c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.ConfirmNewOff)))
    }
    fun cancelPolicyChange() { policy.cancelPending(); policyVersion++ }

    /** Daily limit from the settings sheet: lower/enable now; raise/remove asks for the PIN first. */
    fun requestDailyLimit(text: String) = c.launchOp {
        val lamports = if (text.isBlank()) 0L else UserAmount.sol(text)
        if (policy.limitChangeLoosens(lamports)) {
            c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.Limit(lamports))))
        } else {
            policy.requestLimit(lamports, policyNow()); policyVersion++
        }
    }

    /** M-15: per-mint daily token cap in native units (blank = remove the cap, i.e. block the token). */
    fun requestTokenLimit(mint: String, text: String, decimals: Int) = c.launchOp {
        val units = if (text.isBlank()) 0L else UserAmount.units(text, decimals)
        if (policy.tokenLimitChangeLoosens(mint, units)) {
            c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.TokenLimit(mint, units))))
        } else {
            policy.requestTokenLimit(mint, units, policyNow()); policyVersion++
        }
    }

    /** Called after the PIN for a loosening change. */
    internal suspend fun applyPolicyLoosening(change: PolicyChange) {
        // L-24: a second loosening while another is pending is refused by SendPolicy (IllegalStateException);
        // surface it as a user-facing error instead of the generic "unexpected" message.
        try {
            when (change) {
                PolicyChange.ConfirmNewOff -> policy.confirmNewAddress = false
                PolicyChange.AllowlistOff -> if (policy.allowlistOnly) policy.requestAllowlistOff(policyNow())
                is PolicyChange.Limit -> policy.requestLimit(change.lamports, policyNow())
                is PolicyChange.TokenLimit -> policy.requestTokenLimit(change.mint, change.units, policyNow())
            }
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: S.UNEXPECTED)
        }
        policyVersion++
    }

    /** Applies matured pending changes and reconciles unanchored spends/contacts using verified network time. */
    suspend fun settlePolicy() {
        if (policy.pending() == null && policy.unanchoredSpendLamports() == 0L && !policy.needsTokenSettle() &&
            policy.contacts().none { it.addedAtMs == com.lockwallet.app.policy.SendPolicy.UNANCHORED_CONTACT_TIME }
        ) return
        runCatching { net { net.networkTimeMs() } }.getOrNull()?.let { policy.settle(it); policyVersion++ }
    }

    /** Registers a contact after PIN authorization (V-02 CTSW). The UI always goes through
     *  [requestAddContact] → Authorize(PIN); there is deliberately no direct public entry point. */
    internal suspend fun applyAddContact(address: String, name: String) {
        val trimmed = address.trim()
        val pub = SolanaPublicKey.fromBase58OrNull(trimmed)?.takeIf { it.toBase58() == trimmed }
        val shielded = if (pub == null) {
            ParsedShieldedAddress.parseOrNull(trimmed)?.takeIf { it.canonicalBase58 == trimmed }
        } else null
        if (pub == null && shielded == null) throw UserError(S.BAD_ADDRESS)
        val canonical = pub?.toBase58() ?: shielded!!.canonicalBase58
        val kind = if (shielded != null) {
            com.lockwallet.app.policy.SendPolicy.ContactKind.SHIELDED
        } else {
            com.lockwallet.app.policy.SendPolicy.ContactKind.PUBLIC
        }
        // Never use System.currentTimeMillis() (R5): when allowlist mode is off and offline, mark as unanchored
        // so enabling allowlist mode cannot be bypassed by a rolled-back device clock.
        val now = if (policy.allowlistOnly) {
            policyNow()
        } else {
            fetchNetworkTimeOrNull() ?: com.lockwallet.app.policy.SendPolicy.UNANCHORED_CONTACT_TIME
        }
        try {
            policy.addContact(canonical, name, now, kind)
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: S.BAD_ADDRESS)
        }
        policyVersion++
    }

    /** V-02 CTSW: creating a contact changes where money can go — validate now, then require the PIN. */
    fun requestAddContact(address: String, name: String) = c.launchOp {
        val trimmed = address.trim()
        val pub = SolanaPublicKey.fromBase58OrNull(trimmed)?.takeIf { it.toBase58() == trimmed }
        val shielded = if (pub == null) {
            ParsedShieldedAddress.parseOrNull(trimmed)?.takeIf { it.canonicalBase58 == trimmed }
        } else null
        if (pub == null && shielded == null) throw UserError(S.BAD_ADDRESS)
        if (name.isBlank()) throw UserError("Informe um nome para o contato.")
        val canonical = pub?.toBase58() ?: shielded!!.canonicalBase58
        c.go(Screen.Authorize(AuthPurpose.AddContact(canonical, name.trim().take(com.lockwallet.app.policy.SendPolicy.MAX_NAME))))
    }

    /** V-02 CTSW: renaming a contact re-arms its 24 h freshness — validate now, then require the PIN. */
    fun requestRenameContact(address: String, name: String) = c.launchOp {
        if (policy.contact(address) == null) throw UserError("Contato não encontrado.")
        val clean = name.trim().take(com.lockwallet.app.policy.SendPolicy.MAX_NAME)
        if (clean.isEmpty()) throw UserError("Informe um nome para o contato.")
        c.go(Screen.Authorize(AuthPurpose.RenameContact(address, clean)))
    }

    fun requestRemoveContact(address: String) = c.launchOp {
        if (policy.contact(address) == null) throw UserError("Contato não encontrado.")
        c.go(Screen.Authorize(AuthPurpose.RemoveContact(address)))
    }

    /** Applies the rename after PIN. The verified network time re-arms the freshness window (fail closed
     *  with the unanchored sentinel when the network clock is unreachable; settle() reconciles it later). */
    internal suspend fun applyRenameContact(address: String, name: String) {
        val now = fetchNetworkTimeOrNull() ?: com.lockwallet.app.policy.SendPolicy.UNANCHORED_CONTACT_TIME
        try {
            policy.renameContact(address, name, now)
            policyVersion++
        } catch (e: IllegalArgumentException) { c.error = e.message }
    }

    /** Applies the removal after PIN. Removing only tightens the policy. */
    internal fun applyRemoveContact(address: String) {
        try {
            policy.removeContact(address)
        } catch (e: IllegalArgumentException) {
            c.error = e.message
            return
        }
        // M-26 (partial): a removed contact must not keep its "known destination" status — the recipient
        // history would otherwise keep dispensing the typed-tail confirmation for that address forever.
        // Removing the address from the history restores the new-destination confirmation on the next send.
        prefs.recipients = prefs.recipients - address
        policyVersion++
    }

    /** M-25: drops only the unreadable address-book entries, keeping every readable contact. */
    fun repairContacts() {
        policy.discardDamagedEntries()
        policyVersion++
    }

    // ------------------------------------------------------------------ send SOL

    fun reviewSol(toText: String, amountText: String, max: Boolean) = c.launchOp { doReviewSol(toText, amountText, max) }

    private suspend fun doReviewSol(toText: String, amountText: String, max: Boolean) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val to = SolanaPublicKey.fromBase58OrNull(toText.trim()) ?: throw UserError(S.BAD_ADDRESS)
        if (to == w.address) throw UserError(S.SELF_SEND)
        // Verified network clock for the contact-freshness check (V-02 CTSW); null offline fails closed.
        val destNowMs = fetchNetworkTimeOrNull()
        val (intent, info) = net { buildSol(w, to, amountText, max, destNowMs) }
        prepare(intent, info) { doReviewSol(toText, amountText, max) }
    }

    /** H-07: the exact single-source warning, shared verbatim by the traditional send and Lightning. */
    private fun singleSourceWarning(): String = com.lockwallet.app.ui.tr(
        en = "State read from a single RPC or custom primary without independent cross-verification.",
        zh = "状态来自单一 RPC 或自定义主节点，未经独立交叉验证。",
        hi = "स्वतंत्र क्रॉस-सत्यापन के बिना एकल RPC या कस्टम प्राथमिक नोड से स्थिति पढ़ी गई।",
        es = "Estado leído de un solo RPC o primario personalizado sin verificación cruzada independiente.",
        ar = "تمت قراءة الحالة من خادم RPC واحد أو خادم مخصص دون تحقق مستقل متقاطع.",
        fr = "État lu depuis un seul RPC ou un nœud personnalisé sans vérification croisée indépendante.",
        bn = "স্বতন্ত্র ক্রস-যাচাই ছাড়াই একক RPC বা কাস্টম প্রাইমারি থেকে অবস্থা পড়া হয়েছে।",
        pt = "Estado lido de um único RPC ou servidor personalizado sem confirmação independente.",
        id = "Status dibaca dari satu RPC atau server kustom tanpa verifikasi silang independen.",
        ur = "آزاد کراس تصدیق کے بغیر واحد RPC یا کسٹم سرور سے اسٹیٹ پڑھی گئی۔",
    )

    private fun buildSol(w: WalletInfo, to: SolanaPublicKey, amountText: String, max: Boolean, destNowMs: Long? = null): Pair<TxIntent, ReviewInfo> {
        val me = w.address
        val balRead = reader.balanceVerified(me)
        val bal = balRead.value
        val rent0 = reader.rentExempt(0)
        val destRead = reader.accountVerified(to)
        val dest = destRead.value
        if (dest?.executable == true) throw UserError(S.DEST_EXECUTABLE)
        // Fixed compute budget so the exact fee (base + priority) is known before the amount ("send max").
        val budget = coordinator.budgetFor(com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS, listOf(me, to))
        val fee = budget.totalFeeLamports
        val amount = if (max) bal - fee else UserAmount.sol(amountText)
        // Subtraction form: a huge typed amount can never overflow past the balance check.
        if (amount <= 0 || amount > bal - fee) throw UserError(S.insufficient(bal, fee))
        val remaining = bal - amount - fee
        if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - fee))
        if (dest == null && amount < rent0) throw UserError(S.newAccountMin(rent0))
        val warnings = mutableListOf<String>()
        if (!balRead.crossChecked || !destRead.crossChecked || prefs.customRpc) {
            warnings += singleSourceWarning()
        }
        poisoning(to, w)?.let { warnings += it }
        if (dest != null && dest.owner != ProgramIds.SYSTEM) warnings += S.destOwnedBy(dest.owner.toBase58())
        if (!Ed25519Curve.isOnCurve(to.toByteArray())) warnings += S.DEST_OFF_CURVE
        if (dest == null) warnings += S.DEST_NEW
        val isNew = isNewDestination(to.toBase58(), destNowMs)
        val intent = TxIntent(TxKind.SEND_SOL, me, "${Fmt.sol(amount)} SOL → ${to.toBase58().take(4)}…${to.toBase58().takeLast(4)}", to.toBase58(), amount, 9, null,
            listOf(SystemIx.transfer(me, to, amount)), autoBudget = true, budget = budget)
        val info = ReviewInfo("Enviar SOL", contactLine(to.toBase58()) + listOf(
            "Valor" to "${Fmt.sol(amount)} SOL" + if (max) " (máximo: saldo final 0)" else "",
            "Saldo depois" to "${Fmt.solGrouped(remaining)} SOL",
        ), warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
        return intent to info
    }

    /** Address poisoning (spec §13.6): see [com.lockwallet.app.policy.Lookalike]. */
    internal fun poisoning(to: SolanaPublicKey, w: WalletInfo, extraKnown: Iterable<String> = emptyList()): String? {
        val t = to.toBase58()
        val known = com.lockwallet.app.policy.knownWithEmbedded(
            prefs.recipients + c.wallets.map { it.address.toBase58() } + policy.contacts().map { it.address } + extraKnown)
        val look = com.lockwallet.app.policy.Lookalike.find(t, known.distinct())
        return look?.let { S.similarTo(it) }
    }

    /** Builds, analyses, prices and simulates; then shows the Review screen (refusals are shown there too). */
    internal suspend fun prepare(intent: TxIntent, info: ReviewInfo, again: suspend () -> Unit) {
        // L-19: the three prepared slots are independent — arming one discards the other two, so a
        // stale review can never be signed against a balance another flow already spent.
        val epoch = prepareEpoch.get()
        discardPrepared()
        cancelLightning()
        cancelPrivacyReview()
        enforcePolicy(intent)
        val p = net { coordinator.prepare(if (intent.autoBudget) intent else intent.withAutoBudget()) }
        // L-20: a cancel or a lock may have fired while suspended on RPC above. Never resurrect
        // the slot (or navigate to Review) after that — drop the fresh prepare instead.
        if (prepareEpoch.get() != epoch || c.locked) { coordinator.cancel(p); return }
        // L-81: the ReviewInfo lines were computed with the pre-budget fee; once the prepare has
        // run, the prepared values are exact — show the simulated balance-after and the final fee.
        val lines = if (p.signable) info.lines.map { (k, v) ->
            when (k) {
                "Saldo depois" -> k to (p.simulatedPayerLamports?.let { "${Fmt.solGrouped(it)} SOL" } ?: v)
                "Taxa" -> k to (p.feeLamports?.let { "${Fmt.sol(it)} SOL" } ?: v)
                else -> k to v
            }
        } else info.lines
        prepared = p; review = if (lines == info.lines) info else info.copy(lines = lines)
        retry = again
        c.go(Screen.Review)
    }

    /** Discards the armed traditional transaction without navigating (L-19: home() must do this too). */
    fun discardPrepared() { prepared?.let { coordinator.cancel(it) }; prepared = null; review = null }

    fun cancelReview() { prepareEpoch.incrementAndGet(); discardPrepared(); c.home() }

    /** "Assinar": refresh validity first; the PIN screen follows. */
    fun authorize() = c.launchOp {
        val p = prepared ?: return@launchOp
        val w = wallet() ?: return@launchOp
        if (!p.signable || p.intent.wallet != w.address) return@launchOp
        // M-22: re-check intent vs decoded bytes here, not only in prepare(): `prepared` lives in
        // mutable memory, and a swapped object (or a message replaced between Review and the PIN
        // prompt) must never reach signing even if it carries a consistent-looking hash.
        if (reconcileIntentWithOps(p.intent, p.analysis.ops).isNotEmpty()) {
            notice = TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.INTENT_MISMATCH)
            return@launchOp
        }
        if (!net { coordinator.stillValid(p) }) { notice = S.BLOCKHASH_EXPIRED; return@launchOp }
        enforcePolicy(p.intent)
        c.go(Screen.Authorize(AuthPurpose.Sign(w.id)))
    }

    fun reviewAgain() { val r = retry ?: return; notice = null; c.launchOp { r() } }

    // ------------------------------------------------------------------ Envio Relâmpago (Carga Rápida)

    fun cancelLightning() {
        lightningPrepared?.let { coordinator.cancel(it) }
        lightningPrepared = null
        lightningSelectedDest = null
        lightningVerifiedWarning = null
        clearLightningDestChecks()
        lightningReview = null
        lightningRetry = null
    }

    fun lightningRemainingCooldownMs(): Long {
        val clk = c.provider.attemptClock()
        val netMs = lastNetworkTimeMs.takeIf { it > 0L }
        return lightningPolicy.remainingCooldownMs(netMs, clk.bootCount(), clk.elapsedRealtimeMs())
    }

    /** Stake protocol minimum (getStakeMinimumDelegation), cached for the stake screens; null while unknown/offline. */
    var stakeMinimumLamports by mutableStateOf<Long?>(null)
        private set

    suspend fun refreshStakeMinimum() {
        if (stakeMinimumLamports != null) return
        runCatching { net { reader.minimumDelegation() } }.getOrNull()?.let { stakeMinimumLamports = it }
    }

    suspend fun refreshLightningCooldownClock() {
        fetchNetworkTimeOrNull()
        lightningVersion++
    }

    fun validateLightningLabel(rawLabel: String) {
        val clean = rawLabel.trim()
        if (clean.isEmpty() || clean.length > com.lockwallet.app.policy.LightningPolicy.MAX_LABEL) {
            throw UserError("Informe uma identificação válida (1 a ${com.lockwallet.app.policy.LightningPolicy.MAX_LABEL} caracteres).")
        }
        if (clean.any { it.isISOControl() }) {
            throw UserError("Identificação contém caracteres inválidos.")
        }
    }

    /** Returns the dual-endpoint verified network time (epoch ms) on success; used as the cooldown anchor
     *  fallback captured at request time so the post-auth save survives transient RPC failures. */
    suspend fun validateNewLightningAddress(rawAddress: String, rawLabel: String): Long {
        if (lightningPolicy.isTampered()) throw UserError("Armazenamento do Envio Relâmpago inválido.")
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val clean = rawAddress.trim()
        val key = SolanaPublicKey.fromBase58OrNull(clean) ?: throw UserError(S.BAD_ADDRESS)
        if (key.toBase58() != clean) throw UserError(S.BAD_ADDRESS)
        if (key == w.address) throw UserError(S.SELF_SEND)
        validateLightningLabel(rawLabel)
        if (lightningPolicy.trustedAddress(key.toBase58()) != null) {
            throw UserError("Este endereço já está cadastrado.")
        }
        // H-08: a lookalike of a known address must never become a trusted address — the planting step
        // itself is refused (PIN+biometria+cooldown are unchanged for legitimate addresses). The address
        // can still be paid through the normal send flow, which warns instead of blocking.
        poisoning(key, w, extraKnown = lightningPolicy.trustedAddresses().map { it.address })?.let { throw UserError(it) }
        val netNow = policyNow()
        val clk = c.provider.attemptClock()
        val rem = lightningPolicy.remainingCooldownMs(netNow, clk.bootCount(), clk.elapsedRealtimeMs())
        if (rem > 0L) {
            throw UserError("Aguarde ${com.lockwallet.app.policy.LightningPolicy.formatRemaining(rem)} para cadastrar um novo endereço confiável.")
        }
        return netNow
    }

    /** Registers the address after PIN+bio authorization. [fallbackNetworkMs] is the verified network time
     *  captured when the request was validated: if the fresh dual-endpoint quote fails right now (public
     *  RPCs rate-limit easily), the save still anchors to a verified time instead of discarding the user's
     *  authentication. The monotonic anchor is always taken now, so the effective cooldown never shortens. */
    internal suspend fun applyAddLightningAddress(rawAddress: String, rawLabel: String, fallbackNetworkMs: Long = 0L) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val key = SolanaPublicKey.fromBase58OrNull(rawAddress.trim()) ?: throw UserError(S.BAD_ADDRESS)
        if (key == w.address) throw UserError(S.SELF_SEND)
        val netNow = try {
            policyNow()
        } catch (e: UserError) {
            // V-15 CDFB (red team 5.6.0, nota 3,8): the request-time fallback is floored by the highest verified
            // network time seen in this session, so it can never anchor the 1 h cooldown in the past.
            if (fallbackNetworkMs > 0L) maxOf(fallbackNetworkMs, lastNetworkTimeMs) else throw e
        }
        val clk = c.provider.attemptClock()
        try {
            // Disk write + Keystore MAC + fsync stay off the main thread (net = Dispatchers.IO).
            net { lightningPolicy.addTrustedAddress(key.toBase58(), rawLabel, netNow, clk.bootCount(), clk.elapsedRealtimeMs()) }
            lightningVersion++
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: S.BAD_ADDRESS)
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: "Não foi possível salvar o endereço.")
        }
    }

    internal fun applyRenameLightningAddress(address: String, label: String) {
        try {
            lightningPolicy.renameTrustedAddress(address, label)
            lightningVersion++
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: "Não foi possível renomear o endereço.")
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: "Armazenamento do Envio Relâmpago inválido.")
        }
    }

    internal fun applyRemoveLightningAddress(address: String) {
        try {
            lightningPolicy.removeTrustedAddress(address)
            lightningVersion++
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: "Endereço não encontrado.")
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: "Armazenamento do Envio Relâmpago inválido.")
        }
    }

    internal fun applyLightningMultiplier(multiplier: com.lockwallet.data.rpc.LightningMultiplier) {
        try {
            lightningPolicy.setMultiplier(multiplier)
            lightningVersion++
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: "Armazenamento do Envio Relâmpago inválido.")
        }
    }

    /**
     * Queries live prioritization quotes once for all four multipliers (2x..5x), working even when
     * no trusted addresses are registered yet so Settings and Send always show real fees (§3.4).
     */
    suspend fun refreshLightningAllEstimates(trustedAddress: String? = null) {
        val w = wallet()
        val writable = buildList {
            if (w != null) add(w.address)
            trustedAddress?.let { SolanaPublicKey.fromBase58OrNull(it) }?.let { add(it) }
        }
        lightningFeeError = null
        try {
            val all = net {
                coordinator.lightningBudgetsForAll(
                    com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS,
                    writable,
                )
            }
            lightningAllBudgets = all
            lightningQuotesLive = true
            lightningEstimatedBudget = all[lightningPolicy.multiplier()]
        } catch (_: RpcException) {
            lightningAllBudgets = com.lockwallet.data.rpc.TxCoordinator.floorLightningBudgets()
            lightningQuotesLive = false
            lightningEstimatedBudget = null
            lightningFeeError = S.FEE_UNKNOWN
        }
    }

    /** Estimates the Lightning ComputeBudget exclusively via [TxCoordinator.lightningBudgetFor]. */
    suspend fun refreshLightningEstimate(trustedAddress: String, multiplier: com.lockwallet.data.rpc.LightningMultiplier) {
        val w = wallet() ?: return
        val dest = SolanaPublicKey.fromBase58OrNull(trustedAddress) ?: return
        lightningFeeError = null
        try {
            val all = net {
                coordinator.lightningBudgetsForAll(
                    com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS,
                    listOf(w.address, dest),
                )
            }
            lightningAllBudgets = all
            lightningQuotesLive = true
            lightningEstimatedBudget = all[multiplier]
        } catch (_: RpcException) {
            lightningQuotesLive = false
            lightningEstimatedBudget = null
            lightningFeeError = S.FEE_UNKNOWN
        }
    }

    /**
     * Prepares an Envio Relâmpago SOL transfer strictly to a previously registered
     * trusted address, using an isolated [TxCoordinator.lightningBudgetFor] compute budget.
     *
     * H-08: [typedTail]/[acked] carry the destination confirmation collected on the Lightning send
     * screen (typed tail for a new destination, acknowledgement otherwise). The model re-verifies
     * them against the freshly computed defences before any authorization — a direct call without
     * the confirmation pauses the send instead of authorizing it.
     *
     * M-24: the prepared transfer is shown on the Lightning Review screen (decoded ops,
     * simulation, binding hash, analyzer warnings) and only authorized from there —
     * the biometric/PIN step still happens afterwards via [authorizeLightning].
     */
    fun sendLightningSol(
        trustedAddress: String,
        amountText: String,
        multiplier: com.lockwallet.data.rpc.LightningMultiplier,
        typedTail: String? = null,
        acked: Boolean = false,
    ) = c.launchOp { doSendLightningSol(trustedAddress, amountText, multiplier, typedTail, acked) }

    private suspend fun doSendLightningSol(
        trustedAddress: String,
        amountText: String,
        multiplier: com.lockwallet.data.rpc.LightningMultiplier,
        typedTail: String? = null,
        acked: Boolean = false,
    ) {
        // M-12: capture the session epoch before any suspension. If the vault locks while the RPC
        // prepare is in flight (e.g. onStop -> lockNow), onLock() cancels the old lightningPrepared
        // — but without this check the coroutine would resume, create a *new* lightningPrepared
        // and fire the biometric prompt over the lock screen. Abort instead; nothing is signed.
        val startEpoch = c.lifecycleEpochSnapshot
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        if (lightningPolicy.isTampered()) throw UserError("Armazenamento do Envio Relâmpago inválido.")
        val trusted = lightningPolicy.trustedAddress(trustedAddress)
            ?: throw UserError("Selecione um endereço previamente cadastrado nos Endereços confiáveis.")
        val to = SolanaPublicKey.fromBase58OrNull(trusted.address) ?: throw UserError(S.BAD_ADDRESS)
        if (to == w.address) throw UserError(S.SELF_SEND)
        val amount = UserAmount.sol(amountText)
        // M-14: the 0.5 SOL per-transfer cap applies in both modes — a biometric session must
        // never sign a Lightning transfer above it. Fail fast here so the user is told before
        // the biometric prompt; signLightningAndSubmit re-checks under spendMutex.
        if (amount > com.lockwallet.app.policy.LightningPolicy.MAX_LAMPORTS_PER_TRANSFER) {
            throw UserError("O limite máximo do Envio Relâmpago é de 0,5 SOL por transferência.")
        }
        // R4-S1: Envio Relâmpago obeys the same send protections as a regular send (contacts-only mode with its
        // 24 h aging and the daily limit). A trusted address only shortens the review, never the protections.
        enforceLightningPolicy(to.toBase58(), amount)
        // MERGE wart fix (RELATORIO §6.3 item 7): a failed re-prepare must NOT clear the old
        // review — lightningReview/lightningRetry are only replaced after a successful re-prepare
        // (assignment below), exactly like the traditional flow, where prepare() only assigns
        // `prepared`/`review` after coordinator.prepare() succeeds. Clearing here left the
        // Lightning Review screen showing "Nada para revisar." on any re-prepare failure.
        lightningVerifiedWarning = null
        var singleSourceBalance = false
        var destWasNull = false
        var destOwner: SolanaPublicKey? = null
        val (intent, budget, remaining) = net {
            val me = w.address
            // H-07: same dual-RPC verification as the traditional send (buildSol). The DEST_EXECUTABLE
            // gate is the only defence against total loss to a program account, so it must rest on two
            // independent RPCs: a single-source answer cannot be trusted for it — fail closed.
            val balRead = reader.balanceVerified(me)
            val bal = balRead.value
            val rent0 = reader.rentExempt(0)
            val destRead = reader.accountVerified(to)
            val dest = destRead.value
            if (!destRead.crossChecked) throw UserError(S.LIGHTNING_DEST_UNVERIFIED)
            if (dest?.executable == true) throw UserError(S.DEST_EXECUTABLE)
            val b = coordinator.lightningBudgetFor(
                com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS,
                listOf(me, to),
                multiplier,
            )
            val fee = b.totalFeeLamports
            if (amount <= 0L || amount > bal - fee) throw UserError(S.insufficient(bal, fee))
            val rem = bal - amount - fee
            if (rem in 1 until rent0) throw UserError(S.residual(rent0, bal - fee))
            if (dest == null && amount < rent0) throw UserError(S.newAccountMin(rent0))
            // H-07: a lying balance alone can only fail the transaction on-chain, so a single-source
            // balance (or a custom primary) warns instead of blocking — but the warning must reach the
            // user before signing (biometric prompt / PIN screen), alongside the Lightning Review.
            singleSourceBalance = !balRead.crossChecked || prefs.customRpc
            destWasNull = dest == null
            destOwner = dest?.owner
            Triple(
                TxIntent(
                    TxKind.SEND_SOL,
                    me,
                    // L-43: the PIN screen shows only this summary before signing, so the abbreviated
                    // destination rides along with the label — two trusted entries both called
                    // "Corretora" are otherwise indistinguishable at the moment of authorization.
                    "Relâmpago (${multiplier.label}): ${Fmt.sol(amount)} SOL → ${trusted.label} (${to.toBase58().take(4)}…${to.toBase58().takeLast(4)})",
                    to.toBase58(),
                    amount,
                    9,
                    null,
                    listOf(SystemIx.transfer(me, to, amount)),
                    autoBudget = true,
                    budget = b,
                ),
                b,
                rem,
            )
        }
        // M-12: the vault locked while the balance/budget reads were in flight — abort before
        // writing any prepared state or authorizing.
        if (startEpoch != c.lifecycleEpochSnapshot) throw UserError("Sessão encerrada por segurança. Confirme de novo.")
        // L-23: the fee is part of the outflow — enforce on amount + shown fee now that the budget is known.
        enforceLightningPolicy(to.toBase58(), amount, budget.totalFeeLamports)
        // H-07: assigned here (caller side), not inside net {} — same pattern as lightningEstimatedBudget.
        lightningVerifiedWarning = if (singleSourceBalance) singleSourceWarning() else null
        lightningEstimatedBudget = budget
        // L-19: arming a Lightning transfer discards the traditional and privacy slots too.
        discardPrepared()
        cancelPrivacyReview()
        lightningPrepared?.let { coordinator.cancel(it) }
        val prep = net { coordinator.prepare(intent, TxCoordinator.MAX_LIGHTNING_PRIORITY) }
        // M-12: the vault locked while prepare was in flight — drop the fresh prepare (it must
        // never become the new lightningPrepared) and abort before any authorization.
        if (startEpoch != c.lifecycleEpochSnapshot) {
            coordinator.cancel(prep)
            throw UserError("Sessão encerrada por segurança. Confirme de novo.")
        }
        if (!prep.signable) {
            val reason = prep.blockers.firstOrNull()?.let { TxText.blocker(it) }
                ?: prep.analysis.blockers.firstOrNull()?.let { TxText.finding(it) }
                ?: S.FEE_UNKNOWN
            coordinator.cancel(prep)
            lightningVerifiedWarning = null
            throw UserError(reason)
        }
        // H-08: the same destination defences as a normal send — lookalike warning, new-destination
        // acknowledgement and the typed tail. They run after the prepare so balance/fee/policy failures
        // still surface first. The pause happens before the Review is built, so the Lightning screen
        // shows the warnings/confirmation; the next tap re-runs this function and the model
        // re-verifies the confirmation before any authorization.
        val (warnings, ackText, suffix) = lightningProtections(to, w, fetchNetworkTimeOrNull())
        lightningDestChecksAddress = to.toBase58()
        lightningDestWarnings = warnings
        lightningDestAck = ackText
        lightningDestSuffix = suffix
        if (suffix != null && typedTail != suffix) {
            coordinator.cancel(prep)
            return
        }
        if (suffix == null && ackText != null && !acked) {
            coordinator.cancel(prep)
            return
        }
        lightningPrepared = prep
        lightningSelectedDest = to.toBase58()
        // M-24: same destination warnings as the traditional send review (buildSol). Named
        // reviewWarnings (not `warnings`) because the H-08 dest-check list above already owns
        // that name in this scope; the Review shows this fuller set.
        val reviewWarnings = mutableListOf<String>()
        if (destWasNull) reviewWarnings += S.DEST_NEW
        destOwner?.let { if (it != ProgramIds.SYSTEM) reviewWarnings += S.destOwnedBy(it.toBase58()) }
        if (!Ed25519Curve.isOnCurve(to.toByteArray())) reviewWarnings += S.DEST_OFF_CURVE
        poisoning(to, w)?.let { reviewWarnings += it }
        lightningReview = ReviewInfo(
            "Envio Relâmpago",
            listOf(
                "Valor" to "${Fmt.sol(amount)} SOL",
                "Identificação" to trusted.label,
                "Saldo depois" to "${Fmt.solGrouped(remaining)} SOL",
            ),
            reviewWarnings,
            ackText = null,
        )
        lightningRetry = { doSendLightningSol(trustedAddress, amountText, multiplier, typedTail, acked) }
        c.go(Screen.LightningReview)
    }

    /** M-24: "Confirmar" on the Lightning Review screen — revalidates, then asks biometrics/PIN. */
    fun authorizeLightning() = c.launchOp {
        val p = lightningPrepared ?: return@launchOp
        val w = wallet() ?: return@launchOp
        if (!p.signable || p.intent.wallet != w.address) return@launchOp
        if (!net { coordinator.stillValid(p) }) { notice = S.BLOCKHASH_EXPIRED; return@launchOp }
        try { enforceLightningPolicy(p.intent.counterparty ?: return@launchOp, p.intent.amountUnits ?: 0L) } catch (e: UserError) { notice = e.message; return@launchOp }
        c.authorizeLightningSendInOp()
    }

    /** M-24: "Revisar de novo" on the Lightning Review screen (expired blockhash / policy change). */
    fun reviewLightningAgain() { val r = lightningRetry ?: return; notice = null; c.launchOp { r() } }

    /** M-24: "Cancelar" on the Lightning Review screen — discards the prepared transfer. */
    fun cancelLightningReview() { cancelLightning(); c.home() }

    // M-14: [pinOnlyMode] no longer selects the cap — the 0.5 SOL per-transfer cap applies in
    // both modes (app-level check below + custody backstop), so the parameter is kept for the
    // M-24 call contract (biometric vs PIN authorization path), not for a different limit.
    internal suspend fun signLightningAndSubmit(s: UnlockedWallet, pinOnlyMode: Boolean) = spendMutex.withLock {
        val p = lightningPrepared
        val selectedDest = lightningSelectedDest
        val sig: ByteArray
        try {
            if (p == null || !p.signable || selectedDest == null || s.info.address != p.intent.wallet) {
                throw UserError("Nenhuma transferência Relâmpago pronta para assinatura.")
            }
            // M-22: same intent-vs-bytes re-check as the traditional path (mutable prepared state).
            if (reconcileIntentWithOps(p.intent, p.analysis.ops).isNotEmpty()) {
                throw UserError(TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.INTENT_MISMATCH))
            }
            if (lightningPolicy.isTampered() || lightningPolicy.trustedAddress(selectedDest) == null) {
                throw UserError("O destinatário não consta nos Endereços confiáveis.")
            }
            if (p.intent.counterparty != selectedDest) {
                throw UserError("O destinatário da transação diverge do endereço selecionado.")
            }
            val expectedDest = SolanaPublicKey.fromBase58OrNull(selectedDest)
                ?: throw UserError(S.BAD_ADDRESS)
            if (!net { coordinator.stillValid(p) }) {
                throw UserError(S.BLOCKHASH_EXPIRED)
            }
            val amount = p.intent.amountUnits ?: Long.MAX_VALUE
            // M-14: re-check the 0.5 SOL per-transfer cap under spendMutex, in both modes.
            // Custody enforces the same cap for biometric sessions as a backstop.
            val maxCap = com.lockwallet.app.policy.LightningPolicy.MAX_LAMPORTS_PER_TRANSFER
            if (amount > maxCap) {
                throw UserError("O limite máximo do Envio Relâmpago é de 0,5 SOL por transferência.")
            }
            // Re-verify contacts-only mode and the daily limit right before signing under spendMutex
            // (LW-RT-02 / §5.3; R4-S1: contacts-only mode was not applied to Envio Relâmpago).
            // L-23: the binding check, on the prepared transaction's shown fee.
            enforceLightningPolicy(selectedDest, amount, p.feeLamports ?: p.intent.budget?.totalFeeLamports ?: 0L)
            // M-20: same fresh-context revalidation as the traditional path. Lightning ops are
            // SOL-only, so the fresh context is empty and no RPC read happens; the call keeps both
            // signing paths under the same invariant.
            val freshCtx = net { revalidateContext(p) }
            sig = c.io { s.signLightningApproved(p.messageBytes, p.messageHash, expectedDest, maxCap, freshCtx) }
        } finally {
            s.close()
        }
        // M-16: record the debit BEFORE the broadcast (see recordPolicySpend).
        recordPolicySpend(p.intent.amountUnits ?: 0L, p.feeLamports ?: p.intent.budget?.totalFeeLamports ?: 0L, Base58.encode(sig))
        val rec = net { coordinator.submit(p, sig) }
        p.intent.counterparty?.let { prefs.recipients = prefs.recipients + it }
        records[rec.signature] = rec
        lightningPrepared = null
        lightningSelectedDest = null
        lightningVerifiedWarning = null
        clearLightningDestChecks()
        lightningReview = null
        lightningRetry = null
        c.go(Screen.TxStatus(rec.signature))
    }

    /**
     * M-20 (TOCTOU): re-reads the on-chain facts the prepared transaction depends on immediately
     * before signing and re-runs the analyzer with them. Refuses ([UserError]) when the fresh
     * analysis is not signable, or when it gains any context-dependent finding the prepare-time
     * analysis did not have — a frozen account, a newly set delegate, a changed mint policy or
     * decimals, an unknown or newly delinquent validator. A warning-level change also refuses:
     * the user reviewed the old state and must re-prepare to see the new one. Any RPC failure
     * reading the fresh state refuses as well: an unreadable context cannot vouch for the state
     * the user reviewed. Returns the fresh context for custody, which re-runs the same check as
     * the last line of defence. Blocking: call inside [net].
     */
    internal fun revalidateContext(p: PreparedTx): AnalysisContext {
        val freshCtx = try { reader.freshContextFor(p.analysis.ops) } catch (_: RpcException) { throw UserError(S.CONTEXT_CHANGED) }
        val fresh = TransactionAnalyzer.analyze(p.messageBytes, p.intent.wallet, freshCtx)
        if (!fresh.signable) throw UserError(S.CONTEXT_CHANGED)
        val gained = fresh.findings.intersect(TransactionAnalyzer.CONTEXT_DEPENDENT_FINDINGS) - p.analysis.findings.toSet()
        if (gained.isNotEmpty()) throw UserError(S.CONTEXT_CHANGED)
        return freshCtx
    }

    /** Called with the freshly unlocked session (closed here). Signs the approved bytes, persists, sends. */
    internal suspend fun signAndSubmit(s: UnlockedWallet) = spendMutex.withLock {
        val p = prepared
        val sig: ByteArray
        try {
            if (p == null || !p.signable || s.info.address != p.intent.wallet) { c.go(Screen.Home); return@withLock }
            // M-22: last check before the signature leaves custody — same re-check as authorize(),
            // under spendMutex, so nothing swapped in after the PIN prompt can be signed.
            if (reconcileIntentWithOps(p.intent, p.analysis.ops).isNotEmpty()) {
                notice = TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.INTENT_MISMATCH)
                c.go(Screen.Review); return@withLock
            }
            if (!net { coordinator.stillValid(p) }) { notice = S.BLOCKHASH_EXPIRED; c.go(Screen.Review); return@withLock }
            try { enforcePolicy(p.intent) } catch (e: UserError) { notice = e.message; c.go(Screen.Review); return@withLock }
            // L-21: a background lock may have fired while suspended above; onLock() cancels the
            // prepared slot, so re-check before the session signs anything. (A lock landing
            // during the sign call itself or the broadcast is no longer catchable here — the op
            // was already authorized and its bytes signed, so completing it is the safe outcome.)
            if (!p.signable || c.locked) return@withLock
            val freshCtx = try { net { revalidateContext(p) } } catch (e: UserError) { notice = e.message
                c.go(Screen.Review); return@withLock }
            sig = c.io { s.signApproved(p.messageBytes, p.messageHash, freshCtx) }
        } finally { s.close() }
        submitSigned(p, sig)
    }

    private suspend fun submitSigned(p: PreparedTx, sig: ByteArray) {
        // M-16: record the debit BEFORE the broadcast (see recordPolicySpend); only SOL sends count.
        if (p.intent.kind == TxKind.SEND_SOL) recordPolicySpend(p.intent.amountUnits ?: 0L, p.feeLamports ?: p.intent.budget?.totalFeeLamports ?: 0L, Base58.encode(sig))
        // M-15/M-16: token sends are recorded per mint (native units) BEFORE broadcast too,
        // so the per-mint daily cap sees them even if the app dies mid-submit.
        if (p.intent.kind == TxKind.SEND_TOKEN) p.intent.mint?.let { recordTokenSpend(it, p.intent.amountUnits ?: 0L) }
        val rec = net { coordinator.submit(p, sig) }
        p.intent.counterparty?.let { prefs.recipients = prefs.recipients + it }
        records[rec.signature] = rec
        prepared = null; review = null
        c.go(Screen.TxStatus(rec.signature))
    }

    fun record(sig: String): TxRecord? = records[sig] ?: journal.all().lastOrNull { it.signature == sig }?.also { records[sig] = it }

    // ------------------------------------------------------------------ network

    /**
     * Only the primary RPC is user-configurable. The secondary remains app-controlled to preserve the
     * independent cross-check; two user-controlled endpoints are not independent evidence.
     */
    fun saveEndpoints(primary: String, secondary: String = "") = c.launchOp {
        val cl = Cluster.MAINNET
        val fixedSecondary = requireNotNull(cl.defaultSecondaryUrl)
        val requestedSecondary = secondary.trim()
        if (requestedSecondary.isNotEmpty() && requestedSecondary != fixedSecondary) throw UserError(S.URL_BAD)
        val p = primary.trim().ifEmpty { cl.defaultUrl!! }
        if (RpcClient.validateUrl(p) == null ||
            runCatching { java.net.URI(p).host.equals(java.net.URI(fixedSecondary).host, ignoreCase = true) }.getOrDefault(true)
        ) throw UserError(S.URL_BAD)
        for (u in listOf(p, fixedSecondary)) {
            when (val r = net { net.check(u, cl) }) {
                EndpointCheck.Ok -> {}
                EndpointCheck.BadUrl -> throw UserError(S.URL_BAD)
                EndpointCheck.Unreachable -> throw UserError(S.URL_UNREACHABLE)
                is EndpointCheck.OtherNetwork -> throw UserError(S.urlOther(r.known))
            }
        }
        applyConfig(NetworkConfig(cl, p, fixedSecondary))
        notice = S.URL_SAVED
    }

    fun resetEndpoints() { applyConfig(NetworkConfig.MAINNET_DEFAULT); notice = S.URL_RESET }

    /** Privacy Rings endpoint (Helius HTTPS + api-key). Never the app-wide primary (ADR 0023, decision 6):
     *  /v1/spr traffic (indexer, prover) uses the dedicated, Mainnet-verified service and fails closed. */
    private fun sprUrl(): String = prefs.sprEndpoint ?: throw UserError(S.SPR_NOT_SET)

    /** Validates and stores the dedicated Privacy Rings endpoint; any active confidential session is closed first. */
    fun saveSprEndpoint(url: String) = c.launchOp {
        val u = url.trim()
        if (RpcClient.validateUrl(u) == null || !isHeliusSprUrl(u)) throw UserError(S.SPR_BAD_URL)
        when (val r = net { net.check(u, Cluster.MAINNET) }) {
            EndpointCheck.Ok -> {}
            EndpointCheck.BadUrl -> throw UserError(S.SPR_BAD_URL)
            EndpointCheck.Unreachable -> throw UserError(S.SPR_UNREACHABLE)
            is EndpointCheck.OtherNetwork -> throw UserError(S.urlOther(r.known))
        }
        leavePrivacy()
        prefs.sprEndpoint = u
        notice = S.SPR_SAVED
    }

    fun resetSprEndpoint() { leavePrivacy(); prefs.sprEndpoint = null; notice = S.SPR_REMOVED }

    private fun applyConfig(cfg: NetworkConfig) {
        leavePrivacy()
        generation++
        prefs.network = cfg; net.select(cfg); config = cfg
        balance = Loadable.Idle; tokens = Loadable.Idle; stakes = Loadable.Idle; validators = Loadable.Idle; details.clear(); onSelect()
    }

    // ------------------------------------------------------------------ Phase E: SPL / Token-2022

    fun holding(account: String): TokenHolding? = tokens.valueOrNull()?.firstOrNull { it.account.toBase58() == account }
    fun tokenName(h: TokenHolding): String {
        val raw = h.symbol ?: h.name
        if (raw != null) return safeTokenDisplayName(raw)
        return h.state.mint.toBase58().take(4) + "…" + h.state.mint.toBase58().takeLast(4)
    }

    fun setHidden(mint: String, hide: Boolean) {
        val n = if (hide) hidden + mint else hidden - mint
        prefs.hiddenTokens = n; hidden = n
    }

    fun reviewToken(account: String, toText: String, amountText: String) = c.launchOp { doReviewToken(account, toText, amountText) }

    private suspend fun doReviewToken(account: String, toText: String, amountText: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val to = SolanaPublicKey.fromBase58OrNull(toText.trim()) ?: throw UserError(S.BAD_ADDRESS)
        if (to == w.address) throw UserError(S.SELF_SEND)
        // Verified network clock for the contact-freshness check (V-02 CTSW); null offline fails closed.
        val destNowMs = fetchNetworkTimeOrNull()
        val (intent, info) = net { buildToken(w, account, to, amountText, destNowMs) }
        prepare(intent, info) { doReviewToken(account, toText, amountText) }
    }

    private fun buildToken(w: WalletInfo, account: String, to: SolanaPublicKey, amountText: String, destNowMs: Long? = null): Pair<TxIntent, ReviewInfo> {
        val me = w.address
        // Re-read the source and the mint now; the list on screen may be stale.
        val srcRead = reader.accountVerified(SolanaPublicKey.fromBase58(account))
        val srcAcc = srcRead.value ?: throw UserError(S.TOKEN_GONE)
        val h = reader.tokens(me).firstOrNull { it.account == srcAcc.address } ?: throw UserError(S.TOKEN_GONE)
        if (!h.verdict.allowed) throw UserError(S.TOKEN_BLOCKED + " " + h.verdict.reasons.joinToString("; "))
        if (h.state.frozen) throw UserError(S.TOKEN_FROZEN)
        val mint = h.mint ?: throw UserError(S.TOKEN_GONE)
        val amount = UserAmount.units(amountText, mint.decimals)
        if (amount > h.state.amount) throw UserError(S.tokenInsufficient(Fmt.units(h.state.amount, mint.decimals), tokenName(h)))
        val program = h.program
        val warnings = mutableListOf<String>()
        poisoning(to, w)?.let { warnings += it }
        val toRead = reader.accountVerified(to)
        val toAcc = toRead.value
        if (toAcc?.executable == true) throw UserError(S.DEST_EXECUTABLE)
        val ixs = mutableListOf<com.lockwallet.core.solana.tx.Instruction>()
        val ctxAccounts = HashMap<SolanaPublicKey, com.lockwallet.core.solana.analyzer.TokenAccountFacts>()
        ctxAccounts[h.account] = h.accountFacts()
        // L-34: who must own the destination token account, for the analyzer to check.
        var expectedDestOwner: SolanaPublicKey? = null
        val lines = mutableListOf<Pair<String, String>>()
        val destTokenAccount: SolanaPublicKey
        var ataRent = 0L
        var ataCrossChecked = true
        if (toAcc != null && toAcc.owner == program) {
            // The user pasted a token account: accept only an initialised account of this same mint.
            val d = try { TokenState.parseAccount(program, toAcc.data) } catch (_: MalformedException) { throw UserError(S.BAD_TOKEN_DEST) }
            if (d.mint != h.state.mint) throw UserError(S.BAD_TOKEN_DEST)
            if (d.frozen) throw UserError(S.TOKEN_FROZEN_DEST)
            destTokenAccount = to
            expectedDestOwner = d.owner // the pasted account itself is the destination; its owner is the recipient
            ctxAccounts[to] = com.lockwallet.core.solana.analyzer.TokenAccountFacts(to, program, d.mint, d.owner, d.amount, d.delegate != null, d.frozen)
            warnings += S.destIsTokenAccount(d.owner.toBase58())
        } else {
            if (toAcc != null && toAcc.owner in ProgramIds.TOKEN_PROGRAMS) throw UserError(S.BAD_TOKEN_DEST)
            if (!Ed25519Curve.isOnCurve(to.toByteArray())) warnings += S.DEST_OFF_CURVE
            if (toAcc != null && toAcc.owner != ProgramIds.SYSTEM) warnings += S.destOwnedBy(toAcc.owner.toBase58())
            val ata = Pda.associatedTokenAddress(to, h.state.mint, program)
            val ataRead = reader.accountVerified(ata)
            ataCrossChecked = ataRead.crossChecked
            val ataAcc = ataRead.value
            if (ataAcc == null) {
                ataRent = reader.rentExempt(if (program == ProgramIds.TOKEN_2022) 170 else 165)
                ixs += AtaIx.createIdempotent(me, ata, to, h.state.mint, program)
                warnings += S.ataCreate(Fmt.sol(ataRent))
                lines += "Depósito da nova conta" to "≈ ${Fmt.sol(ataRent)} SOL (fica com o destinatário)"
            } else {
                val d = try { TokenState.parseAccount(program, ataAcc.data) } catch (_: MalformedException) { throw UserError(S.BAD_TOKEN_DEST) }
                if (ataAcc.owner != program || d.mint != h.state.mint || d.owner != to) throw UserError(S.BAD_TOKEN_DEST)
                if (d.frozen) throw UserError(S.TOKEN_FROZEN_DEST)
                expectedDestOwner = to
                ctxAccounts[ata] = com.lockwallet.core.solana.analyzer.TokenAccountFacts(ata, program, d.mint, d.owner, d.amount, d.delegate != null, d.frozen)
            }
            destTokenAccount = ata
        }
        ixs += TokenIx.transferChecked(program, h.account, h.state.mint, destTokenAccount, me, amount, mint.decimals)
        val fee = reader.fee(me, ixs) ?: throw UserError(S.FEE_UNKNOWN)
        val balRead = reader.balanceVerified(me)
        val bal = balRead.value
        if (!srcRead.crossChecked || !toRead.crossChecked || !ataCrossChecked || !balRead.crossChecked || prefs.customRpc) {
            warnings.add(0, com.lockwallet.app.ui.tr(
                en = "State read from a single RPC or custom primary without independent cross-verification.",
                zh = "状态来自单一 RPC 或自定义主节点，未经独立交叉验证。",
                hi = "स्वतंत्र क्रॉस-सत्यापन के बिना एकल RPC या कस्टम प्राथमिक नोड से स्थिति पढ़ी गई।",
                es = "Estado leído de un solo RPC o primario personalizado sin verificación cruzada independiente.",
                ar = "تمت قراءة الحالة من خادم RPC واحد أو خادم مخصص دون تحقق مستقل متقاطع.",
                fr = "État lu depuis un seul RPC ou un nœud personnalisé sans vérification croisée indépendante.",
                bn = "স্বতন্ত্র ক্রস-যাচাই ছাড়াই একক RPC বা কাস্টম প্রাইমারি থেকে অবস্থা পড়া হয়েছে।",
                pt = "Estado lido de um único RPC ou servidor personalizado sem confirmação independente.",
                id = "Status dibaca dari satu RPC atau server kustom tanpa verifikasi silang independen.",
                ur = "آزاد کراس تصدیق کے بغیر واحد RPC یا کسٹم سرور سے اسٹیٹ پڑھی گئی۔",
            ))
        }
        // L-82: the fee above is quoted before prepare() attaches the auto-budget, so the real
        // fee is up to MAX_OWN_PRIORITY higher. Check the balance against that upper bound, and
        // refuse to leave the SOL balance in the rent-exempt dust range (as the SOL send does).
        val feeMax = if (fee > Long.MAX_VALUE - TxCoordinator.MAX_OWN_PRIORITY) Long.MAX_VALUE else fee + TxCoordinator.MAX_OWN_PRIORITY
        if (fee < 0L || ataRent < 0L || feeMax > bal || ataRent > bal - feeMax) {
            throw UserError(S.insufficient(bal, if (feeMax > Long.MAX_VALUE - ataRent) Long.MAX_VALUE else feeMax + ataRent))
        }
        val rent0 = reader.rentExempt(0)
        val remaining = bal - feeMax - ataRent
        if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - feeMax))
        val name = tokenName(h)
        val isNew = isNewDestination(to.toBase58(), destNowMs)
        val ctx = AnalysisContext(ctxAccounts, mapOf(h.state.mint to h.mintFacts()!!), expectedTokenDestOwner = expectedDestOwner)
        val intent = TxIntent(TxKind.SEND_TOKEN, me, "${Fmt.units(amount, mint.decimals)} $name → ${TxText.short(to)}", to.toBase58(), amount, mint.decimals,
            h.state.mint.toBase58(), ixs, ctx)
        // M-15: show the mint's own daily cap at review time (the SOL limit never covered this send).
        val tokenLimitLine = if (destNowMs != null && policy.dailyLimitLamports > 0L) {
            val cap = policy.dailyTokenLimitUnits(h.state.mint.toBase58())
            val rem = policy.tokenRemaining(h.state.mint.toBase58(), destNowMs)
            "Limite diário deste token" to if (cap <= 0L) "não definido — o envio será bloqueado"
                else "restam ${Fmt.units(rem ?: 0L, mint.decimals)} de ${Fmt.units(cap, mint.decimals)}"
        } else null
        val info = ReviewInfo("Enviar $name", contactLine(to.toBase58()) + listOf(
            "Valor" to "${Fmt.units(amount, mint.decimals)} $name",
            "Token" to "${TxText.program(program)} · mint ${TxText.short(h.state.mint)}" + if (h.name != null || h.symbol != null) " · nome do emissor, não verificado" else "",
            "Saldo do token depois" to Fmt.units(h.state.amount - amount, mint.decimals),
        ) + listOfNotNull(tokenLimitLine) + lines, warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
        tokenSymbols[h.state.mint.toBase58()] = name
        return intent to info
    }

    fun reviewClose(account: String) = c.launchOp { doReviewClose(account) }

    private suspend fun doReviewClose(account: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val acc = reader.account(SolanaPublicKey.fromBase58(account)) ?: throw UserError(S.TOKEN_GONE)
            val h = reader.tokens(me).firstOrNull { it.account == acc.address } ?: throw UserError(S.TOKEN_GONE)
            if (!h.closable) throw UserError(S.NOT_CLOSABLE)
            val ixs = listOf(TokenIx.closeAccount(h.program, h.account, me, me))
            val fee = reader.fee(me, ixs) ?: throw UserError(S.FEE_UNKNOWN)
            val ctx = AnalysisContext(mapOf(h.account to h.accountFacts()), h.mintFacts()?.let { mapOf(h.state.mint to it) } ?: emptyMap())
            TxIntent(TxKind.CLOSE_TOKEN, me, "Fechar conta ${tokenName(h)} (+${Fmt.sol(acc.lamports)} SOL)", null, acc.lamports, 9, h.state.mint.toBase58(), ixs, ctx) to
                ReviewInfo("Fechar conta de token", listOf(
                    "Token" to tokenName(h),
                    "Depósito devolvido a você" to "${Fmt.sol(acc.lamports)} SOL",
                    // L-85: the net is shown signed — clamping at zero hid a real loss when the final fee
                    // (base + priority, added by prepare) exceeds the returned rent. A negative net reads as
                    // a loss ("−0,001 SOL"); the final fee itself is shown by the Review screen.
                    "Ganho líquido" to "${Fmt.sol(acc.lamports - fee)} SOL",
                ), listOf(S.CLOSE_NOTE), null)
        }
        prepare(intent, info) { doReviewClose(account) }
    }

    // ------------------------------------------------------------------ Phase F: native staking (never liquid)

    suspend fun refreshStakes() {
        val w = wallet() ?: return
        val g = generation
        if (stakes is Loadable.Idle) stakes = Loadable.Loading
        val st = try { Loadable.Ready(net { reader.stakes(w.address) }, System.currentTimeMillis()) }
            catch (e: RpcException) { Loadable.Failed(S.rpc(e), stakes.valueOrNull()) }
        if (g == generation) stakes = st
    }

    /** Live health of the curated block (ADR 0022); computed off the main thread together with the list. */
    var curated by mutableStateOf<List<CuratedView>>(emptyList())
        private set

    /** Validator list, re-read when older than [VALIDATORS_TTL_MS] so commission/delinquency on screen stay live. */
    suspend fun loadValidators(force: Boolean = false) {
        val cur = validators
        if (!force && cur is Loadable.Ready && System.currentTimeMillis() - cur.atMs < VALIDATORS_TTL_MS) return
        if (cur !is Loadable.Ready) validators = Loadable.Loading
        validators = try {
            val (v, cv) = net {
                val all = reader.validators()
                all.sortedWith(compareBy<ValidatorInfo> { it.delinquent }.thenByDescending { it.activatedStake }) to Curated.evaluate(all)
            }
            curated = cv
            Loadable.Ready(v, System.currentTimeMillis())
        } catch (e: RpcException) { Loadable.Failed(S.rpc(e), cur.valueOrNull()) }
    }

    fun stake(address: String): StakeView? = stakes.valueOrNull()?.first?.firstOrNull { it.address.toBase58() == address }
    fun validator(vote: SolanaPublicKey?): ValidatorInfo? = vote?.let { v -> validators.valueOrNull()?.firstOrNull { it.vote == v } }

    /** Fresh validator map for the analyzer (vote → delinquent). Always re-read: the list on screen may be stale. */
    private fun validatorContext(): Map<SolanaPublicKey, Boolean> = reader.validators().associate { it.vote to it.delinquent }

    /** Re-reads the stake account now and requires full control by this wallet and no lockup. */
    private fun freshStake(me: SolanaPublicKey, address: String): Pair<StakeView, EpochInfo> {
        val (list, ep) = reader.stakes(me)
        val v = list.firstOrNull { it.address.toBase58() == address } ?: throw UserError(S.STAKE_GONE)
        if (!v.controlledBy(me)) throw UserError(S.STAKE_NOT_CONTROLLED)
        if (v.state.hasLockup || v.state.custodian != ProgramIds.SYSTEM) throw UserError(S.STAKE_LOCKUP)
        return v to ep
    }

    private fun stakeIntent(kind: TxKind, me: SolanaPublicKey, summary: String, amount: Long?, ixs: List<com.lockwallet.core.solana.tx.Instruction>, counterparty: String? = null) =
        TxIntent(kind, me, summary, counterparty, amount, 9, null, ixs, AnalysisContext(validators = validatorContext()))

    fun reviewStakeCreate(amountText: String, vote: String) = c.launchOp { doStakeCreate(amountText, vote) }

    private suspend fun doStakeCreate(amountText: String, vote: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val voteKey = SolanaPublicKey.fromBase58OrNull(vote) ?: throw UserError(S.PICK_VALIDATOR)
            val all = reader.validators()
            val v = all.firstOrNull { it.vote == voteKey } ?: throw UserError(S.UNKNOWN_VALIDATOR)
            // Curated entries are re-checked against fresh chain data at review time, not the list on screen.
            val curatedView = Curated.evaluate(all).firstOrNull { it.entry.vote == vote }
            if (curatedView != null && !curatedView.selectable) throw UserError(S.curatedBlocked(curatedView.entry.name, curatedView.status))
            val amount = UserAmount.sol(amountText)
            val minDel = reader.minimumDelegation()
            if (amount < minDel) throw UserError(S.minDelegation(Fmt.sol(minDel)))
            val rent = reader.rentExempt(StakeIx.STAKE_ACCOUNT_SIZE)
            val rent0 = reader.rentExempt(0)
            val seedIdx = reader.nextStakeSeed(me)
            val seed = ChainReader.stakeSeed(seedIdx)
            val addr = ChainReader.stakeAddress(me, seedIdx)
            if (rent < 0L || amount > Long.MAX_VALUE - rent) throw UserError(S.BAD_AMOUNT)
            val lamports = amount + rent
            val ixs = listOf(SystemIx.createAccountWithSeed(me, addr, seed, lamports, StakeIx.STAKE_ACCOUNT_SIZE, ProgramIds.STAKE),
                StakeIx.initialize(addr, me), StakeIx.delegate(addr, voteKey, me))
            val fee = reader.fee(me, ixs) ?: throw UserError(S.FEE_UNKNOWN)
            // L-81: the fee is quoted before prepare() attaches the auto-budget; the real fee is
            // up to MAX_OWN_PRIORITY higher. Guard the balance/residual checks against that bound
            // (the Review "Saldo depois" line is then corrected from the simulation in prepare()).
            val feeMax = if (fee > Long.MAX_VALUE - TxCoordinator.MAX_OWN_PRIORITY) Long.MAX_VALUE else fee + TxCoordinator.MAX_OWN_PRIORITY
            val bal = reader.balance(me)
            if (fee < 0L || lamports > bal || feeMax > bal - lamports) {
                throw UserError(S.insufficient(bal, if (feeMax > Long.MAX_VALUE - rent) Long.MAX_VALUE else feeMax + rent))
            }
            val remaining = bal - lamports - feeMax
            if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - feeMax - rent))
            val warnings = mutableListOf(S.STAKE_WARMUP)
            if (v.delinquent) warnings += S.VALIDATOR_DELINQUENT
            // M-51: the effective commission is the worst of commission% and commissionBps — the
            // percent field alone can hide a 100% take (commission=0, commissionBps=10000).
            val effectiveBps = Curated.effectiveBps(v)
            if (effectiveBps >= 1000) warnings += S.highCommission(effectiveBps / 100)
            if (curatedView == null) warnings += S.NOT_CURATED
            stakeIntent(TxKind.STAKE_CREATE, me, "Stake de ${Fmt.sol(amount)} SOL → ${TxText.short(voteKey)}", amount, ixs, vote) to ReviewInfo("Fazer stake", listOf(
                "Valor delegado" to "${Fmt.sol(amount)} SOL",
                "Reserva da conta (devolvida ao sacar)" to "${Fmt.sol(rent)} SOL",
                "Validador" to "${curatedView?.entry?.name?.let { "$it · " } ?: ""}${TxText.short(voteKey)} · comissão ${Fmt.bps(effectiveBps)}",
                "Conta de stake" to "${TxText.short(addr)} (semente \"$seed\")",
                "Autoridades" to "stake e saque = você · sem lockup",
                "Saldo depois" to "${Fmt.solGrouped(remaining)} SOL",
            ), warnings, null)
        }
        prepare(intent, info) { doStakeCreate(amountText, vote) }
    }

    fun reviewDeactivate(address: String) = c.launchOp { doDeactivate(address) }

    private suspend fun doDeactivate(address: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val (v, ep) = freshStake(me, address)
            if (v.lifecycle != StakeLifecycle.ACTIVE && v.lifecycle != StakeLifecycle.ACTIVATING) throw UserError(S.STAKE_NOT_ACTIVE)
            val ixs = listOf(StakeIx.deactivate(v.address, me))
            stakeIntent(TxKind.STAKE_DEACTIVATE, me, "Desativar stake ${TxText.short(v.address)}", v.state.delegatedStake, ixs) to ReviewInfo("Desativar stake", listOf(
                "Conta" to TxText.short(v.address),
                "Em stake" to "${Fmt.sol(v.state.delegatedStake)} SOL",
                "Época atual" to "${ep.epoch}",
            ), listOf(S.STAKE_COOLDOWN), null)
        }
        prepare(intent, info) { doDeactivate(address) }
    }

    fun reviewWithdraw(address: String) = c.launchOp { doWithdraw(address) }

    private suspend fun doWithdraw(address: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val (v, _) = freshStake(me, address)
            if (v.lifecycle != StakeLifecycle.INACTIVE && v.lifecycle != StakeLifecycle.INITIALIZED) throw UserError(S.STAKE_NOT_INACTIVE)
            val ixs = listOf(StakeIx.withdraw(v.address, me, me, v.lamports))
            val fee = reader.fee(me, ixs) ?: throw UserError(S.FEE_UNKNOWN)
            // L-81: the quoted fee excludes the auto-budget priority (up to MAX_OWN_PRIORITY),
            // paid from the SOL balance — refuse if even that bound does not fit.
            val feeMax = if (fee > Long.MAX_VALUE - TxCoordinator.MAX_OWN_PRIORITY) Long.MAX_VALUE else fee + TxCoordinator.MAX_OWN_PRIORITY
            val bal = reader.balance(me)
            if (fee < 0L || feeMax > bal) throw UserError(S.insufficient(bal, feeMax))
            stakeIntent(TxKind.STAKE_WITHDRAW, me, "Sacar ${Fmt.sol(v.lamports)} SOL do stake", v.lamports, ixs) to ReviewInfo("Sacar stake", listOf(
                "Valor sacado (tudo, inclui a reserva)" to "${Fmt.sol(v.lamports)} SOL",
                "Destino" to "você",
                "Taxa" to "${Fmt.sol(fee)} SOL",
            ), listOf(S.WITHDRAW_CLOSES), null)
        }
        prepare(intent, info) { doWithdraw(address) }
    }

    fun reviewSplit(address: String, amountText: String) = c.launchOp { doSplit(address, amountText) }

    private suspend fun doSplit(address: String, amountText: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val (v, _) = freshStake(me, address)
            val amount = UserAmount.sol(amountText)
            val rent = reader.rentExempt(StakeIx.STAKE_ACCOUNT_SIZE)
            val delegated = v.state.kind == 2 && v.lifecycle != StakeLifecycle.INACTIVE
            val minDel = if (delegated) reader.minimumDelegation() else 0L
            if (delegated && amount < minDel) throw UserError(S.minDelegation(Fmt.sol(minDel)))
            if (rent < 0L || minDel < 0L || v.state.rentExemptReserve > Long.MAX_VALUE - minDel) throw UserError(S.BAD_AMOUNT)
            val minLeft = v.state.rentExemptReserve + minDel
            if (amount > v.lamports || v.lamports - amount < minLeft) throw UserError(S.splitTooMuch(Fmt.sol((v.lamports - minLeft).coerceAtLeast(0L))))
            val left = v.lamports - amount
            val seedIdx = reader.nextStakeSeed(me)
            val seed = ChainReader.stakeSeed(seedIdx)
            val dest = ChainReader.stakeAddress(me, seedIdx)
            val ixs = listOf(SystemIx.createAccountWithSeed(me, dest, seed, rent, StakeIx.STAKE_ACCOUNT_SIZE, ProgramIds.STAKE), StakeIx.split(v.address, dest, me, amount))
            val fee = reader.fee(me, ixs) ?: throw UserError(S.FEE_UNKNOWN)
            // L-81: see doStakeCreate — the quoted fee excludes the auto-budget priority.
            val feeMax = if (fee > Long.MAX_VALUE - TxCoordinator.MAX_OWN_PRIORITY) Long.MAX_VALUE else fee + TxCoordinator.MAX_OWN_PRIORITY
            val bal = reader.balance(me)
            if (fee < 0L || rent > bal || feeMax > bal - rent) {
                throw UserError(S.insufficient(bal, if (feeMax > Long.MAX_VALUE - rent) Long.MAX_VALUE else feeMax + rent))
            }
            stakeIntent(TxKind.STAKE_SPLIT, me, "Dividir ${Fmt.sol(amount)} SOL de ${TxText.short(v.address)}", amount, ixs) to ReviewInfo("Dividir stake", listOf(
                "Movido para a nova conta" to "${Fmt.sol(amount)} SOL",
                "Fica na conta original" to "${Fmt.sol(left)} SOL",
                "Nova conta" to "${TxText.short(dest)} (semente \"$seed\")",
                "Reserva da nova conta (paga por você)" to "${Fmt.sol(rent)} SOL",
            ), emptyList(), null)
        }
        prepare(intent, info) { doSplit(address, amountText) }
    }

    /** Merge candidates: same voter and both active, or both inactive/initialised (the simulation is the final arbiter). */
    fun mergeCandidates(dest: StakeView, me: SolanaPublicKey): List<StakeView> = stakes.valueOrNull()?.first.orEmpty().filter { s ->
        s.address != dest.address && s.controlledBy(me) && !s.state.hasLockup && compatible(dest, s)
    }

    private fun compatible(a: StakeView, b: StakeView): Boolean {
        val idle = setOf(StakeLifecycle.INACTIVE, StakeLifecycle.INITIALIZED)
        return when {
            a.lifecycle in idle && b.lifecycle in idle -> true
            a.lifecycle == StakeLifecycle.ACTIVE && b.lifecycle == StakeLifecycle.ACTIVE -> a.state.voter == b.state.voter
            a.lifecycle == StakeLifecycle.ACTIVATING && b.lifecycle == StakeLifecycle.ACTIVATING -> a.state.voter == b.state.voter && a.state.activationEpoch == b.state.activationEpoch
            else -> false
        }
    }

    fun reviewMerge(dest: String, source: String) = c.launchOp { doMerge(dest, source) }

    private suspend fun doMerge(dest: String, source: String) {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (intent, info) = net {
            val me = w.address
            val (d, _) = freshStake(me, dest)
            val (s, _) = freshStake(me, source)
            if (d.address == s.address || !compatible(d, s)) throw UserError(S.MERGE_INCOMPATIBLE)
            val ixs = listOf(StakeIx.merge(d.address, s.address, me))
            stakeIntent(TxKind.STAKE_MERGE, me, "Unir ${TxText.short(s.address)} em ${TxText.short(d.address)}", s.lamports, ixs) to ReviewInfo("Unir contas de stake", listOf(
                "Conta que recebe" to "${TxText.short(d.address)} · ${Fmt.sol(d.lamports)} SOL",
                "Conta unida (fechada)" to "${TxText.short(s.address)} · ${Fmt.sol(s.lamports)} SOL",
                "Total depois" to "${Fmt.sol(if (s.lamports > Long.MAX_VALUE - d.lamports) Long.MAX_VALUE else d.lamports + s.lamports)} SOL", // L-40: saturating — a hostile pair of balances must not wrap the display negative
            ), emptyList(), null)
        }
        prepare(intent, info) { doMerge(dest, source) }
    }

    companion object {
        /**
         * M-16: pure filter for journal recomposition of the daily-limit debit. A record is a
         * candidate when it is a SOL send that was signed (and therefore may have landed), its
         * outcome is not proven dead, it carries a positive amount, its signature is not already
         * recorded, and it was created inside the rolling 24 h window around the verified
         * network clock [nowMs]. EXPIRED records never land; FAILED records confirmed by both
         * RPC sources ([TxRecord.statusVerified]) definitively failed — both are skipped, every
         * other signed state (SIGNED/SUBMITTED/UNKNOWN/PROCESSED/CONFIRMED/FINALIZED, or FAILED
         * without independent confirmation) counts, preserving the conservative rule that
         * UNKNOWN counts as spent. The journal creation time is the device clock: it is only
         * used to skip records older than the window, never as the anchor — a backward-skewed
         * device clock can only skip (not extend) a recomposed debit, and the pre-broadcast
         * recording already covers every send made by this build.
         */
        internal fun spendRecompositionCandidates(
            records: List<TxRecord>,
            recordedSignatures: Set<String>,
            nowMs: Long,
        ): List<TxRecord> = records.filter { r ->
            r.kind == TxKind.SEND_SOL && r.state.signed &&
                r.state != TransactionState.EXPIRED &&
                !(r.state == TransactionState.FAILED && r.statusVerified) &&
                (r.amountUnits ?: 0L) > 0L &&
                r.signature !in recordedSignatures &&
                r.createdAtMs >= nowMs - com.lockwallet.app.policy.SendPolicy.WINDOW_MS
        }
    }
}
