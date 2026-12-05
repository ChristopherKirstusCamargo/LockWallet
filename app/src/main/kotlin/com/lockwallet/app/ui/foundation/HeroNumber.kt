package com.lockwallet.app.ui.foundation

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.Compact
import com.lockwallet.app.ui.I18n
import com.lockwallet.data.price.Fiat
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols

/**
 * A display amount split for typography: "R$" · "12.345" · ",67" · " bi". The text is always exactly
 * `prefix + whole + fraction + suffix` (nothing added or dropped), so accessibility and tests read the same string.
 */
data class HeroParts(val prefix: String, val whole: String, val fraction: String, val suffix: String) {
    val text: String get() = prefix + whole + fraction + suffix
}

object HeroFormat {
    private const val NBSP = '\u00A0'

    /** Fiat hero text: two decimals truncated, "< R$ 0,01" for dust, compact words from one million when enabled. */
    fun fiat(v: BigDecimal, f: Fiat, compact: Boolean = Compact.enabled): String {
        // Compact.exactFiat rounds half-even; the display rule is "truncate, never show more than is held".
        val shown = if (v.signum() != 0 && v.abs() < CENT) v else v.setScale(2, RoundingMode.DOWN)
        return Compact.fiat(shown, f, compact)
    }
    private val CENT = BigDecimal("0.01")

    /** SOL hero text from lamports (same rules, " SOL" suffix). */
    fun sol(lamports: Long, compact: Boolean = Compact.enabled): String = Compact.sol(lamports, compact)

    /** Decimal separator of the active language's number locale. */
    fun decimalSeparator(): Char = DecimalFormatSymbols.getInstance(I18n.lang.numberLocale).decimalSeparator

    /**
     * Splits any text produced by [Compact] into [HeroParts]. Strings without digits, or in scientific form
     * ("1,23 × 10^24"), are returned whole as [HeroParts.whole] so nothing is ever styled wrongly.
     */
    fun split(text: String): HeroParts {
        val first = text.indexOfFirst { it.isDigit() }
        if (first < 0 || text.contains('×')) return HeroParts("", text, "", "")
        val last = text.indexOfLast { it.isDigit() }
        val prefix = text.substring(0, first)
        val number = text.substring(first, last + 1)
        val suffix = text.substring(last + 1)
        val sep = decimalSeparator()
        val cut = number.lastIndexOf(sep)
        // A decimal part has 1..2 digits after the separator (display never shows more than two).
        return if (cut >= 0 && number.length - cut - 1 in 1..2 && number.substring(cut + 1).all { it.isDigit() }) {
            HeroParts(prefix, number.substring(0, cut), number.substring(cut), suffix)
        } else {
            HeroParts(prefix, number, "", suffix)
        }
    }

    /** Count of digits after the decimal separator in a display string (for invariants/tests). */
    fun shownDecimals(text: String): Int {
        val p = split(text)
        return if (p.fraction.isEmpty()) 0 else p.fraction.length - 1
    }

    /**
     * Typographic hierarchy inside ONE text node: currency and scale word at 0.58 em and dim, whole part at full
     * weight, decimals in the same size but dim (Phantom / Robinhood). One node = auto-size scales everything
     * together and a number can never break across lines or animate in pieces.
     */
    fun annotated(parts: HeroParts, strong: Color, dim: Color): AnnotatedString = buildAnnotatedString {
        if (parts.prefix.isNotEmpty()) {
            val p = parts.prefix.trimEnd(NBSP, ' ')
            val gap = parts.prefix.substring(p.length)
            val small = p != "<" && p.isNotEmpty() && !p.endsWith("<")
            withStyle(SpanStyle(color = dim, fontSize = if (small) 0.58.em else 1.em, fontWeight = FontWeight.SemiBold)) { append(p) }
            if (gap.isNotEmpty()) withStyle(SpanStyle(fontSize = 0.3.em)) { append(gap) }
        }
        withStyle(SpanStyle(color = strong)) { append(parts.whole) }
        if (parts.fraction.isNotEmpty()) withStyle(SpanStyle(color = dim)) { append(parts.fraction) }
        if (parts.suffix.isNotEmpty()) {
            val s = parts.suffix
            val core = s.trimStart(NBSP, ' ')
            val gap = s.substring(0, s.length - core.length)
            if (gap.isNotEmpty()) withStyle(SpanStyle(fontSize = 0.3.em)) { append(gap) }
            withStyle(SpanStyle(color = dim, fontSize = 0.58.em, fontWeight = FontWeight.SemiBold)) { append(core) }
        }
    }
}

/** Tabular, lining figures; line box trimmed to the glyphs so the number sits on a stable baseline. */
fun heroTextStyle(size: TextUnit, weight: FontWeight = FontWeight.Bold, color: Color = Color.Unspecified, align: TextAlign = TextAlign.Start) = TextStyle(
    color = color,
    fontSize = size,
    fontWeight = weight,
    letterSpacing = (-0.02).em,
    fontFeatureSettings = "tnum, lnum",
    textAlign = align,
    textDirection = TextDirection.Ltr, // numbers are always laid out left-to-right, also in Arabic / Urdu
    lineHeight = 1.12.em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

/**
 * The single place a big number is drawn — the canonical hero amount for the whole app (Home balance,
 * Stake, Token). One line, never wraps, never ellipsizes: it steps its size down (to [minSize]) until it
 * fits the width; below that the formatter already switched to compact words. Value changes animate as
 * one node with a 6 % drift ([com.lockwallet.app.ui.Motion.VALUE_DRIFT]); per-glyph rolling belongs to
 * inline [com.lockwallet.app.ui.AnimatedNumber] only.
 */
@Composable
fun HeroNumberText(
    text: String,
    strong: Color,
    dim: Color,
    modifier: Modifier = Modifier,
    maxSize: TextUnit = 40.sp,
    minSize: TextUnit = 18.sp,
    weight: FontWeight = FontWeight.Bold,
    align: TextAlign = TextAlign.Start,
) {
    val annotated = remember(text, strong, dim) { HeroFormat.annotated(HeroFormat.split(text), strong, dim) }
    // Digits are laid out LTR in every language, but the block still sits on the reading-start edge (right in RTL).
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val resolved = when (align) {
        TextAlign.Start -> if (rtl) TextAlign.Right else TextAlign.Left
        TextAlign.End -> if (rtl) TextAlign.Left else TextAlign.Right
        else -> align
    }
    BasicText(
        annotated,
        modifier.clearAndSetSemantics { this.text = AnnotatedString(text) },
        style = heroTextStyle(maxSize, weight, strong, resolved),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        autoSize = TextAutoSize.StepBased(minFontSize = minSize, maxFontSize = maxSize, stepSize = 1.sp),
    )
}
