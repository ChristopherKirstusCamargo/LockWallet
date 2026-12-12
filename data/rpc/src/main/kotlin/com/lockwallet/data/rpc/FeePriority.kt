package com.lockwallet.data.rpc

import com.lockwallet.core.solana.tx.FeeMath

/**
 * How much the user is willing to pay in network fees on traditional transactions.
 *
 * Solana charges a protocol base fee of 5,000 lamports per signature plus an optional priority fee of
 * ceil(compute-unit limit × micro-lamports per unit / 10^6). [MINIMUM] attaches a zero unit price, so the
 * transaction pays only the base fee. [STANDARD] and [FAST] read the network's recent prioritization fees.
 */
enum class FeeTier { MINIMUM, STANDARD, FAST }

/** User fee choice: a [tier] and an optional hard ceiling on the total network fee in lamports. */
data class FeePreference(val tier: FeeTier = FeeTier.STANDARD, val maxTotalLamports: Long? = null) {
    init { require(maxTotalLamports == null || maxTotalLamports in MIN_CAP_LAMPORTS..MAX_TOTAL_LAMPORTS) }

    companion object {
        /** Real minimum a single-signature transaction can cost: the protocol base fee. */
        const val MIN_TOTAL_LAMPORTS = FeeMath.LAMPORTS_PER_SIGNATURE
        /**
         * Lowest ceiling the user may type. A ceiling below [MIN_TOTAL_LAMPORTS] is allowed on purpose (the user decides);
         * since no transaction can pay less than the base fee, every transaction is then refused before signing
         * (FEE_OVER_CAP), so nothing is ever sent or charged. The app warns about it when such a ceiling is entered.
         */
        const val MIN_CAP_LAMPORTS = 1L
        /** Highest ceiling the user may type (0.001 SOL priority + base fee), matching [TxCoordinator.MAX_OWN_PRIORITY]. */
        const val MAX_TOTAL_LAMPORTS = TxCoordinator.MAX_OWN_PRIORITY + FeeMath.LAMPORTS_PER_SIGNATURE
        val DEFAULT = FeePreference()

        /** Parses a user ceiling; null for blank, invalid, zero or above [MAX_TOTAL_LAMPORTS]. */
        fun parseCap(text: String): Long? {
            val t = text.trim().replace(".", "").replace(",", "").replace(" ", "")
            if (t.isEmpty() || t.length > 12 || !t.all { it in '0'..'9' }) return null
            return t.toLong().takeIf { it in MIN_CAP_LAMPORTS..MAX_TOTAL_LAMPORTS }
        }
    }
}

/** Pure fee policy, shared by the coordinator and tests. No I/O. */
object FeePolicy {
    /** Fallback unit price for [FeeTier.FAST] when the fee market reports nothing. */
    const val FAST_FLOOR = TxCoordinator.PRICE_FLOOR

    /** Unit price (micro-lamports/CU) for [tier] from recent per-slot prioritization fees. */
    fun unitPrice(tier: FeeTier, recentFees: List<Long>): Long {
        val nz = recentFees.filter { it > 0 }.sorted()
        fun pct(p: Int) = if (nz.isEmpty()) 0L else nz[minOf(nz.size * p / 100, nz.size - 1)]
        return when (tier) {
            FeeTier.MINIMUM -> 0L
            FeeTier.STANDARD -> pct(50).coerceIn(0L, TxCoordinator.PRICE_CAP)
            FeeTier.FAST -> pct(75).coerceIn(FAST_FLOOR, TxCoordinator.PRICE_CAP)
        }
    }

    /** Highest unit price whose total fee (base + priority) stays within [maxTotal] and [maxPriority]. */
    fun maxPriceFor(unitLimit: Long, maxTotal: Long?, maxPriority: Long = TxCoordinator.MAX_OWN_PRIORITY): Long {
        require(unitLimit in 1..FeeMath.MAX_UNITS)
        val prio = minOf(maxPriority, (maxTotal ?: Long.MAX_VALUE) - FeeMath.LAMPORTS_PER_SIGNATURE).coerceAtLeast(0L)
        // FeeMath.priority rounds up, so floor(prio × 10^6 / limit) never exceeds the ceiling.
        return java.math.BigInteger.valueOf(prio).multiply(java.math.BigInteger.valueOf(1_000_000L))
            .divide(java.math.BigInteger.valueOf(unitLimit)).min(java.math.BigInteger.valueOf(Long.MAX_VALUE)).toLong()
    }

    fun budget(unitLimit: Long, recentFees: List<Long>, pref: FeePreference): ComputeBudget =
        ComputeBudget(unitLimit, minOf(unitPrice(pref.tier, recentFees), maxPriceFor(unitLimit, pref.maxTotalLamports)))

    /** Compute-unit limit from a measured consumption: +10 % and +300 CU headroom, never below the measurement. */
    fun tightLimit(consumed: Long?): Long {
        val u = consumed ?: TxCoordinator.DEFAULT_UNITS
        return (u + u / 10 + 300).coerceIn(TxCoordinator.SOL_TRANSFER_UNITS, FeeMath.MAX_UNITS)
    }
}
