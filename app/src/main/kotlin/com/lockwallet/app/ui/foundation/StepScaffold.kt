package com.lockwallet.app.ui.foundation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.CircleButton
import com.lockwallet.app.ui.ElasticScrollBox
import com.lockwallet.app.ui.Haptic
import com.lockwallet.app.ui.HelpIcon
import com.lockwallet.app.ui.HelpTopic
import com.lockwallet.app.ui.Ic
import com.lockwallet.app.ui.Icon
import com.lockwallet.app.ui.Motion
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.SecretChars
import com.lockwallet.app.ui.Space
import com.lockwallet.app.ui.WordSafeText
import com.lockwallet.app.ui.pressable
import com.lockwallet.app.ui.tr

/*
 * R4 step system (onboarding, Receive, Security Center): a slim top row (back · segmented progress · help), a large
 * left-aligned headline with a dim one-line lead, flat #0F0F11 groups with hairline rows, and one ink CTA pinned at
 * the bottom. Glass stays on floating chrome only (the round header buttons); everything else is flat.
 */

/** Large left-aligned headline + dim lead, X/Phantom style. Shrinks before it wraps a word. */
@Composable
fun StepHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxWidth < 340.dp || LocalDensity.current.fontScale > 1.3f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WordSafeText(
                title,
                TextStyle(color = C.text, fontSize = if (compact) 24.sp else 28.sp, fontWeight = FontWeight.Bold,
                    lineHeight = if (compact) 29.sp else 34.sp, letterSpacing = (-0.4).sp),
                Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrEmpty()) Text(subtitle, color = C.dim, fontSize = 15.sp, lineHeight = 21.sp)
        }
    }
}

/** Thin segmented progress (Phantom onboarding): filled segments up to [step], springing as the step changes. */
@Composable
fun StepBar(step: Int, total: Int, modifier: Modifier = Modifier) {
    Row(modifier.widthIn(max = 168.dp).fillMaxWidth().testTag("step-bar"), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(total) { i ->
            val fill by animateFloatAsState(if (i <= step) 1f else 0f, LwMotion.settle(), label = "seg")
            val track = C.surfaceHi; val ink = C.text
            Box(Modifier.weight(1f).height(3.dp).drawBehind {
                val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = r)
                if (fill > 0f) drawRoundRect(ink, size = Size(size.width * fill, size.height), cornerRadius = r)
            })
        }
    }
}

/**
 * Full-screen step layout. Same contract as Kit.Screen (system back follows [onBack], safe drawing insets, optional IME
 * padding, elastic scroll, pinned [bottom]), but with the progress in the top row and the headline in the content.
 */
@Composable
fun StepScaffold(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)?,
    step: Int? = null,
    total: Int = 4,
    help: HelpTopic? = null,
    imeAware: Boolean = false,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onBack != null) BackHandler { onBack() }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().safeDrawingPadding().then(if (imeAware) Modifier.imePadding() else Modifier)) {
        val lifted by animateFloatAsState(if (scroll.value > 4) 1f else 0f, Motion.fade(200), label = "lift")
        val hair = C.hairline
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .drawBehind { if (lifted > 0f) drawRect(hair, Offset(0f, size.height - 1.dp.toPx()), alpha = lifted) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) CircleButton(Ic.BACK, S.BACK, size = 40.dp, tag = "back", onClick = onBack) else Spacer(Modifier.size(40.dp))
            Box(Modifier.weight(1f).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                if (step != null) StepBar(step, total)
            }
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { if (help != null) HelpIcon(help, 22.dp) }
        }
        val g = Space.gutter()
        ElasticScrollBox(Modifier.fillMaxWidth().weight(1f)) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = g).verticalScroll(scroll).padding(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StepHeader(title, subtitle, Modifier.padding(bottom = 8.dp))
                content()
            }
        }
        if (bottom != null) Column(Modifier.fillMaxWidth().padding(horizontal = g, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = bottom)
    }
}

/** One flat group (#0F0F11, 22 dp corners) holding hairline-separated rows. */
@Composable
fun FlatGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(C.surface), content = content)

/** Hairline between rows of a [FlatGroup], inset to the text column. */
@Composable
fun RowHairline(inset: Dp = 76.dp) = Box(Modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(C.hairline))

/** Round icon bubble used by option and point rows; [ink] inverts it (selected state). */
@Composable
fun IconBubble(ic: Ic, size: Dp = 44.dp, ink: Boolean = false) {
    val bg by animateColorAsState(if (ink) C.text else C.surfaceHi, LwMotion.content(), label = "bub")
    val fg by animateColorAsState(if (ink) C.bg else C.text, LwMotion.content(), label = "bubfg")
    Box(Modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Icon(ic, fg, size * 0.48f)
    }
}

/** Radio dot: ink disc with a check when selected, a dim ring otherwise. */
@Composable
fun RadioDot(selected: Boolean) {
    val fill by animateFloatAsState(if (selected) 1f else 0f, LwMotion.chrome(), label = "radio")
    val ink = C.text; val ring = C.dim
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(22.dp)) {
            drawCircle(ring.copy(alpha = 1f - fill), style = Stroke(1.5.dp.toPx()))
            if (fill > 0f) drawCircle(ink, radius = size.minDimension / 2 * fill)
        }
        if (selected) Icon(Ic.CHECK, C.bg, 14.dp, Modifier.graphicsLayer { alpha = fill; scaleX = fill; scaleY = fill })
    }
}

/**
 * Selectable / navigable row inside a [FlatGroup]: icon bubble, title, dim subtitle, then help, and a radio
 * ([selected] != null) or a chevron. Words never split; the title shrinks first.
 */
@Composable
fun OptionRow(
    title: String,
    subtitle: String?,
    icon: Ic,
    selected: Boolean? = null,
    help: HelpTopic? = null,
    tag: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // Narrow phone at a big font: the bubble steps aside so the words keep their size.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val roomy = maxWidth / LocalDensity.current.fontScale >= 230.dp
    Row(
        Modifier.fillMaxWidth().pressable(enabled, Haptic.TICK) { onClick() }
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (roomy) { IconBubble(icon, ink = selected == true); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WordSafeText(title, TextStyle(color = if (enabled) C.text else C.dim, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp))
            if (!subtitle.isNullOrEmpty()) WordSafeText(subtitle, TextStyle(color = C.dim, fontSize = 14.sp, lineHeight = 19.sp))
        }
        if (help != null) { Spacer(Modifier.width(6.dp)); HelpIcon(help, 18.dp) }
        Spacer(Modifier.width(10.dp))
        if (selected != null) RadioDot(selected) else Icon(Ic.CHEVRON, C.dim, 16.dp)
    }
    }
}

/** Static info row inside a [FlatGroup] (icon bubble + text), for lists of facts such as the phrase warnings. */
@Composable
fun PointRow(icon: Ic, text: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val roomy = maxWidth / LocalDensity.current.fontScale >= 230.dp
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (roomy) { IconBubble(icon, 40.dp); Spacer(Modifier.width(16.dp)) }
            Text(text, color = C.text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * Monochrome emblem: concentric hairline rings around an ink disc. [live] adds one slow light sweep on the outer
 * ring (welcome only; reduced-motion users get the still version). The entrance is a one-shot settle.
 */
@Composable
fun Emblem(icon: Ic, side: Dp, modifier: Modifier = Modifier, live: Boolean = false, ink: Boolean = true) {
    val intro = remember { Animatable(if (Motion.enabled) 0f else 1f) }
    LaunchedEffect(Unit) { intro.animateTo(1f, LwMotion.settle()) }
    val sweep = if (live && Motion.enabled) {
        val t = rememberInfiniteTransition(label = "emblem")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(9_000, easing = LinearEasing)), label = "sweep").value
    } else -1f
    val ring = C.text; val bg = C.bg
    Box(modifier.size(side), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(side).graphicsLayer { alpha = intro.value }) {
            val c = Offset(size.width / 2, size.height / 2)
            val radii = floatArrayOf(0.30f, 0.40f, 0.495f)
            radii.forEachIndexed { i, f ->
                val r = size.minDimension * f * (0.92f + 0.08f * intro.value)
                drawCircle(ring.copy(alpha = 0.16f - i * 0.045f), r, c, style = Stroke(1.dp.toPx()))
            }
            if (sweep >= 0f) {
                val r = size.minDimension * radii.last()
                drawArc(
                    androidx.compose.ui.graphics.Brush.sweepGradient(
                        0f to Color.Transparent, 0.10f to ring.copy(alpha = 0.28f), 0.11f to Color.Transparent, center = c,
                    ),
                    startAngle = sweep, sweepAngle = 360f, useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2, r * 2), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        val disc = side * 0.40f
        Box(
            Modifier.size(disc).graphicsLayer { val s = 0.9f + 0.1f * intro.value; scaleX = s; scaleY = s; alpha = intro.value; shape = CircleShape; clip = true }
                .background(if (ink) ring else C.surfaceHi)
                .then(if (ink) Modifier else Modifier.border(1.dp, C.hairline, CircleShape)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, if (ink) bg else ring, disc * 0.44f) }
    }
}

/**
 * Recovery-phrase grid. While hidden it renders NO words at all (fixed-width placeholders, so not even word lengths
 * show — blur alone is not a guarantee on every renderer); a tap reveals. Words stay CharArrays drawn by SecretChars;
 * the owner wipes them. Two columns when each cell gets ≥ 132 dp × font scale, otherwise one.
 */
@Composable
fun PhraseGrid(words: List<CharArray>, tag: String = "word-grid",
               /** M-31: reported once the user actually reveals the words (lets the caller require a reveal before the quiz). */
               onRevealed: (() -> Unit)? = null) {
    var revealed by remember { mutableStateOf(false) }
    val fontScale = LocalDensity.current.fontScale
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag)) {
                val cols = if ((maxWidth - 8.dp) / 2 >= 132.dp * fontScale) 2 else 1
                val rows = (words.size + cols - 1) / cols
                // Hidden: one calm solid panel the size of the grid; no fake cells, no text, no word lengths.
                if (!revealed) Box(Modifier.fillMaxWidth().height((48.dp * rows + 8.dp * (rows - 1)).coerceIn(232.dp, 320.dp)).clip(RoundedCornerShape(16.dp)).background(C.surface))
                else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (r in 0 until rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (col in 0 until cols) {
                            val i = col * rows + r
                            Row(
                                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                                    .background(C.surface).padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (i < words.size) {
                                    // Hidden: no text at all under the reveal veil (numbers come back with the words).
                                    if (revealed) Text("${i + 1}", color = C.dim, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.End,
                                        modifier = Modifier.width(22.dp * fontScale.coerceAtMost(1.6f)))
                                    else Box(Modifier.width(22.dp * fontScale.coerceAtMost(1.6f)), contentAlignment = Alignment.CenterEnd) {
                                        Box(Modifier.size(6.dp).clip(CircleShape).background(C.surfaceHi))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    if (revealed) SecretChars(words[i], Modifier.weight(1f).testTag("word-${i + 1}"))
                                    else Box(Modifier.weight(1f)) {
                                        Box(Modifier.fillMaxWidth(0.62f).height(8.dp).clip(CircleShape).background(C.surfaceHi))
                                    }
                                }
                            }
                        }
                    }
                }
                if (!revealed) Column(
                    Modifier.matchParentSize().clip(RoundedCornerShape(16.dp))
                        .pressable { revealed = true; onRevealed?.invoke() }.testTag("reveal-words").padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(52.dp).clip(CircleShape).background(C.text), contentAlignment = Alignment.Center) {
                        Icon(Ic.EYE, C.bg, 24.dp)
                    }
                    Spacer(Modifier.height(12.dp))
                    WordSafeText(S.TAP_TO_REVEAL, TextStyle(color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
                    Spacer(Modifier.height(4.dp))
                    WordSafeText(S.TAP_TO_REVEAL_SUB, TextStyle(color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center))
                }
            }
            if (revealed) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Row(
                    Modifier.clip(CircleShape).pressable(haptic = Haptic.TICK) { revealed = false }
                        .testTag("hide-words").padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.EYE_OFF, C.dim, 16.dp); Spacer(Modifier.width(6.dp))
                    Text(tr("Hide", "隐藏", "छिपाएँ", "Ocultar", "إخفاء", "Masquer", "লুকান", "Ocultar", "Sembunyikan", "چھپائیں"), color = C.dim, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
