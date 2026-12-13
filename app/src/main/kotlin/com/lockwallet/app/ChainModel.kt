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
import com.lockwallet.data.rpc.withAutoBudget
import com.lockwallet.data.rpc.withCap
import com.lockwallet.data.rpc.TxIntent
import com.lockwallet.data.rpc.TxJournal
import com.lockwallet.data.rpc.TxKind
import com.lockwallet.data.rpc.TxRecord
import com.lockwallet.data.rpc.TokenHolding
import com.lockwallet.data.rpc.StakeView
import com.lockwallet.data.rpc.EpochInfo
import com.lockwallet.data.rpc.ValidatorInfo
import com.lockwallet.core.solana.ix.StakeIx
import com.lockwallet.core.solana.state.StakeLifecycle
import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.ix.AtaIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.analyzer.AnalysisContext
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
    /** V-17 WDLQ (red-team review 5.6.0): the withdrawal runs the SAME destination defences as a normal
     *  send — lookalike warning, new-destination acknowledgement and the typed tail. */
    val warnings: List<String> = emptyList(),
    val ackText: String? = null,
    val confirmSuffix: String? = null,
)

data class Activity(val signature: String, val title: String, val amount: String?, val status: String, val timeMs: Long?, val url: String?, val failed: Boolean, val local: TxRecord?)

/**
 * Chain-facing state of the app: network, balances, activity, prepared transaction and records.
 * All network work runs on Dispatchers.IO; Compose state is assigned on the caller (main) side.
 */
/** How long a validator snapshot stays fresh on screen before it is re-read. */
const val VALIDATORS_TTL_MS = 60_000L

class ChainModel(private val c: AppController, private val prefs: Prefs, transport: RpcTransport?, dataDir: File?) {
    class UserError(message: String) : Exception(message)

    private val offline = RpcTransport { _, _, _ -> throw RpcException(RpcException.Kind.TRANSPORT, "offline") }
    private val rpcTransport = transport ?: offline
    val net = NetworkManager(prefs.network, rpcTransport)
    private val privacyEndpoint = com.lockwallet.data.rpc.PrivacyEndpoint(rpcTransport)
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
    var lightningEstimatedBudget by mutableStateOf<com.lockwallet.data.rpc.ComputeBudget?>(null)
    var lightningAllBudgets by mutableStateOf<Map<com.lockwallet.data.rpc.LightningMultiplier, com.lockwallet.data.rpc.ComputeBudget>>(
        com.lockwallet.data.rpc.TxCoordinator.floorLightningBudgets()
    )
    var lightningQuotesLive by mutableStateOf(false)
    var lightningFeeError by mutableStateOf<String?>(null)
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
    /** mint → symbol, from verified on-chain metadata only. */
    val tokenSymbols = mutableStateMapOf<String, String>()
    val tokenLabel: (SolanaPublicKey) -> String = { m -> tokenSymbols[m.toBase58()] ?: (m.toBase58().take(4) + "…") }
    private var retry: (suspend () -> Unit)? = null
    private val details = HashMap<String, TransactionDetail?>()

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

    fun select(id: String) {
        leavePrivacy()
        generation++
        prefs.selectedWallet = id
        balance = Loadable.Idle
        activity = emptyList()
        tokens = Loadable.Idle
        stakes = Loadable.Idle
        validators = Loadable.Idle
        details.clear()
        onSelect()
    }
    /** Hook for token/stake state reset. */
    internal var onSelect: () -> Unit = {}

    fun onLock() {
        prepared?.let { coordinator.cancel(it) }
        lightningPrepared?.let { coordinator.cancel(it) }
        leavePrivacy()
        prepared = null; review = null; lightningPrepared = null; lightningSelectedDest = null
        lightningEstimatedBudget = null; lightningQuotesLive = false; lightningFeeError = null; retry = null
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
            c.error = com.lockwallet.app.ui.RV.CONF_MAINNET_ONLY
            return
        }
        if (w.provider != CustodyProviderId.LOCAL_SECURE) {
            c.error = com.lockwallet.app.ui.RV.CONF_LOCAL_ONLY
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
            throw UserError(com.lockwallet.app.ui.RV.CONF_PICK_WALLET)
        }
        leavePrivacy()
        val openingEpoch = privacyLifecycleEpoch.get()
        // Register before the first suspension so onLock()/leavePrivacy() can close this candidate too.
        privacySession = session
        try {
            if (config.cluster != Cluster.MAINNET) throw UserError(com.lockwallet.app.ui.RV.CONF_MAINNET_ONLY)
            // Dedicated SPR endpoint (Helius): Mainnet-verified and fail-closed before any SDK RPC/indexer call.
            val spr = com.lockwallet.data.rpc.PrivacyEndpoint.rpcUrl(sprUrl()) ?: throw UserError(S.SPR_BAD_URL)
            val endpoint = net { net.check(spr, Cluster.MAINNET) }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            when (val r = endpoint) {
                EndpointCheck.Ok -> {}
                EndpointCheck.BadUrl -> throw UserError(S.SPR_BAD_URL)
                EndpointCheck.Unreachable -> throw UserError(S.SPR_UNREACHABLE)
                is EndpointCheck.OtherNetwork -> throw UserError(S.urlOther(r.known))
            }
            net { privacyEndpoint.check(spr) }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            val address = net { session.privacyShieldedAddress() }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            val scanJson = net { session.privacyScanSol(spr) }
            requirePrivacyOpeningCurrent(session, openingEpoch)
            val scanned = JSONObject(scanJson)
            val amount = scanned.getLong("amountLamports")
            val count = scanned.getInt("utxoCount")
            if (amount < 0L || count < 0) throw UserError(com.lockwallet.app.ui.RV.CONF_BAD_RESPONSE)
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
            // Native/RPC failures carry untranslated technical text: show a localized reason instead.
            throw UserError(PrivacyErrors.localize(e, scanning = true))
        }
    }

    private fun requirePrivacyOpeningCurrent(session: UnlockedWallet, epoch: Long) {
        if (privacyLifecycleEpoch.get() != epoch || privacySession !== session) {
            throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED)
        }
    }

    fun refreshPrivacySol() = c.launchOp {
        val session = privacySession ?: throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED)
        val epoch = privacyLifecycleEpoch.get()
        val scanned = privacyStep(scanning = true) { JSONObject(net { session.privacyScanSol(sprUrl()) }) }
        // A lock, wallet switch or exit during the sync already wiped this session: never write its stale result.
        if (privacyLifecycleEpoch.get() != epoch || privacySession !== session) return@launchOp
        val amount = privacyStep(scanning = true) { scanned.getLong("amountLamports") }
        val count = privacyStep(scanning = true) { scanned.getInt("utxoCount") }
        if (amount < 0L || count < 0) throw UserError(com.lockwallet.app.ui.RV.CONF_BAD_RESPONSE)
        privacyBalanceLamports = amount
        privacyUtxoCount = count
        privacyNotice = null
    }

    /** Runs one confidential step; any non-[UserError] failure becomes a localized reason (nothing is signed here). */
    private suspend fun <T> privacyStep(scanning: Boolean = false, block: suspend () -> T): T = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is UserError) throw e
        throw UserError(PrivacyErrors.localize(e, scanning))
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
        val session = privacySession ?: throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED)
        discardPendingPrivacy(session)
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val spr = sprUrl()
        // Sync + proof are network/TEE round trips: never on the main thread.
        val message = privacyStep { net { session.privacyPrepareDepositSol(spr, amount) } }
        privacyStep { preparePrivacyOperation(message, amount, "deposit_sol", expectedCounterparty = w.address.toBase58()) }
    }

    fun preparePrivacyTransfer(recipient: String, amountText: String) = c.launchOp {
        val amount = UserAmount.sol(amountText)
        val session = privacySession ?: throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED)
        val to = recipient.trim()
        val parsedShielded = ParsedShieldedAddress.parseOrNull(to)
            ?.takeIf { it.canonicalBase58 == to }
            ?: throw UserError(com.lockwallet.app.ui.RV.CONF_BAD_ADDRESS)
        discardPendingPrivacy(session)
        val spr = sprUrl()
        val message = privacyStep { net { session.privacyPrepareTransferSol(spr, parsedShielded.canonicalBase58, amount) } }
        privacyStep {
            preparePrivacyOperation(
                message,
                amount,
                "transfer_sol",
                expectedCounterparty = parsedShielded.embeddedSolanaAddress.toBase58(),
                expectedShielded = parsedShielded.canonicalBase58,
                expectedTyped = parsedShielded.canonicalBase58,
            )
        }
    }

    /** V-17 WDLQ: destination defences for the confidential withdrawal — the SAME rules as a normal send
     *  (lookalike warning, new-destination acknowledgement, typed tail). Extracted so the withdrawal path
     *  itself is regression-tested without the native session. */
    internal fun withdrawProtections(to: SolanaPublicKey, w: WalletInfo, nowMs: Long?): Triple<List<String>, String?, String?> {
        val warnings = buildList { poisoning(to, w)?.let { add(it) } }
        val isNew = isNewDestination(to.toBase58(), nowMs)
        return Triple(warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
    }

    fun preparePrivacyWithdraw(recipient: String, amountText: String) = c.launchOp {
        val amount = UserAmount.sol(amountText)
        val session = privacySession ?: throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED)
        // Withdrawing back to this wallet is the normal way to leave the confidential balance; it is allowed.
        val to = SolanaPublicKey.fromBase58OrNull(recipient.trim()) ?: throw UserError(S.BAD_ADDRESS)
        discardPendingPrivacy(session)
        // V-17 WDLQ: the withdrawal destination gets the same protections as a normal send — address-poisoning
        // warning, new-destination acknowledgement and the typed tail (Ajustes > Segurança > Confirmar endereço
        // novo). Previously only the daily limit / "contacts only" verdict ran on this path.
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val (withdrawWarnings, withdrawAck, withdrawSuffix) = withdrawProtections(to, w, fetchNetworkTimeOrNull())
        val spr = sprUrl()
        val message = privacyStep { net { session.privacyPrepareWithdrawSol(spr, to.toBase58(), amount) } }
        privacyStep {
            preparePrivacyOperation(
                message,
                amount, "withdraw_sol", expectedCounterparty = to.toBase58(), expectedTyped = to.toBase58(),
                extraWarnings = withdrawWarnings,
                extraAck = withdrawAck,
                extraConfirmSuffix = withdrawSuffix,
            )
        }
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
        val session = privacySession ?: run { message.fill(0); throw UserError(com.lockwallet.app.ui.RV.CONF_SESSION_ENDED) }
        try {
            val parsed = JSONObject(net { session.privacyPreparedReview() })
            val operation = parsed.getString("operation")
            val amount = parsed.getLong("amountLamports")
            val counterparty = parsed.optString("counterparty").takeIf { it.isNotBlank() }
            val shieldedCounterparty = parsed.optString("shieldedCounterparty").takeIf { it.isNotBlank() }
            // The destination exactly as the user typed it (shielded address), so the review can show it verbatim.
            val typedCounterparty = parsed.optString("counterpartyTyped").takeIf { it.isNotBlank() }
            val lastValid = parsed.getLong("lastValidBlockHeight")
            if (amount != amountLamports || amount <= 0L) throw UserError(com.lockwallet.app.ui.RV.MISMATCH_AMOUNT)
            if (operation != expectedOperation) throw UserError(com.lockwallet.app.ui.RV.MISMATCH_OP)
            if (expectedCounterparty != null && counterparty != expectedCounterparty) throw UserError(com.lockwallet.app.ui.RV.MISMATCH_ADDR)
            if (expectedTyped != null && typedCounterparty != expectedTyped) throw UserError(com.lockwallet.app.ui.RV.MISMATCH_TYPED)
            if (expectedOperation == "transfer_sol") {
                if (shieldedCounterparty.isNullOrBlank() || shieldedCounterparty != expectedShielded || typedCounterparty != shieldedCounterparty) {
                    throw UserError(com.lockwallet.app.ui.RV.MISMATCH_IDENTITY)
                }
            }
            val w = wallet() ?: throw UserError(S.NO_WALLET)
            if (w.id != session.info.id) throw UserError(com.lockwallet.app.ui.RV.WALLET_CHANGED)
            val title = when (operation) {
                "deposit_sol" -> com.lockwallet.app.ui.RV.DEPOSIT_SOL
                "transfer_sol" -> com.lockwallet.app.ui.RV.TRANSFER_SOL
                "withdraw_sol" -> com.lockwallet.app.ui.RV.WITHDRAW_SOL
                else -> throw UserError(com.lockwallet.app.ui.RV.UNKNOWN_OP)
            }
            // The native review text is not translated; the visibility line comes from the app's own catalogue.
            val visibility = privacyVisibility(operation)
            val prepared = net {
                coordinator.preparePrivacyV1(
                    w.address, message, operation, title, counterparty, amount, lastValid,
                )
            }
            try {
                enforcePrivacyPolicy(operation, counterparty, shieldedCounterparty, amount)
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
        val p = privacyPrepared ?: throw UserError(com.lockwallet.app.ui.RV.NOTHING_READY)
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        if (!p.signable || p.wallet != w.address) throw UserError(com.lockwallet.app.ui.RV.NOT_AUTHORIZABLE)
        if (!net { coordinator.stillValidPrivacy(p) }) {
            coordinator.cancelPrivacy(p)
            privacyPrepared = null
            privacyReview = null
            privacyShieldedDest = null
            throw UserError(S.BLOCKHASH_EXPIRED)
        }
        enforcePrivacyPolicy(p.operation, p.publicCounterparty, privacyShieldedDest, p.amountLamports)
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
            // Never leave the user on a PIN screen that can only fail again.
            c.go(if (privacySession != null) Screen.Privacy else Screen.Home)
            throw UserError(com.lockwallet.app.ui.RV.AUTH_MISMATCH)
        }
        if (!net { coordinator.stillValidPrivacy(prepared) }) {
            session.close()
            coordinator.cancelPrivacy(prepared)
            privacyPrepared = null
            privacyReview = null
            privacyShieldedDest = null
            // Like signAndSubmit(): back to the (still open) confidential screen to prepare again.
            c.go(Screen.Privacy)
            throw UserError(S.BLOCKHASH_EXPIRED)
        }
        // Re-check optional send protections right before signing, matching signAndSubmit().
        try {
            enforcePrivacyPolicy(prepared.operation, prepared.publicCounterparty, shieldedDest, prepared.amountLamports)
        } catch (e: Exception) {
            session.close()
            c.go(Screen.Privacy)
            throw e
        }
        val signature = try {
            val handle = net { opened.privacySessionHandle() }
            val messageBytes = prepared.messageBytes
            val approvedHash = prepared.messageHash
            val expectedCp = if (prepared.operation == "transfer_sol") {
                shieldedDest ?: throw UserError(com.lockwallet.app.ui.RV.IDENTITY_UNVERIFIED)
            } else {
                prepared.publicCounterparty ?: w.address.toBase58()
            }
            if (c.signingBlockedByTampering()) throw UserError(S.TAMPERING_BLOCKED)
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
            c.go(Screen.Home)
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw UserError(PrivacyErrors.localize(e))
        } finally {
            closePrivacySession()
            session.close()
        }
        val record = try {
            net { coordinator.submitPrivacyV1(prepared, signature) }
        } catch (e: Exception) {
            leavePrivacy()
            c.go(Screen.Home)
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw UserError(PrivacyErrors.localize(e))
        } finally {
            signature.fill(0)
        }
        records[record.signature] = record
        if (privacyCounts(prepared.operation, prepared.publicCounterparty)) recordPolicySpend(prepared.amountLamports)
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
            if (g == generation) list.forEach { h -> h.symbol?.let { tokenSymbols[h.state.mint.toBase58()] = it } }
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
                tokenDelta != null -> if (tokenDelta.postUnits > tokenDelta.preUnits) com.lockwallet.app.ui.RV.TOKEN_RECEIVED else com.lockwallet.app.ui.RV.TOKEN_SENT
                delta == null -> com.lockwallet.app.ui.RV.TRANSACTION
                delta > 0 -> com.lockwallet.app.ui.RV.RECEIVED
                else -> com.lockwallet.app.ui.RV.SENT_FEE
            }
            val amount = tokenDelta?.let { (if (it.postUnits > it.preUnits) "+" else "−") + Compact.units(kotlin.math.abs(it.postUnits - it.preUnits), it.decimals, Compact.enabled) + " " + shortMint(it.mint) }
                ?: delta?.let { (if (it >= 0) "+" else "−") + Compact.sol(kotlin.math.abs(it), Compact.enabled) }
            Activity(s.signature, title, amount, if (s.err != null) com.lockwallet.app.ui.RV.FAILED_MARK else (s.confirmationStatus ?: "confirmed").let { TxText.commitment(it) },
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
        val pending = net { journal.all().filter { it.unresolved } }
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
        throw UserError(com.lockwallet.app.ui.RV.NETWORK_TIME_FAIL)
    }

    private val ownAddresses: Set<String> get() = c.wallets.map { it.address.toBase58() }.toSet()

    private fun policyActive() =
        policy.allowlistOnly || policy.dailyLimitLamports > 0L || policy.pending() != null || policy.unanchoredSpendLamports() > 0L

    private suspend fun enforcePolicy(intent: TxIntent) {
        if (intent.kind != TxKind.SEND_SOL && intent.kind != TxKind.SEND_TOKEN) return
        val dest = intent.counterparty ?: return
        if (!policyActive()) return
        val lamports = if (intent.kind == TxKind.SEND_SOL) intent.amountUnits ?: 0L else 0L
        verdict(policy.check(dest, lamports, policyNow(), ownAddresses))
    }

    /** Envio Relâmpago: the regular send policy (contacts-only + daily limit) for a SOL transfer to [dest]. */
    private suspend fun enforceLightningPolicy(dest: String, lamports: Long) {
        if (!policyActive()) return
        verdict(policy.check(dest, lamports, policyNow(), ownAddresses))
    }

    private fun privacyCounts(operation: String, counterparty: String?): Boolean =
        operation == "transfer_sol" || (operation == "withdraw_sol" && counterparty !in ownAddresses)

    private suspend fun enforcePrivacyPolicy(
        operation: String,
        counterparty: String?,
        shieldedCounterparty: String?,
        amount: Long,
    ) {
        if (!policyActive() || operation == "deposit_sol") return
        val now = policyNow()
        when (operation) {
            "transfer_sol" -> {
                val fullShielded = shieldedCounterparty
                    ?.let { ParsedShieldedAddress.parseOrNull(it)?.takeIf { p -> p.canonicalBase58 == it }?.canonicalBase58 }
                    ?: throw UserError(com.lockwallet.app.ui.RV.IDENTITY_UNVERIFIED)
                val ownShielded = setOfNotNull(privacyAddress)
                verdict(policy.checkShielded(fullShielded, amount, now, ownShielded))
            }
            "withdraw_sol" -> {
                val dest = counterparty ?: throw UserError(com.lockwallet.app.ui.RV.DEST_UNVERIFIED)
                verdict(policy.check(dest, if (privacyCounts(operation, dest)) amount else 0L, now, ownAddresses))
            }
            else -> throw UserError(com.lockwallet.app.ui.RV.UNKNOWN_OP)
        }
    }

    private fun verdict(v: com.lockwallet.app.policy.SendPolicy.Verdict) {
        policyVersion++
        if (v is com.lockwallet.app.policy.SendPolicy.Verdict.Blocked) {
            val r = v.reason
            if (r.startsWith(com.lockwallet.app.policy.SendPolicy.LIMIT_PREFIX)) {
                val left = r.removePrefix(com.lockwallet.app.policy.SendPolicy.LIMIT_PREFIX).toLongOrNull() ?: 0L
                throw UserError(com.lockwallet.app.ui.RV.overDaily(Fmt.sol(left)))
            }
            throw UserError(r)
        }
    }

    private suspend fun recordPolicySpend(lamports: Long) {
        if (lamports <= 0L) return
        // Always recorded (even with no limit set) so a limit enabled later already sees today's sends.
        // Never consult System.currentTimeMillis() (R5): if verified dual-RPC time is unreachable after broadcast,
        // persist in the unanchored ledger and anchor on the next verified network clock.
        val netNow = fetchNetworkTimeOrNull()
        if (netNow != null) {
            policy.reconcileUnanchored(netNow)
            policy.recordSpend(lamports, netNow)
        } else {
            policy.recordUnanchoredSpend(lamports)
        }
        policyVersion++
    }

    /**
     * V-02 CTSW (red-team review 5.6.0): a contact only counts as "known" outside its freshness window.
     * A contact created or renamed in the last 24 h (or whose time was never anchored to the verified network
     * clock — [com.lockwallet.app.policy.SendPolicy.UNANCHORED_CONTACT_TIME] — or when no verified clock is
     * available right now) is still a NEW destination: the review demands the acknowledgement and the typed
     * tail, so recreating a trusted-looking contact with someone else's address cannot bypass the confirmation
     * the user was trained to rely on.
     */
    private fun isNewDestination(address: String, nowMs: Long? = null): Boolean {
        val contact = policy.contact(address)
        if (contact == null) return address !in prefs.recipients && address !in ownAddresses
        val now = nowMs ?: return true // no verified network clock: fail closed, keep the confirmation.
        val freshSince = now - com.lockwallet.app.policy.SendPolicy.COOLDOWN_MS
        return contact.addedAtMs > freshSince || (contact.editedAtMs != null && contact.editedAtMs > freshSince)
    }

    private fun confirmSuffixFor(address: String, isNew: Boolean): String? =
        if (isNew && policy.confirmNewAddress) address.takeLast(4) else null

    private fun contactLine(address: String): List<Pair<String, String>> =
        policy.contact(address)?.let { listOf(com.lockwallet.app.ui.PR.CONTACT to it.name) } ?: emptyList()

    /** Tightening changes: immediate, no PIN. */
    fun enableAllowlist() {
        policy.enableAllowlist()
        policyVersion++
        notice = null
    }
    fun setConfirmNewAddress(on: Boolean) {
        if (on) { policy.confirmNewAddress = true; policyVersion++ }
        else c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.ConfirmNewOff)))
    }
    fun cancelPolicyChange() {
        policy.cancelPending()
        policyVersion++
    }

    /** Daily limit from the settings sheet: lower/enable now; raise/remove asks for the PIN first. */
    fun requestDailyLimit(text: String) = c.launchOp {
        val lamports = if (text.isBlank()) 0L else UserAmount.sol(text)
        if (policy.limitChangeLoosens(lamports)) {
            c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.Limit(lamports))))
        } else {
            policy.requestLimit(lamports, policyNow()); policyVersion++
        }
    }

    /** Called after the PIN for a loosening change. */
    internal suspend fun applyPolicyLoosening(change: PolicyChange) {
        when (change) {
            PolicyChange.ConfirmNewOff -> policy.confirmNewAddress = false
            PolicyChange.AllowlistOff -> if (policy.allowlistOnly) policy.requestAllowlistOff(policyNow())
            is PolicyChange.Limit -> policy.requestLimit(change.lamports, policyNow())
        }
        policyVersion++
    }

    /** Applies matured pending changes and reconciles unanchored spends/contacts using verified network time. */
    suspend fun settlePolicy() {
        if (policy.pending() == null && policy.unanchoredSpendLamports() == 0L &&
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
        if (name.isBlank()) throw UserError(com.lockwallet.app.ui.PL.NEED_CONTACT_NAME)
        val canonical = pub?.toBase58() ?: shielded!!.canonicalBase58
        c.go(Screen.Authorize(AuthPurpose.AddContact(canonical, name.trim().take(com.lockwallet.app.policy.SendPolicy.MAX_NAME))))
    }

    /** V-02 CTSW: renaming a contact re-arms its 24 h freshness — validate now, then require the PIN. */
    fun requestRenameContact(address: String, name: String) = c.launchOp {
        if (policy.contact(address) == null) throw UserError(com.lockwallet.app.ui.RV.CONTACT_MISSING)
        val clean = name.trim().take(com.lockwallet.app.policy.SendPolicy.MAX_NAME)
        if (clean.isEmpty()) throw UserError(com.lockwallet.app.ui.PL.NEED_CONTACT_NAME)
        c.go(Screen.Authorize(AuthPurpose.RenameContact(address, clean)))
    }

    fun requestRemoveContact(address: String) = c.launchOp {
        if (policy.contact(address) == null) throw UserError(com.lockwallet.app.ui.RV.CONTACT_MISSING)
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
        policy.removeContact(address)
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

    /** Current fee choice for traditional transactions (Minimum / Standard / Fast + optional ceiling). */
    fun feePreference(): com.lockwallet.data.rpc.FeePreference = prefs.feePreference

    fun setFeePreference(p: com.lockwallet.data.rpc.FeePreference) {
        prefs.feePreference = p
        coordinator.feePreference = p
        feeVersion++
    }

    var feeVersion by mutableStateOf(0)
        private set

    /** Estimated traditional-send budgets for every tier (SOL transfer), refreshed by the Send screen. */
    var sendFeeBudgets by mutableStateOf<Map<com.lockwallet.data.rpc.FeeTier, com.lockwallet.data.rpc.ComputeBudget>>(emptyMap())
        private set

    suspend fun refreshSendFeeBudgets(toText: String?) {
        val w = wallet() ?: return
        val to = toText?.trim()?.let { SolanaPublicKey.fromBase58OrNull(it) }
        val result = runCatching {
            net { coordinator.budgetsForAll(com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS, listOfNotNull(w.address, to), prefs.feePreference.maxTotalLamports) }
        }
        sendFeeBudgets = result.getOrDefault(emptyMap())
        feeQuoteUnavailable = result.isFailure || coordinator.lastFeeQuoteFailed
    }

    /** LW2-01: the live priority-fee quote could not be read; Standard/Fast estimates are not live. */
    var feeQuoteUnavailable by mutableStateOf(false)
        private set

    private fun buildSol(w: WalletInfo, to: SolanaPublicKey, amountText: String, max: Boolean, destNowMs: Long? = null): Pair<TxIntent, ReviewInfo> {
        val me = w.address
        val balRead = reader.balanceVerified(me)
        val bal = balRead.value
        val rent0 = reader.rentExempt(0)
        val destRead = reader.accountVerified(to)
        val dest = destRead.value
        if (dest?.executable == true) throw UserError(S.DEST_EXECUTABLE)
        // Fixed compute budget so the exact fee (base + priority) is known before the amount ("send max").
        val budget = coordinator.budgetFor(com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS, listOf(me, to), prefs.feePreference)
        val fee = budget.totalFeeLamports
        val amount = if (max) bal - fee else UserAmount.sol(amountText)
        // Subtraction form: a huge typed amount can never overflow past the balance check.
        if (amount <= 0 || amount > bal - fee) throw UserError(S.insufficient(bal, fee))
        val remaining = bal - amount - fee
        if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - fee))
        if (dest == null && amount < rent0) throw UserError(S.newAccountMin(rent0))
        val warnings = mutableListOf<String>()
        if (!balRead.crossChecked || !destRead.crossChecked || prefs.customRpc) {
            warnings += com.lockwallet.app.ui.tr(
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
        }
        poisoning(to, w)?.let { warnings += it }
        if (dest != null && dest.owner != ProgramIds.SYSTEM) warnings += S.destOwnedBy(dest.owner.toBase58())
        if (!Ed25519Curve.isOnCurve(to.toByteArray())) warnings += S.DEST_OFF_CURVE
        if (dest == null) warnings += S.DEST_NEW
        val isNew = isNewDestination(to.toBase58(), destNowMs)
        val intent = TxIntent(TxKind.SEND_SOL, me, "${Fmt.sol(amount)} SOL → ${to.toBase58().take(4)}…${to.toBase58().takeLast(4)}", to.toBase58(), amount, 9, null,
            listOf(SystemIx.transfer(me, to, amount)), autoBudget = true, budget = budget, feeCapLamports = fee)
        val info = ReviewInfo(com.lockwallet.app.ui.RV.SEND_SOL, contactLine(to.toBase58()) + listOf(
            com.lockwallet.app.ui.SS.AMOUNT to "${Fmt.sol(amount)} SOL" + if (max) com.lockwallet.app.ui.RV.MAX_SUFFIX else "",
            com.lockwallet.app.ui.SS.BALANCE_AFTER to "${Fmt.solGrouped(remaining)} SOL",
        ), warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
        return intent to info
    }

    /** Address poisoning (spec §13.6): see [com.lockwallet.app.policy.Lookalike]. */
    internal fun poisoning(to: SolanaPublicKey, w: WalletInfo): String? {
        val t = to.toBase58()
        val known = prefs.recipients + c.wallets.map { it.address.toBase58() } + policy.contacts().map { it.address }
        val look = com.lockwallet.app.policy.Lookalike.find(t, known.distinct())
        return look?.let { S.similarTo(it) }
    }

    /** Builds, analyses, prices and simulates; then shows the Review screen (refusals are shown there too). */
    internal suspend fun prepare(intent: TxIntent, info: ReviewInfo, again: suspend () -> Unit) {
        prepared?.let { coordinator.cancel(it) }
        enforcePolicy(intent)
        coordinator.feePreference = feePreference()
        val capped = if (intent.feeCapLamports != null) intent else intent.withCap(coordinator.feePreference.maxTotalLamports)
        val p = net { coordinator.prepare(if (capped.autoBudget) capped else capped.withAutoBudget()) }
        prepared = p; review = info
        retry = again
        c.go(Screen.Review)
    }

    fun cancelReview() { prepared?.let { coordinator.cancel(it) }; prepared = null; review = null; c.home() }

    /** "Assinar": refresh validity first; the PIN screen follows. */
    fun authorize() = c.launchOp {
        val p = prepared ?: return@launchOp
        val w = wallet() ?: return@launchOp
        if (!p.signable || p.intent.wallet != w.address) return@launchOp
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
            throw UserError(com.lockwallet.app.ui.RV.labelInvalid(com.lockwallet.app.policy.LightningPolicy.MAX_LABEL))
        }
        if (clean.any { it.isISOControl() }) {
            throw UserError(com.lockwallet.app.ui.RV.LABEL_CHARS)
        }
    }

    /** Returns the dual-endpoint verified network time (epoch ms) on success; used as the cooldown anchor
     *  fallback captured at request time so the post-auth save survives transient RPC failures. */
    suspend fun validateNewLightningAddress(rawAddress: String, rawLabel: String): Long {
        if (lightningPolicy.isTampered()) throw UserError(com.lockwallet.app.ui.RV.LIGHTNING_INVALID)
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        val clean = rawAddress.trim()
        val key = SolanaPublicKey.fromBase58OrNull(clean) ?: throw UserError(S.BAD_ADDRESS)
        if (key.toBase58() != clean) throw UserError(S.BAD_ADDRESS)
        if (key == w.address) throw UserError(S.SELF_SEND)
        validateLightningLabel(rawLabel)
        if (lightningPolicy.trustedAddress(key.toBase58()) != null) {
            throw UserError(com.lockwallet.app.ui.PL.ADDR_EXISTS)
        }
        val netNow = policyNow()
        val clk = c.provider.attemptClock()
        val rem = lightningPolicy.remainingCooldownMs(netNow, clk.bootCount(), clk.elapsedRealtimeMs())
        if (rem > 0L) {
            throw UserError(com.lockwallet.app.ui.PL.waitTrusted(com.lockwallet.app.policy.LightningPolicy.formatRemaining(rem)))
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
            // V-15 CDFB (red-team review 5.6.0): the request-time fallback is floored by the highest verified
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
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.CANT_SAVE_ADDR)
        }
    }

    internal fun applyRenameLightningAddress(address: String, label: String) {
        try {
            lightningPolicy.renameTrustedAddress(address, label)
            lightningVersion++
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.CANT_RENAME_ADDR)
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.LIGHTNING_INVALID)
        }
    }

    internal fun applyRemoveLightningAddress(address: String) {
        try {
            lightningPolicy.removeTrustedAddress(address)
            lightningVersion++
        } catch (e: IllegalArgumentException) {
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.ADDR_MISSING)
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.LIGHTNING_INVALID)
        }
    }

    internal fun applyLightningMultiplier(multiplier: com.lockwallet.data.rpc.LightningMultiplier) {
        try {
            lightningPolicy.setMultiplier(multiplier)
            lightningVersion++
        } catch (e: IllegalStateException) {
            throw UserError(e.message ?: com.lockwallet.app.ui.RV.LIGHTNING_INVALID)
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
     * Prepares and authorizes an Envio Relâmpago SOL transfer strictly to a previously registered
     * trusted address, using an isolated [TxCoordinator.lightningBudgetFor] compute budget.
     */
    fun sendLightningSol(
        trustedAddress: String,
        amountText: String,
        multiplier: com.lockwallet.data.rpc.LightningMultiplier,
    ) = c.launchOp {
        val w = wallet() ?: throw UserError(S.NO_WALLET)
        if (lightningPolicy.isTampered()) throw UserError(com.lockwallet.app.ui.RV.LIGHTNING_INVALID)
        val trusted = lightningPolicy.trustedAddress(trustedAddress)
            ?: throw UserError(com.lockwallet.app.ui.RV.PICK_TRUSTED)
        val to = SolanaPublicKey.fromBase58OrNull(trusted.address) ?: throw UserError(S.BAD_ADDRESS)
        if (to == w.address) throw UserError(S.SELF_SEND)
        val pinOnlyMode = !c.lightningBiometricReady
        val amount = UserAmount.sol(amountText)
        if (pinOnlyMode && amount > com.lockwallet.app.policy.LightningPolicy.PIN_ONLY_MAX_LAMPORTS) {
            throw UserError(com.lockwallet.app.ui.RV.NO_BIO_LIMIT_TX)
        }
        if (amount > com.lockwallet.custody.local.UnlockedWallet.LIGHTNING_CUSTODY_MAX_LAMPORTS) {
            throw UserError(com.lockwallet.app.ui.RV.MAX_LIMIT_TX_LONG)
        }
        // R4-S1: Envio Relâmpago obeys the same send protections as a regular send (contacts-only mode with its
        // 24 h aging and the daily limit). A trusted address only shortens the review, never the protections.
        enforceLightningPolicy(to.toBase58(), amount)
        val (intent, budget) = net {
            val me = w.address
            val bal = reader.balance(me)
            val rent0 = reader.rentExempt(0)
            val dest = reader.account(to)
            if (dest?.executable == true) throw UserError(S.DEST_EXECUTABLE)
            val b = coordinator.lightningBudgetFor(
                com.lockwallet.data.rpc.TxCoordinator.SOL_TRANSFER_UNITS,
                listOf(me, to),
                multiplier,
            )
            val fee = b.totalFeeLamports
            if (amount <= 0L || amount > bal - fee) throw UserError(S.insufficient(bal, fee))
            val remaining = bal - amount - fee
            if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - fee))
            if (dest == null && amount < rent0) throw UserError(S.newAccountMin(rent0))
            TxIntent(
                TxKind.SEND_SOL,
                me,
                com.lockwallet.app.ui.RV.lightningSummary(multiplier.label, Fmt.sol(amount), trusted.label),
                to.toBase58(),
                amount,
                9,
                null,
                listOf(SystemIx.transfer(me, to, amount)),
                autoBudget = true,
                budget = b,
                feeCapLamports = b.totalFeeLamports,
            ) to b
        }
        lightningEstimatedBudget = budget
        lightningPrepared?.let { coordinator.cancel(it) }
        val prep = net { coordinator.prepare(intent) }
        if (!prep.signable) {
            val reason = prep.blockers.firstOrNull()?.let { TxText.blocker(it) }
                ?: prep.analysis.blockers.firstOrNull()?.let { TxText.finding(it) }
                ?: S.FEE_UNKNOWN
            coordinator.cancel(prep)
            throw UserError(reason)
        }
        lightningPrepared = prep
        lightningSelectedDest = to.toBase58()
        c.authorizeLightningSendInOp()
    }

    internal suspend fun signLightningAndSubmit(s: UnlockedWallet, pinOnlyMode: Boolean) = spendMutex.withLock {
        val p = lightningPrepared
        val selectedDest = lightningSelectedDest
        val sig: ByteArray
        try {
            if (p == null || !p.signable || selectedDest == null || s.info.address != p.intent.wallet) {
                throw UserError(com.lockwallet.app.ui.RV.NO_LIGHTNING_READY)
            }
            if (lightningPolicy.isTampered() || lightningPolicy.trustedAddress(selectedDest) == null) {
                throw UserError(com.lockwallet.app.ui.PL.NOT_TRUSTED)
            }
            if (p.intent.counterparty != selectedDest) {
                throw UserError(com.lockwallet.app.ui.RV.RECIPIENT_DIFFERS)
            }
            val expectedDest = SolanaPublicKey.fromBase58OrNull(selectedDest)
                ?: throw UserError(S.BAD_ADDRESS)
            if (!net { coordinator.stillValid(p) }) {
                throw UserError(S.BLOCKHASH_EXPIRED)
            }
            val amount = p.intent.amountUnits ?: Long.MAX_VALUE
            val maxCap = if (pinOnlyMode) com.lockwallet.app.policy.LightningPolicy.PIN_ONLY_MAX_LAMPORTS
                else com.lockwallet.custody.local.UnlockedWallet.LIGHTNING_CUSTODY_MAX_LAMPORTS
            if (amount > maxCap) {
                throw UserError(if (pinOnlyMode) com.lockwallet.app.ui.RV.NO_BIO_LIMIT
                    else com.lockwallet.app.ui.RV.MAX_LIMIT_TX)
            }
            // Re-verify contacts-only mode and the daily limit right before signing under spendMutex
            // (LW-RT-02 / §5.3; R4-S1: contacts-only mode was not applied to Envio Relâmpago).
            enforceLightningPolicy(selectedDest, amount)
            if (c.signingBlockedByTampering()) throw UserError(S.TAMPERING_BLOCKED)
            sig = c.io { s.signLightningApproved(p.messageBytes, p.messageHash, expectedDest, maxCap) }
        } finally {
            s.close()
        }
        val rec = net { coordinator.submit(p, sig) }
        p.intent.counterparty?.let { prefs.recipients = prefs.recipients + it }
        recordPolicySpend(p.intent.amountUnits ?: 0L)
        records[rec.signature] = rec
        lightningPrepared = null
        lightningSelectedDest = null
        c.go(Screen.TxStatus(rec.signature))
    }

    /** Called with the freshly unlocked session (closed here). Signs the approved bytes, persists, sends. */
    internal suspend fun signAndSubmit(s: UnlockedWallet) = spendMutex.withLock {
        val p = prepared
        val sig: ByteArray
        try {
            if (p == null || !p.signable || s.info.address != p.intent.wallet) { c.go(Screen.Home); return@withLock }
            if (!net { coordinator.stillValid(p) }) { notice = S.BLOCKHASH_EXPIRED; c.go(Screen.Review); return@withLock }
            try { enforcePolicy(p.intent) } catch (e: UserError) { notice = e.message; c.go(Screen.Review); return@withLock }
            if (c.signingBlockedByTampering()) { notice = S.TAMPERING_BLOCKED; c.go(Screen.Review); return@withLock }
            sig = c.io { s.signApproved(p.messageBytes, p.messageHash) }
        } finally { s.close() }
        submitSigned(p, sig)
    }

    private suspend fun submitSigned(p: PreparedTx, sig: ByteArray) {
        val rec = net { coordinator.submit(p, sig) }
        p.intent.counterparty?.let { prefs.recipients = prefs.recipients + it }
        if (p.intent.kind == TxKind.SEND_SOL) recordPolicySpend(p.intent.amountUnits ?: 0L)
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

    fun resetEndpoints() {
        applyConfig(NetworkConfig.MAINNET_DEFAULT)
        notice = S.URL_RESET
    }

    /** Privacy Rings endpoint (Helius HTTPS + api-key). Never the app-wide primary (ADR 0023, decision 6):
     *  /v1/spr traffic (indexer, prover) uses the dedicated, Mainnet-verified service and fails closed. */
    private fun sprUrl(): String = prefs.sprEndpoint ?: throw UserError(S.SPR_NOT_SET)

    /** Validates and stores the dedicated Privacy Rings endpoint; any active confidential session is closed first. */
    fun saveSprEndpoint(url: String) = c.launchOp {
        val u = com.lockwallet.data.rpc.PrivacyEndpoint.rpcUrl(url) ?: throw UserError(S.SPR_BAD_URL)
        when (val r = net { net.check(u, Cluster.MAINNET) }) {
            EndpointCheck.Ok -> {}
            EndpointCheck.BadUrl -> throw UserError(S.SPR_BAD_URL)
            EndpointCheck.Unreachable -> throw UserError(S.SPR_UNREACHABLE)
            is EndpointCheck.OtherNetwork -> throw UserError(S.urlOther(r.known))
        }
        privacyStep(scanning = true) { net { privacyEndpoint.check(u) } }
        leavePrivacy()
        prefs.sprEndpoint = u
        notice = S.SPR_SAVED
    }

    fun resetSprEndpoint() {
        leavePrivacy()
        prefs.sprEndpoint = null
        notice = S.SPR_REMOVED
    }

    private fun applyConfig(cfg: NetworkConfig) {
        leavePrivacy()
        generation++
        prefs.network = cfg; net.select(cfg); config = cfg
        balance = Loadable.Idle; tokens = Loadable.Idle; stakes = Loadable.Idle; validators = Loadable.Idle; details.clear(); onSelect()
    }

    // ------------------------------------------------------------------ SPL / Token-2022

    fun holding(account: String): TokenHolding? = tokens.valueOrNull()?.firstOrNull { it.account.toBase58() == account }
    fun tokenName(h: TokenHolding) = h.symbol ?: h.name ?: (h.state.mint.toBase58().take(4) + "…" + h.state.mint.toBase58().takeLast(4))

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
                lines += com.lockwallet.app.ui.RV.NEW_ACCOUNT_DEPOSIT to com.lockwallet.app.ui.RV.ataRent(Fmt.sol(ataRent))
            } else {
                val d = try { TokenState.parseAccount(program, ataAcc.data) } catch (_: MalformedException) { throw UserError(S.BAD_TOKEN_DEST) }
                if (ataAcc.owner != program || d.mint != h.state.mint || d.owner != to) throw UserError(S.BAD_TOKEN_DEST)
                if (d.frozen) throw UserError(S.TOKEN_FROZEN_DEST)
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
        if (fee < 0L || ataRent < 0L || fee > bal || ataRent > bal - fee) {
            throw UserError(S.insufficient(bal, if (fee > Long.MAX_VALUE - ataRent) Long.MAX_VALUE else fee + ataRent))
        }
        val name = tokenName(h)
        val isNew = isNewDestination(to.toBase58(), destNowMs)
        val ctx = AnalysisContext(ctxAccounts, mapOf(h.state.mint to h.mintFacts()!!))
        val intent = TxIntent(TxKind.SEND_TOKEN, me, "${Fmt.units(amount, mint.decimals)} $name → ${TxText.short(to)}", to.toBase58(), amount, mint.decimals,
            h.state.mint.toBase58(), ixs, ctx)
        val info = ReviewInfo(com.lockwallet.app.ui.TK.send(name), contactLine(to.toBase58()) + listOf(
            com.lockwallet.app.ui.SS.AMOUNT to "${Fmt.units(amount, mint.decimals)} $name",
            "Token" to "${TxText.program(program)} · mint ${TxText.short(h.state.mint)}" + if (h.name != null || h.symbol != null) com.lockwallet.app.ui.RV.ISSUER_UNVERIFIED else "",
            com.lockwallet.app.ui.RV.TOKEN_BALANCE_AFTER to Fmt.units(h.state.amount - amount, mint.decimals),
        ) + lines, warnings, if (isNew) S.ACK_NEW_RECIPIENT else null, confirmSuffixFor(to.toBase58(), isNew))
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
            TxIntent(TxKind.CLOSE_TOKEN, me, com.lockwallet.app.ui.RV.closeSummary(tokenName(h), Fmt.sol(acc.lamports)), null, acc.lamports, 9, h.state.mint.toBase58(), ixs, ctx) to
                ReviewInfo(com.lockwallet.app.ui.RV.CLOSE_TOKEN, listOf(
                    "Token" to tokenName(h),
                    com.lockwallet.app.ui.RV.DEPOSIT_RETURNED to "${Fmt.sol(acc.lamports)} SOL",
                    com.lockwallet.app.ui.RV.NET_GAIN to "${Fmt.sol((acc.lamports - fee).coerceAtLeast(0L))} SOL",
                ), listOf(S.CLOSE_NOTE), null)
        }
        prepare(intent, info) { doReviewClose(account) }
    }

    // ------------------------------------------------------------------ native staking (never liquid)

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
    /** Network staking yield before commission (see [Curated.networkApy]); null = unknown, never estimated offline. */
    var networkApy by mutableStateOf<Double?>(null)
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
            // Best effort: the list stays usable if the yield inputs are unavailable (shown as "—").
            networkApy = try {
                net { Curated.networkApy(reader.inflationRate().validatorPpb / 1e9, reader.supply(), v) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { networkApy }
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
            val bal = reader.balance(me)
            if (fee < 0L || lamports > bal || fee > bal - lamports) {
                throw UserError(S.insufficient(bal, if (fee > Long.MAX_VALUE - rent) Long.MAX_VALUE else fee + rent))
            }
            val remaining = bal - lamports - fee
            if (remaining in 1 until rent0) throw UserError(S.residual(rent0, bal - fee - rent))
            val warnings = mutableListOf(S.STAKE_WARMUP)
            if (v.delinquent) warnings += S.VALIDATOR_DELINQUENT
            if (v.commission >= 10) warnings += S.highCommission(v.commission)
            if (curatedView == null) warnings += S.NOT_CURATED
            stakeIntent(TxKind.STAKE_CREATE, me, com.lockwallet.app.ui.RV.stakeSummary(Fmt.sol(amount), TxText.short(voteKey)), amount, ixs, vote) to ReviewInfo(com.lockwallet.app.ui.RV.DO_STAKE, listOf(
                com.lockwallet.app.ui.RV.DELEGATED_AMOUNT to "${Fmt.sol(amount)} SOL",
                com.lockwallet.app.ui.RV.ACCOUNT_RESERVE to "${Fmt.sol(rent)} SOL",
                com.lockwallet.app.ui.SS.VALIDATOR to com.lockwallet.app.ui.RV.validatorLine(curatedView?.entry?.name?.let { "$it · " } ?: "", TxText.short(voteKey), v.commission.toString()),
                com.lockwallet.app.ui.SK.ACCOUNT to com.lockwallet.app.ui.RV.seeded(TxText.short(addr), seed.toString()),
                com.lockwallet.app.ui.RV.AUTHORITIES to com.lockwallet.app.ui.RV.AUTHORITIES_VALUE,
                com.lockwallet.app.ui.SS.BALANCE_AFTER to "${Fmt.solGrouped(remaining)} SOL",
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
            stakeIntent(TxKind.STAKE_DEACTIVATE, me, com.lockwallet.app.ui.RV.deactivateSummary(TxText.short(v.address)), v.state.delegatedStake, ixs) to ReviewInfo(com.lockwallet.app.ui.RV.DEACTIVATE_STAKE, listOf(
                com.lockwallet.app.ui.RV.ACCOUNT to TxText.short(v.address),
                com.lockwallet.app.ui.RV.IN_STAKE to "${Fmt.sol(v.state.delegatedStake)} SOL",
                com.lockwallet.app.ui.RV.CURRENT_EPOCH to "${ep.epoch}",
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
            stakeIntent(TxKind.STAKE_WITHDRAW, me, com.lockwallet.app.ui.RV.withdrawSummary(Fmt.sol(v.lamports)), v.lamports, ixs) to ReviewInfo(com.lockwallet.app.ui.SK.WITHDRAW_HIDDEN, listOf(
                com.lockwallet.app.ui.RV.WITHDRAWN_AMOUNT to "${Fmt.sol(v.lamports)} SOL",
                com.lockwallet.app.ui.RV.DESTINATION to com.lockwallet.app.ui.RV.YOU_LC,
                com.lockwallet.app.ui.RV.FEE to "${Fmt.sol(fee)} SOL",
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
            val bal = reader.balance(me)
            if (fee < 0L || rent > bal || fee > bal - rent) {
                throw UserError(S.insufficient(bal, if (fee > Long.MAX_VALUE - rent) Long.MAX_VALUE else fee + rent))
            }
            stakeIntent(TxKind.STAKE_SPLIT, me, com.lockwallet.app.ui.RV.splitSummary(Fmt.sol(amount), TxText.short(v.address)), amount, ixs) to ReviewInfo(com.lockwallet.app.ui.RV.SPLIT_STAKE, listOf(
                com.lockwallet.app.ui.RV.MOVED_NEW to "${Fmt.sol(amount)} SOL",
                com.lockwallet.app.ui.RV.STAYS_ORIGINAL to "${Fmt.sol(left)} SOL",
                com.lockwallet.app.ui.RV.NEW_ACCOUNT to com.lockwallet.app.ui.RV.seeded(TxText.short(dest), seed.toString()),
                com.lockwallet.app.ui.RV.NEW_RESERVE to "${Fmt.sol(rent)} SOL",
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
            stakeIntent(TxKind.STAKE_MERGE, me, com.lockwallet.app.ui.RV.mergeSummary(TxText.short(s.address), TxText.short(d.address)), s.lamports, ixs) to ReviewInfo(com.lockwallet.app.ui.RV.MERGE_STAKE, listOf(
                com.lockwallet.app.ui.RV.RECEIVING_ACCOUNT to "${TxText.short(d.address)} · ${Fmt.sol(d.lamports)} SOL",
                com.lockwallet.app.ui.RV.MERGED_CLOSED to "${TxText.short(s.address)} · ${Fmt.sol(s.lamports)} SOL",
                com.lockwallet.app.ui.RV.TOTAL_AFTER to "${Fmt.sol(d.lamports + s.lamports)} SOL",
            ), emptyList(), null)
        }
        prepare(intent, info) { doMerge(dest, source) }
    }
}

/** Localized visibility line of a confidential operation (the native review text is not translated). */
internal fun privacyVisibility(operation: String): String = when (operation) {
    "deposit_sol" -> com.lockwallet.app.ui.PR.DEPOSIT_VIS
    "transfer_sol" -> com.lockwallet.app.ui.PR.TRANSFER_VIS
    "withdraw_sol" -> com.lockwallet.app.ui.PR.WITHDRAW_VIS
    else -> throw ChainModel.UserError(com.lockwallet.app.ui.RV.UNKNOWN_OP)
}

/**
 * Maps confidential-balance failures to localized text. The native Default Ring layer and the V1 coordinator
 * report fixed technical sentences in a single language; they are classified here and never shown verbatim.
 * Matching uses short ASCII fragments of those fixed sentences.
 */
internal object PrivacyErrors {
    fun localize(e: Throwable, scanning: Boolean = false): String = when (e) {
        is com.lockwallet.data.rpc.PrivacyEndpointException -> when (e.reason) {
            com.lockwallet.data.rpc.PrivacyEndpointException.Reason.ACCESS_DENIED -> com.lockwallet.app.ui.RV.CONF_ACCESS_DENIED
            com.lockwallet.data.rpc.PrivacyEndpointException.Reason.UNSUPPORTED -> com.lockwallet.app.ui.RV.CONF_SERVICE_UNAVAILABLE
            com.lockwallet.data.rpc.PrivacyEndpointException.Reason.BUSY -> com.lockwallet.app.ui.RV.CONF_BUSY
            com.lockwallet.data.rpc.PrivacyEndpointException.Reason.UNREACHABLE -> com.lockwallet.app.ui.RV.CONF_NETWORK_FAILED
            com.lockwallet.data.rpc.PrivacyEndpointException.Reason.BAD_RESPONSE -> com.lockwallet.app.ui.RV.CONF_BAD_RESPONSE
        }
        is ChainModel.UserError -> e.message ?: com.lockwallet.app.ui.RV.CONF_PREPARE_FAILED
        is com.lockwallet.data.rpc.PrivacyPrepBlockedException -> com.lockwallet.app.ui.TxText.blocker(e.blocker)
        is com.lockwallet.data.rpc.RpcException ->
            if (e.kind == com.lockwallet.data.rpc.RpcException.Kind.RPC_ERROR) refused(e) else S.rpc(e)
        is com.lockwallet.custody.local.CustodyException -> S.reason(e.reason)
        is org.json.JSONException -> com.lockwallet.app.ui.RV.CONF_BAD_RESPONSE
        else -> native(e.message.orEmpty(), scanning)
    }

    private fun refused(e: com.lockwallet.data.rpc.RpcException): String = refused(e.message.orEmpty(), e.rpcCode)

    /** Coordinator refusals carry no JSON-RPC code; a node's own error (with a code) goes through [S.refused]. */
    private fun refused(m: String, code: Long?): String = when {
        code != null -> S.refused(code, m)
        "simula" in m -> com.lockwallet.app.ui.TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.SIMULATION_FAILED)
        "blockhash" in m -> S.BLOCKHASH_EXPIRED
        "reconcilia" in m -> com.lockwallet.app.ui.TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.BUSY)
        "taxa" in m -> com.lockwallet.app.ui.TxText.blocker(com.lockwallet.data.rpc.PrepBlocker.FEE_UNAVAILABLE)
        else -> com.lockwallet.app.ui.RV.CONF_PREPARE_FAILED
    }

    private fun native(m: String, scanning: Boolean): String = when {
        m == "LW_SPR_ACCESS_DENIED" -> com.lockwallet.app.ui.RV.CONF_ACCESS_DENIED
        m == "LW_SPR_UNSUPPORTED" -> com.lockwallet.app.ui.RV.CONF_SERVICE_UNAVAILABLE
        m == "LW_SPR_BEHIND" -> com.lockwallet.app.ui.RV.CONF_INDEXER_BEHIND
        m == "LW_SPR_BUSY" -> com.lockwallet.app.ui.RV.CONF_BUSY
        m == "LW_SPR_SYNC_FAILED" -> com.lockwallet.app.ui.RV.CONF_SYNC_FAILED
        "insuficiente" in m -> com.lockwallet.app.ui.RV.CONF_INSUFFICIENT
        "provador TEE" in m -> com.lockwallet.app.ui.RV.CONF_PROVER_FAILED
        "encerrada" in m || "privacy session" in m -> com.lockwallet.app.ui.RV.CONF_SESSION_ENDED
        "Biblioteca nativa" in m || "privacy state" in m -> com.lockwallet.app.ui.RV.CONF_UNAVAILABLE
        "api-key" in m || "Endpoint" in m || "endpoint Helius" in m -> S.SPR_BAD_URL
        "confidencial de destino" in m -> com.lockwallet.app.ui.RV.CONF_BAD_ADDRESS
        "Solana de destino" in m -> S.BAD_ADDRESS
        "slot Solana" in m || "sincronizar" in m || "indexador" in m || "blockhash" in m || "rvore" in m ->
            if (scanning) com.lockwallet.app.ui.RV.CONF_SYNC_FAILED else com.lockwallet.app.ui.RV.CONF_NETWORK_FAILED
        scanning -> com.lockwallet.app.ui.RV.CONF_SYNC_FAILED
        else -> com.lockwallet.app.ui.RV.CONF_PREPARE_FAILED
    }
}
