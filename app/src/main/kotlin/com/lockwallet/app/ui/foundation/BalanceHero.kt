package com.lockwallet.app.ui.foundation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.text
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.Haptic
import com.lockwallet.app.ui.LocalHaptics
import com.lockwallet.app.ui.Skeleton
import com.lockwallet.app.ui.pressable
import com.lockwallet.app.ui.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.math.BigDecimal
import java.math.RoundingMode

enum class HeroUnit { FIAT, SOL }

/** What the big number shows. */
@Immutable
sealed interface HeroValue {
    data object Loading : HeroValue
    data object Hidden : HeroValue
    /** [text] comes from [HeroFormat] (2 decimals truncated, compact words); [exact] is the full value. */
    data class Shown(val text: String, val exact: String? = null) : HeroValue
    data object Unavailable : HeroValue
}

/** 24 h change. [ratio] 0.0231 = +2,31 %; [absolute] already formatted ("+R$ 278,10"), optional. */
@Immutable
data class HeroChange(val ratio: BigDecimal, val absolute: String? = null)

@Immutable
data class BalanceHeroState(
    val value: HeroValue,
    val unit: HeroUnit = HeroUnit.FIAT,
    /** "BRL", "USD"…; null = no quote, so the unit switch is not offered. */
    val fiatCode: String? = null,
    /** Line under the number: the other unit ("≈ 28,30 SOL") or a status ("Cotação desligada"). */
    val secondary: String? = null,
    val change: HeroChange? = null,
    val stale: Boolean = false,
) {
    val canToggle: Boolean get() = fiatCode != null && value is HeroValue.Shown
}

/** Copy used by the hero, in the active language. Pass your own to override. */
@Immutable
data class HeroLabels(
    val caption: String,
    val hidden: String,
    val revealHint: String,
    val balancePrefix: String,
    val unavailable: String,
    val hide: String,
    val show: String,
    val period: String,
    val staleQuote: String,
    val viewIn: (String) -> String,
) {
    companion object {
        fun current() = HeroLabels(
            caption = tr("Total balance", "总余额", "कुल शेष", "Saldo total", "الرصيد الإجمالي", "Solde total", "মোট ব্যালেন্স", "Saldo total", "Saldo total", "کل بیلنس"),
            hidden = tr("Hidden balance", "余额已隐藏", "बैलेंस छिपा हुआ", "Saldo oculto", "الرصيد مخفي", "Solde masqué", "ব্যালেন্স লুকানো", "Saldo oculto", "Saldo disembunyikan", "بیلنس پوشیدہ"),
            revealHint = tr("Double-tap to reveal", "双击显示余额", "दिखाने के लिए दो बार टैप करें", "Toca dos veces para mostrar", "انقر مرتين للإظهار", "Touchez deux fois pour afficher", "দেখতে দুবার ট্যাপ করুন", "Toque duas vezes para mostrar", "Ketuk dua kali untuk menampilkan", "دکھانے کے لیے ڈبل ٹیپ کریں"),
            balancePrefix = tr("Balance: ", "余额：", "शेष: ", "Saldo: ", "الرصيد: ", "Solde : ", "ব্যালেন্স: ", "Saldo: ", "Saldo: ", "بیلنس: "),
            unavailable = tr("unavailable", "不可用", "अनुपलब्ध", "no disponible", "غير متاح", "indisponible", "অনুপলব্ধ", "indisponível", "tidak tersedia", "غیر دستیاب"),
            hide = tr("Hide balance", "隐藏余额", "बैलेंस छिपाएँ", "Ocultar saldo", "إخفاء الرصيد", "Masquer le solde", "ব্যালেন্স লুকান", "Ocultar saldo", "Sembunyikan saldo", "بیلنس چھپائیں"),
            show = tr("Show balance", "显示余额", "बैलेंस दिखाएँ", "Mostrar saldo", "إظهار الرصيد", "Afficher le solde", "ব্যালেন্স দেখান", "Mostrar saldo", "Tampilkan saldo", "بیلنس دکھائیں"),
            period = "24 h",
            staleQuote = tr("Stale quote", "行情未更新", "पुराना भाव", "Cotización atrasada", "سعر قديم", "Cours ancien", "পুরনো দর", "Cotação desatualizada", "Harga belum diperbarui", "پرانی قیمت"),
            viewIn = { code -> tr("View in $code", "按 $code 查看", "$code में देखें", "Ver en $code", "عرض بـ $code", "Voir en $code", "$code-এ দেখুন", "Ver em $code", "Lihat dalam $code", "$code میں دیکھیں") },
        )
    }
}

/** How the hero is anchored to the page. */
enum class HeroContainer {
    /** Flat on the canvas, closed by a hairline baseline (X / Phantom 2025). */
    Baseline,
    /** Inside a soft glass card (for screens where the hero floats over a banner). */
    Card,
}

object HeroMetrics {
    val NumberMax: TextUnit = 40.sp
    /** Small enough that even uncompacted 25-digit amounts fit 320 dp at 200 % font. */
    val NumberMin: TextUnit = 9.sp
    val Caption: TextUnit = 13.sp
    val Meta: TextUnit = 14.sp
    val Gutter: Dp = 20.dp
}

/** "+2,31%" / "−0,40%" / "0,00%" in the active language (2 decimals, half-even, true minus sign). */
fun heroPercent(ratio: BigDecimal): String {
    val pct = ratio.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_EVEN)
    val sep = HeroFormat.decimalSeparator()
    val num = pct.abs().toPlainString().replace('.', sep)
    return (if (pct.signum() > 0) "+" else if (pct.signum() < 0) "−" else "") + num + "%"
}

/**
 * Anchored balance hero: caption + unit switch → the number on a fixed-height line → change and secondary line,
 * closed by a baseline (or a card). The number line keeps its height in every state (loading, hidden, value,
 * unavailable), so nothing below it ever jumps, and the number itself never wraps, never ellipsizes and
 * shrinks only as much as the width demands.
 *
 * Gestures (unchanged from the current app): tap = switch fiat/SOL, double tap = hide/show, long press = exact value
 * for 4 s. Every gesture has an accessibility action.
 */
@Composable
fun BalanceHero(
    state: BalanceHeroState,
    onToggleUnit: () -> Unit,
    onToggleHidden: () -> Unit,
    modifier: Modifier = Modifier,
    labels: HeroLabels = HeroLabels.current(),
    container: HeroContainer = HeroContainer.Baseline,
    onChangeInfo: (() -> Unit)? = null,
) {
    val haptic = LocalHaptics.current
    val hidden = state.value is HeroValue.Hidden
    val shown = state.value as? HeroValue.Shown
    val exactNow by rememberUpdatedState(shown?.exact)
    val canToggleNow by rememberUpdatedState(state.canToggle)
    val hiddenNow by rememberUpdatedState(hidden)
    val toggleUnit by rememberUpdatedState(onToggleUnit)
    val toggleHidden by rememberUpdatedState(onToggleHidden)
    var showExact by remember { mutableStateOf(false) }
    LaunchedEffect(showExact) { if (showExact) { delay(4_000); showExact = false } }

    val box = when (container) {
        HeroContainer.Baseline -> Modifier
        HeroContainer.Card -> Modifier.clip(RoundedCornerShape(24.dp)).background(C.glass).border(1.dp, C.glassBorder, RoundedCornerShape(24.dp)).padding(18.dp)
    }
    Column(modifier.fillMaxWidth().then(box).testTag("balance-hero")) {
        // 1 · caption + unit switch
        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(labels.caption, color = C.dim, fontSize = HeroMetrics.Caption, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("hero-caption"))
            if (state.canToggle && state.fiatCode != null) {
                Spacer(Modifier.width(8.dp))
                UnitSwitch(state.fiatCode, state.unit, onSelect = { u -> if (u != state.unit) { haptic(Haptic.TICK); onToggleUnit() } })
            }
        }
        Spacer(Modifier.height(6.dp))

        // 2 · the number, on a reserved line
        val density = LocalDensity.current
        val lineH = with(density) { (HeroMetrics.NumberMax.toPx() * 1.16f).toDp() }
        Box(
            Modifier.fillMaxWidth().height(lineH).clip(RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    var lastUp = 0L
                    var lastToggledUnit = false
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var longPressed = false
                        val up = try {
                            withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                        } catch (_: PointerEventTimeoutCancellationException) { longPressed = true; null }
                        if (longPressed) {
                            if (!hiddenNow && exactNow != null) { haptic(Haptic.PRESS); showExact = true }
                            waitForUpOrCancellation()?.consume(); lastUp = 0L
                            return@awaitEachGesture
                        }
                        if (up == null) return@awaitEachGesture
                        up.consume()
                        val t = up.uptimeMillis
                        if (lastUp != 0L && t - lastUp <= viewConfiguration.doubleTapTimeoutMillis) {
                            if (lastToggledUnit) toggleUnit() // undo the first tap's unit switch
                            haptic(Haptic.CONFIRM); toggleHidden()
                            lastUp = 0L; lastToggledUnit = false
                        } else {
                            lastToggledUnit = canToggleNow && !hiddenNow
                            if (lastToggledUnit) { haptic(Haptic.TICK); toggleUnit() }
                            lastUp = t
                        }
                    }
                }
                .semantics {
                    // M-44: the accessible description must never reveal more than the visible
                    // display. The exact value is only shown on long-press (and then only as
                    // visible text in the secondary line); exposing it here would hand the exact
                    // balance to any accessibility service on API < 34, where
                    // setAccessibilityDataSensitive(YES) does not exist yet.
                    contentDescription = when (val v = state.value) {
                        HeroValue.Hidden -> labels.hidden
                        is HeroValue.Shown -> labels.balancePrefix + v.text
                        else -> labels.balancePrefix + labels.unavailable
                    }
                    customActions = buildList {
                        if (state.canToggle) {
                            val other = if (state.unit == HeroUnit.FIAT) "SOL" else state.fiatCode!!
                            add(CustomAccessibilityAction(labels.viewIn(other)) { onToggleUnit(); true })
                        }
                        add(CustomAccessibilityAction(if (hidden) labels.show else labels.hide) { onToggleHidden(); true })
                    }
                }
                .testTag("price"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val mode = when (state.value) {
                HeroValue.Loading -> 0; HeroValue.Hidden -> 1; is HeroValue.Shown -> 2; HeroValue.Unavailable -> 3
            }
            AnimatedContent(mode, transitionSpec = { LwMotion.mode() }, contentAlignment = Alignment.CenterStart, label = "heroMode") { m ->
                when (m) {
                    0 -> Skeleton(Modifier.fillMaxWidth(0.62f).height(lineH * 0.78f), RoundedCornerShape(12.dp))
                    1 -> {
                        // Masked balance keeps the weight of a real number: six solid discs sized to the digit x-height,
                        // not a row of tiny text bullets that collapses the hierarchy.
                        val dot = lineH * 0.26f
                        Row(Modifier.semantics { text = androidx.compose.ui.text.AnnotatedString("••••••") }.testTag("hero-masked"),
                            horizontalArrangement = Arrangement.spacedBy(dot * 0.55f), verticalAlignment = Alignment.CenterVertically) {
                            repeat(6) { Box(Modifier.size(dot).clip(CircleShape).background(C.text)) }
                        }
                    }
                    2 -> {
                        val text = (state.value as? HeroValue.Shown)?.text ?: "—"
                        AnimatedContent(text, transitionSpec = { LwMotion.value(numericUp(initialState, targetState)) },
                            contentAlignment = Alignment.CenterStart, label = "heroValue") { t ->
                            HeroNumberText(t, C.text, C.dim, Modifier.fillMaxWidth().testTag("hero-number"),
                                maxSize = HeroMetrics.NumberMax, minSize = HeroMetrics.NumberMin)
                        }
                    }
                    else -> HeroNumberText("—", C.text, C.dim, maxSize = HeroMetrics.NumberMax, minSize = HeroMetrics.NumberMin)
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // 3 · change + secondary line (wraps as a unit on narrow phones / huge fonts; never cuts a number)
        val secondary = when {
            hidden -> labels.revealHint
            showExact && shown?.exact != null -> shown.exact
            else -> state.secondary
        }
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (!hidden && state.change != null) ChangePill(state.change, labels.period, onChangeInfo)
            if (secondary != null) {
                // A billion-sized amount is one long token: it steps down to fit instead of breaking mid-number.
                com.lockwallet.app.ui.WordSafeText(secondary,
                    heroTextStyle(HeroMetrics.Meta, FontWeight.Medium, C.dim).copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                    Modifier.testTag("sol-line"))
            }
            if (state.stale && !hidden && shown != null) {
                Text(labels.staleQuote, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(CircleShape).border(1.dp, C.glassBorder, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp).testTag("hero-stale"))
            }
        }
        if (container == HeroContainer.Baseline) {
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.glassBorder).testTag("hero-baseline"))
        }
    }
}

/** Fiat | SOL segmented chip (Phantom style): selected = filled light chip, the other = dim text. */
@Composable
private fun UnitSwitch(fiatCode: String, unit: HeroUnit, onSelect: (HeroUnit) -> Unit) {
    Row(Modifier.clip(CircleShape).background(C.glass).border(1.dp, C.glassBorder, CircleShape).padding(2.dp).testTag("hero-unit"),
        verticalAlignment = Alignment.CenterVertically) {
        for ((u, label) in listOf(HeroUnit.FIAT to fiatCode, HeroUnit.SOL to "SOL")) {
            val sel = u == unit
            val bg by animateColorAsState(if (sel) C.text else Color.Transparent, LwMotion.fadeIn(LwMotion.SHORT), label = "unitBg")
            val fg by animateColorAsState(if (sel) C.bg else C.dim, LwMotion.fadeIn(LwMotion.SHORT), label = "unitFg")
            Text(label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                modifier = Modifier.clip(CircleShape).background(bg)
                    .semantics { role = Role.Tab; selected = sel }
                    .pressable(haptic = null) { onSelect(u) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("hero-unit-${u.name.lowercase()}"))
        }
    }
}

@Composable
private fun ChangePill(change: HeroChange, period: String, onClick: (() -> Unit)?) {
    val zero = change.ratio.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_EVEN).signum() == 0
    val up = change.ratio.signum() > 0
    val col by animateColorAsState(if (zero) C.dim else if (up) C.up else C.down, LwMotion.fadeIn(LwMotion.SHORT), label = "chg")
    val text = buildString {
        append(heroPercent(change.ratio))
        change.absolute?.let { append(" · ").append(it) }
    }
    Row(Modifier.clip(CircleShape)
        .then(if (onClick != null) Modifier.pressable(haptic = Haptic.TICK) { onClick() } else Modifier)
        .padding(vertical = 2.dp).testTag("price-24h"),
        verticalAlignment = Alignment.CenterVertically) {
        if (!zero) {
            Canvas(Modifier.size(8.dp)) {
                val p = Path().apply {
                    if (up) { moveTo(size.width / 2, 0f); lineTo(size.width, size.height); lineTo(0f, size.height) }
                    else { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height) }
                    close()
                }
                drawPath(p, col)
            }
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = col, style = heroTextStyle(HeroMetrics.Meta, FontWeight.SemiBold), maxLines = 1, softWrap = false)
        Spacer(Modifier.width(6.dp))
        Text(period, color = C.dim, style = heroTextStyle(12.sp, FontWeight.Medium), maxLines = 1, softWrap = false)
    }
}

/** Direction of a value change for the drift animation (compares the digits only). */
internal fun numericUp(from: String, to: String): Boolean {
    fun num(s: String): BigDecimal? {
        val sep = HeroFormat.decimalSeparator()
        val digits = s.filter { it.isDigit() || it == sep }.replace(sep, '.')
        return digits.trim('.').takeIf { it.isNotEmpty() && it.count { c -> c == '.' } <= 1 }?.toBigDecimalOrNull()
    }
    val a = num(from); val b = num(to)
    return if (a == null || b == null) true else b >= a
}
