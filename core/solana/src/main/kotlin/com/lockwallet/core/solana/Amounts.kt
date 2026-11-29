package com.lockwallet.core.solana

import java.math.BigDecimal
import java.math.BigInteger

/** Integer base units ↔ decimal text. Decimals are presentation only (spec §14.1); no binary floating point. */
object Amounts {
    const val LAMPORTS_PER_SOL = 1_000_000_000L

    fun format(units: Long, decimals: Int): String = BigDecimal(BigInteger.valueOf(units), decimals).stripTrailingZeros().let {
        if (it.signum() == 0) "0" else it.toPlainString()
    }
    fun sol(lamports: Long): String = format(lamports, 9)
    fun toDecimal(units: Long, decimals: Int): BigDecimal = BigDecimal(BigInteger.valueOf(units), decimals)

    /** Parses "1", "1.5", "1,5", "0.000000001". Rejects signs, exponents, grouping, too many decimals, overflow, zero. */
    fun parse(text: String, decimals: Int): Long? {
        val t = text.trim().replace(',', '.')
        if (t.isEmpty() || t.length > 40 || !t.all { it.isDigit() && it < '\u0080' || it == '.' } || t.count { it == '.' } > 1) return null
        if (t == "." || t.startsWith(".") && t.length == 1) return null
        val parts = t.split('.')
        val frac = parts.getOrElse(1) { "" }
        if (frac.length > decimals) return null
        val v = try { BigDecimal(if (parts[0].isEmpty()) "0$t" else t).movePointRight(decimals).toBigIntegerExact() } catch (_: ArithmeticException) { return null } catch (_: NumberFormatException) { return null }
        if (v.signum() <= 0 || v.bitLength() > 63) return null
        return v.toLong()
    }

    /**
     * Exact integer floor(total * pct / 100) using arbitrary-precision arithmetic:
     * no double truncation (e.g. 75% of 7 = 5, not 3) and no 64-bit multiplication overflow.
     */
    fun percentFloor(total: Long, pct: Int): Long {
        require(total >= 0L && pct in 0..100)
        if (total == 0L || pct == 0) return 0L
        if (pct == 100) return total
        return BigInteger.valueOf(total)
            .multiply(BigInteger.valueOf(pct.toLong()))
            .divide(BigInteger.valueOf(100L))
            .longValueExact()
    }
}

/**
 * Canonical validator and parser for Solana Privacy Rings `ShieldedAddress` (`spr-keypair` 0.10.0, rev 42de575):
 * `signing_pk (1B curve tag + 32B) || nullifier_pk (32B) || viewing_x25519_pk (32B)` = 97 bytes in Base58.
 *
 * Security invariant (LW-RT-04): the embedded 32-byte Solana `signing_pk` does NOT uniquely identify a shielded
 * recipient; UTXO ownership (`owner_hash`) binds `(signing_pk, nullifier_pk)` and note encryption binds `viewing_pk`.
 * Authorization policies must therefore key on the full canonical 97-byte [canonicalBase58].
 */
data class ParsedShieldedAddress(
    val canonicalBase58: String,
    val curveTag: Int,
    val embeddedSolanaAddress: SolanaPublicKey,
    val nullifierPubkeyHex: String,
    val viewingPubkeyHex: String,
) {
    companion object {
        const val BYTE_LENGTH = 97

        fun parseOrNull(raw: String): ParsedShieldedAddress? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > 180) return null
            val bytes = try { Base58.decode(trimmed) } catch (_: IllegalArgumentException) { return null }
            if (bytes.size != BYTE_LENGTH) return null
            val tag = bytes[0].toInt() and 0xff
            // spr_keypair::pubkey::Curve: 0 = Ed25519, 1 = Pda; any other tag is rejected by ShieldedAddress::from_bytes.
            if (tag != 0 && tag != 1) return null
            val canonical = Base58.encode(bytes)
            if (canonical != trimmed) return null
            val embedded = SolanaPublicKey.of(bytes.copyOfRange(1, 33))
            val nullifierHex = bytes.copyOfRange(33, 65).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val viewingHex = bytes.copyOfRange(65, 97).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return ParsedShieldedAddress(canonical, tag, embedded, nullifierHex, viewingHex)
        }
    }
}
