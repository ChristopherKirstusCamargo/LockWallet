package com.lockwallet.app

import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.ValidatorInfo

/**
 * Curated mainnet validators shown first on "Novo stake" (ADR 0022).
 *
 * The list is a fixed, reviewed constant — never fetched from a server. What IS live is each entry's
 * health, re-read from getVoteAccounts: an entry that is delinquent or missing from the vote list is
 * hidden, and one whose commission rose above its recorded baseline (+[JUMP_POINTS]) or above
 * [MAX_COMMISSION] is shown but cannot be picked. Native staking only — none of these is a pool.
 */
data class CuratedValidator(val name: String, val vote: String, val node: String, val baselineCommission: Int, val since: String)

enum class CuratedStatus { OK, CONCENTRATED, COMMISSION_UP, DELINQUENT, MISSING }

/**
 * [effectiveBps]: commission actually charged on inflation rewards, in basis points (worst of the two on-chain fields).
 * [creditRatio]: reward per staked lamport over the last completed epochs ÷ the network reference (0..1); null = unknown.
 * [returnIndex]: (1 − commission) × creditRatio — share of the maximum possible reward the delegator keeps; null = unknown.
 * All from getVoteAccounts only. MEV commission is not exposed by that RPC, so it is not included (never guessed).
 */
data class CuratedView(val entry: CuratedValidator, val live: ValidatorInfo?, val status: CuratedStatus,
                       val effectiveBps: Int? = null, val creditRatio: Double? = null, val returnIndex: Double? = null) {
    /** Can be picked from the curated block. CONCENTRATED stays pickable but is flagged. */
    val selectable get() = status == CuratedStatus.OK || status == CuratedStatus.CONCENTRATED
    val hidden get() = status == CuratedStatus.DELINQUENT || status == CuratedStatus.MISSING
}

object Curated {
    /** Absolute ceiling, in percent. Above it an entry is never offered as "recommended". */
    const val MAX_COMMISSION = 10
    /** Rise over the recorded baseline (percentage points) that counts as a "commission jump". */
    const val JUMP_POINTS = 2

    /**
     * Widely known operators, verified on-chain 2026-12-12 (epoch 1112) via getVoteAccounts (vote account, node identity,
     * commission, active and non-delinquent) and cross-checked against each node's on-chain validator-info name and
     * published website. Baselines are the commission observed then; "since" is the first epoch with stake.
     */
    val LIST = listOf(
        CuratedValidator("Helius", "he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk", "HEL1USMZKAL2odpNBj2oCjffnFGaYwmbGmyewGv1e2TU", 0, "since epoch 595"),
        CuratedValidator("Jupiter", "CatzoSMUkTRidT5DwBxAC2pEtnwMBTpkCepHkFgZDiqb", "JUPiTERkf97eKN222JwY7bkpWuJnwqKtT44fsbJfhkr", 5, "since epoch 590"),
        CuratedValidator("Jito", "J1to1yufRnoWn81KYg1XkTWzmKjnYSnmE2VY8DGUJ9Qv", "2X5yarNUWGyyiJDtRoPATvJYeNecvWG7zCkBrY2J1to1", 4, "since epoch 325"),
        CuratedValidator("Anza", "anza1Vgz2kcN9Qo6ECvf43v8RxBzQ7UpvxFoxJtLmGz", "anza1rXDVhy1NfVNtsbT3kSBh2jgB1BGZUKuUibSAJd", 0, "since epoch 776"),
        CuratedValidator("Solflare", "48Za4qpPrYz7v7aDhPhjHZwh7ahtWkye8vjqDYEUy9iV", "LwXL9d7Ug3fYPABPLGqw2irN2HJtKVXuVz4zi7DXxTs", 5, "since epoch 1070"),
        CuratedValidator("Laine", "GE6atKoWiQ2pt3zL7N13pjNHjdLVys8LinG8qeJLcAiL", "LA1NEzryoih6CQW3gwQqJQffK2mKgnXcjSQZSRpM3wc", 5, "since epoch 217"),
        CuratedValidator("Everstake", "9QU2QSxhb24FUX3Tu2FpczXjpK3VYrvRudywSZaM29mF", "EvnRmnMrd69kFdbLMxWkTn1icZ7DCceRhvmb2SJXqDo4", 7, "since epoch 84"),
        CuratedValidator("Nansen", "2NxEEbhqqj1Qptq5LXLbDTP5tLa9f7PqkU8zNgxbGU9P", "CoG8d9Fp2TFJRkAmrPMiPsGhQWHzdTTVoegEp9svRgmJ", 0, "since epoch 302"),
    )

    fun find(vote: String): CuratedValidator? = LIST.firstOrNull { it.vote == vote }

    /**
     * Network staking yield before commission, from live on-chain data only: the validator inflation rate
     * (getInflationRate) × total supply (getSupply) ÷ total active stake (getVoteAccounts). Excludes MEV and
     * compounding. Null when any input is missing or implausible — the UI then shows "—", never a made-up figure.
     */
    fun networkApy(validatorInflation: Double?, totalSupplyLamports: Long?, live: List<ValidatorInfo>): Double? {
        if (validatorInflation == null || totalSupplyLamports == null) return null
        if (!validatorInflation.isFinite() || validatorInflation <= 0.0 || validatorInflation > 0.2 || totalSupplyLamports <= 0L) return null
        val staked = live.sumOf { it.activatedStake.coerceAtLeast(0L).toDouble() }
        if (staked <= 0.0 || staked > totalSupplyLamports.toDouble()) return null
        val apy = validatorInflation * totalSupplyLamports.toDouble() / staked
        return apy.takeIf { it.isFinite() && it > 0.0 && it < 0.5 }
    }

    /** Estimated net APY for a delegator of [v]: network yield × the share kept after commission and performance. */
    fun apy(network: Double?, v: CuratedView): Double? {
        if (network == null) return null
        val keep = v.returnIndex ?: v.effectiveBps?.let { 1.0 - it / 10_000.0 } ?: v.live?.let { 1.0 - effectiveBps(it) / 10_000.0 } ?: return null
        return (network * keep.coerceIn(0.0, 1.0)).takeIf { it.isFinite() }
    }

    /** Estimated net APY for any validator from its on-chain commission only (advanced list). */
    fun apy(network: Double?, v: ValidatorInfo): Double? =
        network?.let { (it * (1.0 - effectiveBps(v) / 10_000.0).coerceIn(0.0, 1.0)).takeIf { a -> a.isFinite() } }

    /** Simple view: the best [n] pickable curated validators, highest estimated net yield first (ties: lower commission). */
    fun top(views: List<CuratedView>, network: Double?, n: Int = 5): List<CuratedView> =
        views.filter { it.selectable }
            .sortedWith(compareByDescending<CuratedView> { apy(network, it) ?: it.returnIndex ?: -1.0 }.thenBy { it.effectiveBps ?: Int.MAX_VALUE })
            .take(n)

    /** Smallest set of the largest validators that together hold more than 1/3 of active stake. */
    fun superminority(live: List<ValidatorInfo>): Set<SolanaPublicKey> {
        // Doubles, not Longs: a hostile RPC sending absurd stakes must not overflow into a wrong (or empty) answer.
        val active = live.filter { !it.delinquent && it.activatedStake > 0 }.sortedByDescending { it.activatedStake }
        val total = active.sumOf { it.activatedStake.toDouble() }
        if (total <= 0.0) return emptySet()
        val out = HashSet<SolanaPublicKey>(); var acc = 0.0
        for (v in active) { if (acc * 3 > total) break; out += v.vote; acc += v.activatedStake.toDouble() }
        return out
    }

    /** Completed epochs used for the performance measure (the newest epoch in the answer is still running). */
    const val PERF_EPOCHS = 3

    /**
     * Alpenglow activation on mainnet (epoch 1064, 2026-10-21). Since then the vote account's `epochCredits` counter
     * holds **reward lamports** (voter + leader share), which grow with stake — no longer vote credits. Epochs up to
     * and including the migration epoch are in other units (and carry a sentinel row) and are never used.
     */
    const val ALPENGLOW_EPOCH = 1064L

    /** Worst-case commission in bps from the two on-chain fields (percent and, on newer nodes, bps). */
    fun effectiveBps(v: ValidatorInfo): Int = maxOf(v.commission.coerceIn(0, 100) * 100, v.commissionBps?.coerceIn(0, 10_000) ?: 0)

    /**
     * Network reference reward rate per completed epoch: the **stake-weighted median** of (earned ÷ active stake)
     * across healthy validators. Weighting by stake means a hostile entry with tiny stake and a huge number cannot
     * move the bar; the median means half the network's stake earns at least this rate. Epochs with fewer than 3
     * samples are ignored. Active stake is today's value (rewards use the stake snapshot of the previous epoch — an
     * approximation that is equal for everybody).
     */
    fun referenceRates(live: List<ValidatorInfo>): Map<Long, Double> {
        val running = live.flatMap { v -> v.epochCredits.map { it.epoch } }.filter { it > ALPENGLOW_EPOCH }.maxOrNull() ?: return emptyMap()
        val byEpoch = HashMap<Long, MutableList<Pair<Double, Double>>>()
        for (v in live) if (!v.delinquent && v.activatedStake > 0) for (c in v.epochCredits)
            if (c.epoch < running && c.epoch >= running - PERF_EPOCHS && c.epoch > ALPENGLOW_EPOCH && c.earned > 0) {
                val stake = v.activatedStake.toDouble()
                byEpoch.getOrPut(c.epoch) { ArrayList() } += (c.earned.toDouble() / stake) to stake
            }
        return byEpoch.filterValues { it.size >= 3 }.mapValues { (_, l) ->
            val sorted = l.sortedBy { it.first }; val half = sorted.sumOf { it.second } / 2
            var acc = 0.0; var m = sorted.last().first
            for ((r, w) in sorted) { acc += w; if (acc >= half) { m = r; break } }
            m
        }.filterValues { it > 0.0 && it.isFinite() }
    }

    /**
     * Reward rate ÷ network reference over the reference epochs (missing epoch = nothing earned), capped at 100 %
     * (luck in the leader schedule is not skill). Inconsistent data ⇒ null (unknown, never an advantage).
     */
    fun creditRatio(v: ValidatorInfo, ref: Map<Long, Double>): Double? {
        if (ref.isEmpty() || v.epochCredits.isEmpty() || v.activatedStake <= 0) return null // field omitted ⇒ unknown
        val mine = HashMap<Long, Long>()
        for (c in v.epochCredits) {
            if (c.earned < 0 || c.credits < 0 || c.previous < 0) return null
            if (mine.put(c.epoch, c.earned) != null) return null // same epoch twice: contradictory
        }
        val stake = v.activatedStake.toDouble()
        var got = 0.0; var want = 0.0
        for ((e, r) in ref) { got += minOf((mine[e] ?: 0L).toDouble() / stake, r); want += r }
        return if (want > 0 && got.isFinite()) (got / want).coerceIn(0.0, 1.0) else null
    }

    fun status(e: CuratedValidator, v: ValidatorInfo?, superminority: Set<SolanaPublicKey>): CuratedStatus = when {
        v == null -> CuratedStatus.MISSING
        // Node identity must still match what was reviewed; a swapped identity is treated as unknown.
        v.node.toBase58() != e.node -> CuratedStatus.MISSING
        v.commission !in 0..100 -> CuratedStatus.MISSING // impossible value ⇒ untrusted answer
        v.delinquent -> CuratedStatus.DELINQUENT
        effectiveBps(v) > MAX_COMMISSION * 100 || effectiveBps(v) > (e.baselineCommission + JUMP_POINTS) * 100 -> CuratedStatus.COMMISSION_UP
        v.vote in superminority -> CuratedStatus.CONCENTRATED
        else -> CuratedStatus.OK
    }

    /** Safety tier: always decides first (return never lifts an unsafe validator above a safe one). */
    fun tier(st: CuratedStatus) = when (st) { CuratedStatus.OK -> 0; CuratedStatus.CONCENTRATED -> 1; CuratedStatus.COMMISSION_UP -> 2; else -> 3 }

    /**
     * Order: safety tier → known return before unknown → higher return index (rounded to 0,1 %, so noise is a tie) →
     * lower commission → better performance → fixed list order (deterministic). Pure: safe off the main thread.
     */
    val ORDER: Comparator<CuratedView> = compareBy<CuratedView> { tier(it.status) }
        .thenBy { if (it.returnIndex == null) 1 else 0 }
        .thenByDescending { it.returnIndex?.let { r -> Math.round(r * 1000) } ?: 0L }
        .thenBy { it.effectiveBps ?: Int.MAX_VALUE }
        .thenByDescending { it.creditRatio ?: -1.0 }
        .thenBy { LIST.indexOf(it.entry) }

    fun evaluate(live: List<ValidatorInfo>): List<CuratedView> {
        val groups = live.groupBy { it.vote.toBase58() }
        val sm = superminority(live)
        val ref = referenceRates(live)
        return LIST.map { e ->
            val seen = groups[e.vote].orEmpty()
            // The same vote account twice (e.g. once delinquent, once healthy) is a contradictory answer: fail closed.
            val v = seen.singleOrNull()
            val st = if (seen.size > 1) CuratedStatus.MISSING else status(e, v, sm)
            if (v == null || st == CuratedStatus.MISSING) CuratedView(e, null, st)
            else {
                val bps = effectiveBps(v); val cr = creditRatio(v, ref)
                CuratedView(e, v, st, bps, cr, cr?.let { (1.0 - bps / 10_000.0) * it })
            }
        }.sortedWith(ORDER)
    }
}
