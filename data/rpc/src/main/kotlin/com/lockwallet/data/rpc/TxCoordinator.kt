package com.lockwallet.data.rpc

import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Analysis
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.tx.ExpiryEvidence
import com.lockwallet.core.solana.tx.Instruction
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.core.solana.tx.TransactionState.AWAITING_AUTHORIZATION
import com.lockwallet.core.solana.tx.V1MessageFee
import com.lockwallet.core.solana.tx.TransactionState.CANCELLED
import com.lockwallet.core.solana.tx.TransactionState.CONFIRMED
import com.lockwallet.core.solana.tx.TransactionState.DRAFT
import com.lockwallet.core.solana.tx.TransactionState.EXPIRED
import com.lockwallet.core.solana.tx.TransactionState.FAILED
import com.lockwallet.core.solana.tx.TransactionState.FINALIZED
import com.lockwallet.core.solana.tx.TransactionState.PREPARED
import com.lockwallet.core.solana.tx.TransactionState.PROCESSED
import com.lockwallet.core.solana.tx.TransactionState.SIGNED
import com.lockwallet.core.solana.tx.TransactionState.SIMULATED
import com.lockwallet.core.solana.tx.TransactionState.SUBMITTED
import com.lockwallet.core.solana.tx.TransactionState.UNKNOWN
import com.lockwallet.core.solana.tx.TransactionStateMachine
import com.lockwallet.core.solana.tx.WireTransaction
import java.util.Base64

/** What the user asked for, plus the exact instructions that implement it. */
class TxIntent(
    val kind: TxKind,
    val wallet: SolanaPublicKey,
    val summary: String,
    val counterparty: String?,
    val amountUnits: Long?,
    val decimals: Int?,
    val mint: String?,
    val instructions: List<Instruction>,
    val context: AnalysisContext = AnalysisContext(),
    /**
     * Mainnet landing: when true the coordinator prepends SetComputeUnitLimit + SetComputeUnitPrice. [budget] fixes
     * both (so the caller can pre-compute the exact fee, e.g. "send max"); null = limit measured by a probe simulation
     * and price from recent prioritization fees.
     */
    val autoBudget: Boolean = false,
    val budget: ComputeBudget? = null,
    /**
     * Hard ceiling on the network fee (base + priority, in lamports) the user accepted for this transaction.
     * Enforced from the message bytes in [TxCoordinator.prepare]; never from an RPC answer.
     */
    val feeCapLamports: Long? = null,
)

/** Priority multipliers exclusively for Envio Relâmpago (never used by Traditional Send). */
enum class LightningMultiplier(val factor: Int, val label: String) {
    X2(2, "2x"),
    X3(3, "3x"),
    X4(4, "4x"),
    X5(5, "5x"),
}

/** Compute budget the wallet attaches to its own transactions. */
data class ComputeBudget(val unitLimit: Long, val microLamportsPerUnit: Long) {
    init { require(unitLimit in 1..com.lockwallet.core.solana.tx.FeeMath.MAX_UNITS && microLamportsPerUnit >= 0) }
    val priorityLamports: Long get() = com.lockwallet.core.solana.tx.FeeMath.priority(unitLimit, microLamportsPerUnit)
    /** Exact network fee of a single-signature message carrying this budget. */
    val totalFeeLamports: Long get() = com.lockwallet.core.solana.tx.FeeMath.LAMPORTS_PER_SIGNATURE + priorityLamports
    fun instructions(): List<Instruction> = listOf(
        com.lockwallet.core.solana.ix.ComputeBudgetIx.setUnitLimit(unitLimit),
        com.lockwallet.core.solana.ix.ComputeBudgetIx.setUnitPrice(microLamportsPerUnit),
    )
}

enum class PrepBlocker { BUSY, TOO_LARGE, ANALYZER, FEE_UNAVAILABLE, SIMULATION_FAILED, SIMULATION_UNAVAILABLE, FEE_OVER_CAP }

/** A confidential (Default Ring) preparation refused locally for a [PrepBlocker] reason. Nothing was signed. */
class PrivacyPrepBlockedException(val blocker: PrepBlocker) : Exception(blocker.name)

/**
 * Prepared Default Ring V1 transaction. Kept separate from PreparedTx so the
 * legacy TransactionAnalyzer never parses versioned transaction bytes.
 */
class PreparedPrivacyTx internal constructor(
    val wallet: SolanaPublicKey,
    val cluster: Cluster,
    message: ByteArray,
    val operation: String,
    val summary: String,
    val publicCounterparty: String?,
    amountLamports: Long,
    val feeLamports: Long,
    val lastValidBlockHeight: Long,
) : AutoCloseable {
    private val bytes = message.copyOf()
    var amountLamports: Long = amountLamports
        private set
    private var closed = false
    val messageBytes: ByteArray get() {
        check(!closed) { "mensagem confidencial encerrada" }
        return bytes.copyOf()
    }
    val messageHash: ByteArray get() {
        check(!closed) { "mensagem confidencial encerrada" }
        return java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
    }
    var signable: Boolean = true
        internal set

    @Synchronized
    override fun close() {
        if (closed) return
        bytes.fill(0)
        amountLamports = 0L
        signable = false
        closed = true
    }
}

/** A built, analysed and simulated transaction awaiting the user's authorization. Never persisted unsigned. */
class PreparedTx internal constructor(
    val intent: TxIntent,
    val cluster: Cluster,
    val analysis: Analysis,
    val feeLamports: Long?,
    val simulation: SimulationResult?,
    val lastValidBlockHeight: Long,
    val blockers: List<PrepBlocker>,
    state: TransactionState,
) {
    var state: TransactionState = state
        internal set
    val signable: Boolean get() = blockers.isEmpty() && state == AWAITING_AUTHORIZATION
    /** Exact bytes the custody layer must sign (identical to what was analysed and shown). */
    val messageBytes: ByteArray get() = analysis.messageBytes
    val messageHash: ByteArray get() = analysis.messageHash
    /** Payer lamports after the simulated execution, if the RPC returned it. */
    val simulatedPayerLamports: Long? get() = simulation?.accounts?.firstOrNull()?.lamports
}

/**
 * Drives the unified state machine (ADR 0010) against RPC: build → analyse → fee → simulate → (sign in custody)
 * → persist → send → reconcile. Never rebuilds a transaction whose outcome is uncertain; rebroadcasts only
 * the same signed bytes while the blockhash is valid; EXPIRED only with evidence. Blocking API.
 */
class TxCoordinator(private val net: NetworkManager, private val journal: TxJournal, private val now: () -> Long = System::currentTimeMillis) {
    private val enc = Base64.getEncoder()

    fun pendingFor(wallet: SolanaPublicKey): TxRecord? =
        journal.all().lastOrNull { it.wallet == wallet.toBase58() && it.cluster == net.config.cluster && it.unresolved }

    /**
     * Price per compute unit for a transaction writing [writable]: 75th percentile of recent non-zero per-slot
     * minimums, at least [PRICE_FLOOR], at most [PRICE_CAP]. Never fails (fallback = floor): fee data is advisory.
     */
    fun priorityPrice(writable: List<SolanaPublicKey>): Long = FeePolicy.unitPrice(FeeTier.FAST, recentFees(writable))

    /** Fee choice applied to traditional transactions (Send, tokens, stake). Never used by Envio Relâmpago. */
    @Volatile var feePreference: FeePreference = FeePreference.DEFAULT

    /**
     * LW2-01: true when the last prioritization-fee quote failed (offline or RPC error). The fee then falls back to the
     * tier's floor, and the UI must say so instead of presenting that floor as a live estimate.
     */
    @Volatile var lastFeeQuoteFailed: Boolean = false
        private set

    private fun recentFees(writable: List<SolanaPublicKey>): List<Long> =
        try {
            net.withFallback { it.getRecentPrioritizationFees(writable.distinct().take(64)) }.also { lastFeeQuoteFailed = false }
        } catch (_: RpcException) {
            lastFeeQuoteFailed = true
            emptyList()
        }

    /**
     * Budget with [unitLimit] for [pref]: the tier's unit price, clamped so the total fee never exceeds the user's
     * ceiling nor [MAX_OWN_PRIORITY]. [FeeTier.MINIMUM] pays the protocol base fee only.
     */
    fun budgetFor(unitLimit: Long, writable: List<SolanaPublicKey>, pref: FeePreference = feePreference): ComputeBudget {
        val fees = if (pref.tier == FeeTier.MINIMUM) emptyList() else recentFees(writable)
        return FeePolicy.budget(unitLimit, fees, pref)
    }

    /** Budgets for every tier from one fee snapshot, so the selector shows consistent numbers. */
    fun budgetsForAll(unitLimit: Long, writable: List<SolanaPublicKey>, maxTotalLamports: Long? = feePreference.maxTotalLamports): Map<FeeTier, ComputeBudget> {
        val fees = recentFees(writable)
        return FeeTier.entries.associateWith { FeePolicy.budget(unitLimit, fees, FeePreference(it, maxTotalLamports)) }
    }

    /**
     * Isolated priority fee estimation for Envio Relâmpago.
     *
     * Unlike [priorityPrice], this fails closed if [getRecentPrioritizationFees] throws [RpcException]
     * (it never silently falls back to a fabricated fee). Applies [multiplier] (2x..5x) strictly to the
     * reference micro-lamports/CU priority price — never to the 5,000-lamport base signature fee — and
     * clamps within [MAX_LIGHTNING_PRIORITY]. Zero shared state with [budgetFor].
     */
    fun lightningBudgetFor(
        unitLimit: Long,
        writable: List<SolanaPublicKey>,
        multiplier: LightningMultiplier,
    ): ComputeBudget {
        require(unitLimit in 1..com.lockwallet.core.solana.tx.FeeMath.MAX_UNITS)
        val fees = net.withFallback { it.getRecentPrioritizationFees(writable.distinct().take(64)) }
        return computeLightningBudgetFromFees(unitLimit, fees, multiplier)
    }

    /**
     * Queries recent prioritization fees once and computes exact isolated budgets for all four
     * Envio Relâmpago multipliers (2x..5x) from the same snapshot so fee comparisons are monotonic.
     */
    fun lightningBudgetsForAll(
        unitLimit: Long,
        writable: List<SolanaPublicKey>,
    ): Map<LightningMultiplier, ComputeBudget> {
        require(unitLimit in 1..com.lockwallet.core.solana.tx.FeeMath.MAX_UNITS)
        val fees = net.withFallback { it.getRecentPrioritizationFees(writable.distinct().take(64)) }
        return LightningMultiplier.entries.associateWith { m ->
            computeLightningBudgetFromFees(unitLimit, fees, m)
        }
    }

    private fun computeLightningBudgetFromFees(
        unitLimit: Long,
        fees: List<Long>,
        multiplier: LightningMultiplier,
    ): ComputeBudget {
        val nz = fees.filter { it > 0 }.sorted()
        val p75 = if (nz.isEmpty()) 0L else nz[minOf(nz.size * 3 / 4, nz.size - 1)]
        val referencePrice = p75.coerceIn(PRICE_FLOOR, PRICE_CAP)
        return budgetAtReferencePrice(unitLimit, referencePrice, multiplier)
    }

    companion object {
        /** RT-N05: hard cap on rebroadcast attempts when primary RPC lies about blockhash validity. */
        const val MAX_REBROADCASTS = 45
        /** Rent the public wallet may fund for protocol accounts in one confidential operation (0.01 SOL). */
        const val PRIVACY_RENT_ALLOWANCE = 10_000_000L
        /** Micro-lamports per compute unit. Floor keeps landing when fee markets report 0; cap bounds cost. */
        const val PRICE_FLOOR = 20_000L
        const val PRICE_CAP = 2_000_000L
        /** Ceiling of the priority fee on traditional wallet transactions: 0.001 SOL. */
        const val MAX_OWN_PRIORITY = 1_000_000L
        /** Ceiling of the priority fee on Envio Relâmpago transactions: 0.005 SOL (matches TransactionAnalyzer.MAX_PRIORITY_LAMPORTS). */
        const val MAX_LIGHTNING_PRIORITY = 5_000_000L
        /** Limit used when the probe simulation does not report consumed units. */
        const val DEFAULT_UNITS = 200_000L
        /**
         * Fixed limit for a plain SOL transfer. Measured on Mainnet: system transfer 150 CU + SetComputeUnitLimit
         * 150 CU + SetComputeUnitPrice 150 CU = 450 CU; 150 CU of headroom.
         */
        const val SOL_TRANSFER_UNITS = 600L
        /** Maximum plausible getLatestBlockhash validity window in blocks (E-57 / V-06 LVBI, red team 5.6.0).
         *  Real Mainnet windows are ~150 blocks; anything this far beyond the current height is a hostile or
         *  defective answer and is clamped for storage — relay then follows the blockhash itself. */
        const val LVBH_PLAUSIBILITY_WINDOW = 500L

        /** Minimum-floor budgets when live RPC prioritization quotes have not loaded yet. */
        fun floorLightningBudgets(unitLimit: Long = SOL_TRANSFER_UNITS): Map<LightningMultiplier, ComputeBudget> =
            LightningMultiplier.entries.associateWith { m -> budgetAtReferencePrice(unitLimit, PRICE_FLOOR, m) }

        private fun budgetAtReferencePrice(
            unitLimit: Long,
            referencePrice: Long,
            multiplier: LightningMultiplier,
        ): ComputeBudget {
            val multiplied = java.math.BigInteger.valueOf(referencePrice)
                .multiply(java.math.BigInteger.valueOf(multiplier.factor.toLong()))
            val maxPrice = java.math.BigInteger.valueOf(MAX_LIGHTNING_PRIORITY)
                .multiply(java.math.BigInteger.valueOf(1_000_000L))
                .divide(java.math.BigInteger.valueOf(unitLimit))
            val clamped = multiplied.min(maxPrice).longValueExact()
            return ComputeBudget(unitLimit, clamped)
        }
    }

    private fun writableKeys(ixs: List<Instruction>, payer: SolanaPublicKey) =
        (listOf(payer) + ixs.flatMap { ix -> ix.accounts.filter { it.writable }.map { it.key } }).distinct()

    /** Probe-simulates with the maximum limit to measure compute units, then sizes the limit with a 20 % margin. */
    private fun measuredBudget(intent: TxIntent, bh: com.lockwallet.core.solana.tx.Blockhash): ComputeBudget {
        val writable = writableKeys(intent.instructions, intent.wallet)
        val probe = ComputeBudget(com.lockwallet.core.solana.tx.FeeMath.MAX_UNITS, 0).instructions() + intent.instructions
        val units = try {
            val m = LegacyMessage.compile(intent.wallet, bh, probe)
            net.withFallback { it.simulate(WireTransaction.unsigned(m), listOf(intent.wallet)) }.unitsConsumed
        } catch (_: RpcException) { null } catch (_: IllegalArgumentException) { null }
        return budgetFor(FeePolicy.tightLimit(units), writable, intent.feeCapLamports?.let { feePreference.copy(maxTotalLamports = minOf(it, feePreference.maxTotalLamports ?: it)) } ?: feePreference)
    }

    fun prepare(intent: TxIntent): PreparedTx {
        var st = TransactionStateMachine.transition(DRAFT, PREPARED)
        val cluster = net.config.cluster
        val bh = net.withFallback { it.getLatestBlockhash() }
        // E-57 / V-06 LVBI: bound the RPC-reported validity window against the real block height. A hostile
        // or defective endpoint answering with an absurd lastValidBlockHeight would otherwise mint a journal
        // record that retransmits forever with EXPIRED unreachable (permanent PrepBlocker.BUSY). Clamping
        // only ever shortens the window — an honest answer (real windows are ~150 blocks) is never touched
        // — and the double-evidence expiry path still applies. Fail closed when no height can be established.
        val lvbh = minOf(bh.lastValidBlockHeight, net.withFallback { it.blockHeightForExpiry() } + LVBH_PLAUSIBILITY_WINDOW)
        val budget = if (!intent.autoBudget) null else intent.budget ?: measuredBudget(intent, bh.blockhash)
        val ixs = (budget?.instructions() ?: emptyList()) + intent.instructions
        val msg = LegacyMessage.compile(intent.wallet, bh.blockhash, ixs).serialize()
        val analysis = TransactionAnalyzer.analyze(msg, intent.wallet, intent.context)
        val blockers = mutableListOf<PrepBlocker>()
        if (pendingFor(intent.wallet) != null) blockers += PrepBlocker.BUSY
        if (msg.size + 1 + 64 > LegacyMessage.MAX_TX_SIZE) blockers += PrepBlocker.TOO_LARGE
        if (!analysis.signable) blockers += PrepBlocker.ANALYZER
        // The user's fee ceiling is checked against the bound computed from the exact bytes to be signed, so no RPC
        // answer (prioritization quotes, getFeeForMessage) can push the real cost past what was accepted.
        val cap = intent.feeCapLamports
        val boundFee = analysis.maxFeeLamports
        if (cap != null && (boundFee == null || boundFee > cap)) blockers += PrepBlocker.FEE_OVER_CAP
        if (blockers.isNotEmpty()) return PreparedTx(intent, cluster, analysis, null, null, lvbh, blockers, TransactionStateMachine.transition(st, CANCELLED))
        val fee = shownFee(analysis.maxFeeLamports, try { net.withFallback { it.getFeeForMessage(msg) } } catch (_: RpcException) { null })
        if (fee == null) blockers += PrepBlocker.FEE_UNAVAILABLE
        val sim = try {
            net.withFallback { it.simulate(WireTransaction.unsigned(LegacyMessage.parse(msg)), listOf(intent.wallet)) }
        } catch (_: RpcException) { null }
        when {
            sim == null -> blockers += PrepBlocker.SIMULATION_UNAVAILABLE
            sim.err != null -> blockers += PrepBlocker.SIMULATION_FAILED
        }
        if (blockers.isNotEmpty()) return PreparedTx(intent, cluster, analysis, fee, sim, lvbh, blockers, TransactionStateMachine.transition(st, CANCELLED))
        st = TransactionStateMachine.transition(st, SIMULATED)
        st = TransactionStateMachine.transition(st, AWAITING_AUTHORIZATION)
        return PreparedTx(intent, cluster, analysis, fee, sim, lvbh, emptyList(), st)
    }

    /**
     * Fee shown and budgeted: the larger of the bound computed from the bytes and the RPC's answer, so a lying RPC
     * can never make a transaction look cheaper than the protocol allows. Unknown only if neither is available.
     */
    private fun shownFee(local: Long?, rpc: Long?): Long? = when {
        local == null -> rpc
        rpc == null -> local
        else -> maxOf(local, rpc)
    }

    /** True while the prepared blockhash can still land; checked right before asking for authorization. */
    fun stillValid(p: PreparedTx): Boolean = try { net.withFallback { it.blockHeightForExpiry() } <= p.lastValidBlockHeight } catch (_: RpcException) { false }

    fun cancel(p: PreparedTx) { if (!p.state.terminal && !p.state.signed) p.state = TransactionStateMachine.transition(p.state, CANCELLED) }

    /** Persists the signed bytes (SIGNED) before the first submit, then sends. Returns the stored record. */
    fun submit(p: PreparedTx, signature: ByteArray): TxRecord {
        check(p.signable) { "not authorizable" }
        check(net.config.cluster == p.cluster) { "network changed" }
        require(signature.size == 64)
        val tx = WireTransaction.assemble(p.messageBytes, listOf(signature))
        p.state = TransactionStateMachine.transition(p.state, SIGNED)
        val t = now()
        var rec = TxRecord(Base58.encode(signature), p.cluster, p.intent.wallet.toBase58(), p.intent.kind, p.intent.summary, p.intent.counterparty,
            p.intent.amountUnits, p.intent.decimals, p.intent.mint, enc.encodeToString(tx), p.lastValidBlockHeight, p.feeLamports,
            SIGNED, t, t, 0, 0, null)
        journal.put(rec)
        rec = broadcast(rec, tx)
        p.state = rec.state
        return rec
    }

    /**
     * Prepare the exact V1 message produced by the native Default Ring session.
     * Simulation and fee estimation use the normal genesis-verified RPC path.
     */
    fun preparePrivacyV1(
        wallet: SolanaPublicKey,
        message: ByteArray,
        operation: String,
        summary: String,
        publicCounterparty: String?,
        amountLamports: Long,
        lastValidBlockHeight: Long,
    ): PreparedPrivacyTx {
        require(operation in setOf("deposit_sol", "transfer_sol", "withdraw_sol"))
        require(message.isNotEmpty() && (message[0].toInt() and 0xff) == 0x81)
        require(amountLamports > 0L && lastValidBlockHeight > 0L)
        val cluster = net.config.cluster
        if (pendingFor(wallet) != null) throw RpcException(RpcException.Kind.RPC_ERROR, "transação anterior aguardando reconciliação")
        if (message.size + 64 > 4_096) throw RpcException(RpcException.Kind.MALFORMED, "mensagem privada excede o limite v1")
        val blockHeight = net.withFallback { it.blockHeightForExpiry() }
        if (blockHeight > lastValidBlockHeight) throw RpcException(RpcException.Kind.RPC_ERROR, "blockhash expirado")
        // E-57 / V-06 LVBI: the same plausibility bound as the legacy path. The native session's reported
        // window must never mint an immortal V1 record: relay stops at the bound and retirement follows the
        // blockhash-dead-everywhere evidence during reconciliation.
        val boundedLastValid = minOf(lastValidBlockHeight, blockHeight + LVBH_PLAUSIBILITY_WINDOW)
        // Fee bound computed from the exact bytes (V1 header), never from the RPC alone: a lying endpoint
        // cannot under-report what the message can cost. Unpriceable layout ⇒ refuse to prepare.
        val localFee = V1MessageFee.maxFeeLamports(message)
            ?: throw RpcException(RpcException.Kind.RPC_ERROR, "orçamento da operação confidencial não pôde ser calculado localmente")
        // Dual-RPC independent verification (LW-RT-06.1): both primary and an independent secondary endpoint
        // must confirm fee bounds, clean execution, and bounded public-wallet lamport loss.
        val primary = net.primary()
        val secondary = net.secondaryOrNull()
            ?: throw RpcException(RpcException.Kind.TRANSPORT, "confirmação independente indisponível para operação confidencial")
        val primaryFee = primary.getFeeForMessage(message)
            ?: throw RpcException(RpcException.Kind.RPC_ERROR, "taxa de rede indisponível")
        val secondaryFee = secondary.getFeeForMessage(message)
            ?: throw RpcException(RpcException.Kind.RPC_ERROR, "taxa secundária indisponível")
        val fee = maxOf(localFee, primaryFee.coerceAtLeast(0L), secondaryFee.coerceAtLeast(0L))
        if (fee > MAX_OWN_PRIORITY + 5_000L) {
            throw RpcException(RpcException.Kind.RPC_ERROR, "taxa da operação confidencial excede o limite")
        }
        // The user's fee limit is a hard ceiling for every wallet transaction, confidential ones included. The
        // Default Ring message carries its own compute budget, so it cannot be repriced: refuse before signing.
        val cap = feePreference.maxTotalLamports
        if (cap != null && fee > cap) throw PrivacyPrepBlockedException(PrepBlocker.FEE_OVER_CAP)
        val unsignedTx = WireTransaction.unsignedV1(message)
        verifyPrivacySimulation(primary, wallet, unsignedTx, operation, amountLamports, fee)
        verifyPrivacySimulation(secondary, wallet, unsignedTx, operation, amountLamports, fee)
        if (net.config.cluster != cluster) throw RpcException(RpcException.Kind.WRONG_NETWORK, "rede alterada")
        return PreparedPrivacyTx(wallet, cluster, message, operation, summary, publicCounterparty, amountLamports, fee, boundedLastValid)
    }

    private fun verifyPrivacySimulation(
        client: RpcClient,
        wallet: SolanaPublicKey,
        unsignedTx: ByteArray,
        operation: String,
        amountLamports: Long,
        fee: Long,
    ) {
        val beforeSnap = client.getBalanceSnapshot(wallet)
        val simulation = client.simulateSnapshot(unsignedTx, listOf(wallet), minContextSlot = beforeSnap.slot).value
        if (simulation.err != null || simulation.accounts.size != 1 || simulation.unitsConsumed == null) {
            throw RpcException(RpcException.Kind.RPC_ERROR, "simulação da operação confidencial recusada")
        }
        // Balance-delta guard: the public wallet may lose at most the reviewed deposit (deposits only), the fee and a
        // small, fixed rent allowance. A tampered message that drains more is refused before any signature.
        val after = simulation.accounts.first()?.lamports
            ?: throw RpcException(RpcException.Kind.MALFORMED, "simulação sem o saldo resultante da carteira")
        val allowed = (if (operation == "deposit_sol") amountLamports else 0L) + fee + PRIVACY_RENT_ALLOWANCE
        if (beforeSnap.value - after > allowed) {
            throw RpcException(RpcException.Kind.RPC_ERROR, "a operação confidencial retiraria mais SOL do que o revisado")
        }
    }

    fun stillValidPrivacy(p: PreparedPrivacyTx): Boolean = try {
        net.config.cluster == p.cluster && net.withFallback { it.blockHeightForExpiry() } <= p.lastValidBlockHeight
    } catch (_: RpcException) { false }

    fun cancelPrivacy(p: PreparedPrivacyTx) { p.close() }

    /**
     * Persists only public/opaque data. Confidential amount, asset and balance
     * are intentionally omitted from the plaintext transaction journal.
     * The signature is returned by custody, which self-verifies the Ed25519
     * signature over the same message before handing it to this coordinator.
     */
    fun submitPrivacyV1(p: PreparedPrivacyTx, signature: ByteArray): TxRecord {
        check(p.signable) { "operação confidencial não autorizável" }
        check(net.config.cluster == p.cluster) { "network changed" }
        require(signature.size == 64)
        val tx = WireTransaction.assembleV1(p.messageBytes, listOf(signature))
        // Check blockhash validity once more after the second PIN authorization
        // and immediately before persisting/broadcasting the signed bytes.
        val height = net.withFallback { it.blockHeightForExpiry() }
        if (height > p.lastValidBlockHeight) {
            p.close()
            throw RpcException(RpcException.Kind.RPC_ERROR, "blockhash expirou antes do envio")
        }
        p.signable = false
        val t = now()
        var rec = TxRecord(
            Base58.encode(signature), p.cluster, p.wallet.toBase58(), TxKind.PRIVACY_RING,
            p.summary, p.publicCounterparty, null, null, null, enc.encodeToString(tx),
            p.lastValidBlockHeight, p.feeLamports, SIGNED, t, t, 0, 0, null,
        )
        p.close()
        try {
            journal.put(rec)
            rec = broadcast(rec, tx)
            return rec
        } finally {
            tx.fill(0)
        }
    }

    /**
     * Sends the same signed bytes to every configured endpoint (primary + secondary) to improve landing on Mainnet.
     * Accepted by at least one with the expected signature → SUBMITTED; otherwise UNKNOWN (reconciled later).
     */
    private fun broadcast(r: TxRecord, tx: ByteArray): TxRecord {
        val t = now()
        var accepted = false; var diverged = false; var lastError: String? = null
        for (c in net.broadcastClients()) {
            try {
                val sig = c.sendTransaction(tx)
                if (sig == r.signature) accepted = true else diverged = true
            } catch (e: RpcException) { if (lastError == null) lastError = e.message?.take(200) }
        }
        val next = when {
            // Even a preflight rejection is not proof of non-inclusion against a hostile RPC: stay UNKNOWN and reconcile.
            accepted -> r.copy(state = if (r.state == SIGNED) move(r.state, SUBMITTED) else r.state, detail = null)
            diverged -> r.copy(state = if (r.state == SIGNED) move(r.state, UNKNOWN) else r.state, detail = "assinatura divergente do RPC")
            else -> r.copy(state = if (r.state == SIGNED) move(r.state, UNKNOWN) else r.state, detail = lastError ?: "sem endpoint disponível")
        }.copy(updatedAtMs = t, lastBroadcastMs = t, broadcasts = r.broadcasts + 1)
        journal.put(next)
        return next
    }

    /** One reconciliation step for a signed, non-final record. */
    fun reconcile(r: TxRecord): TxRecord {
        if (!r.state.signed) return r
        if (r.state == EXPIRED || (r.state.terminal && r.statusVerified)) return r
        val t = now()
        // Legacy releases accepted terminal status from one RPC. Reopen any such record until two sources
        // independently re-confirm it; this migration deliberately prefers UNKNOWN over a possible double-send.
        val base = if (r.state in setOf(FAILED, FINALIZED, CONFIRMED) && !r.statusVerified) {
            r.copy(state = UNKNOWN, detail = "status antigo aguardando confirmação independente").also { journal.put(it) }
        } else r
        val primary = try { net.primary() } catch (_: RpcException) { return base }
        val primaryStatus = try { primary.getSignatureStatuses(listOf(base.signature), true).single() } catch (_: RpcException) { return base }
        // A single endpoint may lie about inclusion or failure. No status is trusted unless the configured
        // secondary is genesis-verified and returns the same slot, err and confirmation state.
        val secondary = net.secondaryOrNull() ?: return base
        val secondaryStatus = try { secondary.getSignatureStatuses(listOf(base.signature), true).single() } catch (_: RpcException) { return base }
        if (primaryStatus != secondaryStatus) return base
        if (primaryStatus != null) {
            val target = when {
                primaryStatus.err != null -> FAILED
                primaryStatus.confirmationStatus == "finalized" -> FINALIZED
                primaryStatus.confirmationStatus == "confirmed" -> CONFIRMED
                else -> PROCESSED
            }
            if (target == base.state) {
                if (base.statusVerified) return base
                return base.copy(statusVerified = true, detail = primaryStatus.err ?: base.detail, updatedAtMs = t).also { journal.put(it) }
            }
            val from = if (base.state == SIGNED) move(base.state, UNKNOWN) else base.state
            if (!TransactionStateMachine.canTransition(from, target)) return base
            return base.copy(state = move(from, target), statusVerified = true,
                detail = primaryStatus.err ?: base.detail, updatedAtMs = t).also { journal.put(it) }
        }
        val lvbh = base.lastValidBlockHeight ?: return base
        val height = try { primary.blockHeightForExpiry() } catch (_: RpcException) { return base }
        val tx = base.signedTxB64?.let { Base64.getDecoder().decode(it) }
        // V-06 LVBI: a stored validity window far beyond any real height (minted by a hostile or defective
        // getLatestBlockhash before the E-57 bound existed) carries no information — the height can never
        // pass it, so the record would retransmit forever with EXPIRED unreachable (permanent BUSY). For
        // such legacy records liveness is decided by the blockhash itself: relay while the primary still
        // accepts it, retire only through the blockhash-dead-everywhere evidence below.
        val lvbhImplausible = lvbh - height > LVBH_PLAUSIBILITY_WINDOW
        if (!lvbhImplausible) {
            if (TransactionStateMachine.mayRebroadcastSameBytes(base.state, height, lvbh)) {
                if (tx != null && base.broadcasts < MAX_REBROADCASTS && t - base.lastBroadcastMs >= 2_000) return broadcast(base, tx)
                return base
            }
            if (height <= lvbh) return base
        }
        // Both sources returned no inclusion. Expiry still requires both to report the blockhash dead (and,
        // when the stored height is usable, height past it on both); no single-source negative status can
        // authorize a replacement payment.
        val bh = tx?.let { b ->
            runCatching {
                if (b.isNotEmpty() && (b[0].toInt() and 0xff) == 0x81) {
                    V1MessageFee.blockhash(WireTransaction.splitV1(b).second)
                } else {
                    LegacyMessage.parse(WireTransaction.split(b).second).recentBlockhash
                }
            }.getOrNull()
        } ?: return base
        val primaryDead = try { !primary.isBlockhashValid(bh) } catch (_: RpcException) { return base }
        if (!primaryDead) {
            // RT-N05: cap rebroadcasts so a hostile primary lying isBlockhashValid=true cannot spin forever.
            if (base.broadcasts >= MAX_REBROADCASTS) {
                val secInfo = runCatching {
                    val secHeight = secondary.blockHeightForExpiry()
                    val secDead = !secondary.isBlockhashValid(bh)
                    secHeight to secDead
                }.getOrNull()
                if (secInfo != null && secInfo.second && secInfo.first > lvbh) {
                    val msg = "RPC primário divergente após expiração do blockhash"
                    if (base.detail != msg) {
                        return base.copy(detail = msg, updatedAtMs = t).also { journal.put(it) }
                    }
                }
                return base
            }
            // Implausible legacy window with a live blockhash: keep relaying the exact same signed bytes
            // (only the states the height-bounded path allows) until both endpoints call it dead.
            // (`tx` is provably non-null here: the blockhash extraction above returned early on null.)
            if (lvbhImplausible && base.state in setOf(SIGNED, SUBMITTED, UNKNOWN) &&
                t - base.lastBroadcastMs >= 2_000
            ) return broadcast(base, tx)
            return base
        }
        val secondaryHeight: Long
        val secondaryDead: Boolean
        try {
            secondaryHeight = secondary.blockHeightForExpiry()
            secondaryDead = !secondary.isBlockhashValid(bh)
        } catch (_: RpcException) { return base }
        val heightPastBoth = minOf(height, secondaryHeight) > lvbh
        if (heightPastBoth) {
            if (!secondaryDead) return base
        } else if (!lvbhImplausible || !secondaryDead) {
            return base
        }
        val ev = ExpiryEvidence(
            currentBlockHeight = minOf(height, secondaryHeight),
            lastValidBlockHeight = lvbh,
            historySearched = true,
            independentSourcesWithoutInclusion = 2,
            sourcesDiverged = false,
            blockhashInvalidEverywhere = !heightPastBoth,
        )
        val from = if (base.state == SIGNED) move(base.state, UNKNOWN) else base.state
        if (!ev.sufficient || !TransactionStateMachine.canTransition(from, EXPIRED)) {
            return if (from != base.state) base.copy(state = from, updatedAtMs = t).also { journal.put(it) } else base
        }
        return base.copy(state = TransactionStateMachine.transition(from, EXPIRED, ev), detail = "blockhash expirou sem inclusão", updatedAtMs = t).also { journal.put(it) }
    }

    fun records(wallet: SolanaPublicKey): List<TxRecord> =
        journal.all().filter { it.wallet == wallet.toBase58() && it.cluster == net.config.cluster }.sortedByDescending { it.createdAtMs }

    private fun move(from: TransactionState, to: TransactionState) = TransactionStateMachine.transition(from, to)
}

/** Same intent with the Mainnet compute budget attached (fixed [budget], or measured when null). */
fun TxIntent.withAutoBudget(budget: ComputeBudget? = this.budget) =
    TxIntent(kind, wallet, summary, counterparty, amountUnits, decimals, mint, instructions, context, autoBudget = true, budget = budget, feeCapLamports = feeCapLamports)

/** Same intent with a user fee ceiling (null keeps it uncapped). */
fun TxIntent.withCap(cap: Long?) =
    TxIntent(kind, wallet, summary, counterparty, amountUnits, decimals, mint, instructions, context, autoBudget, budget, feeCapLamports = cap)
