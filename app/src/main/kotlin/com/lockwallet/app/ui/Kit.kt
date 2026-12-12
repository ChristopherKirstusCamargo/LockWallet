package com.lockwallet.app.ui

import com.lockwallet.app.ui.foundation.shake
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedContent
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ======================================================================= bottom sheets (in-window, never a Dialog)

/**
 * Bottom sheets are drawn inside the activity window on purpose: a Dialog/Popup is a separate window that would not
 * inherit FLAG_SECURE nor filterTouchesWhenObscured. One sheet at a time.
 */
class Sheets {
    var content by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null)
        private set
    fun show(c: @Composable ColumnScope.() -> Unit) { content = c }
    fun dismiss() { content = null }
}

val LocalSheets = staticCompositionLocalOf { Sheets() }

@Composable
fun SheetHost(sheets: Sheets) {
    val open = sheets.content != null
    var last by remember { mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null) }
    if (sheets.content != null) last = sheets.content
    val h = LocalHaptics.current
    LaunchedEffect(open) { if (open) h(Haptic.SOFT) }
    // Without RenderEffect the backdrop is not blurred, so the scrim gets denser to keep the sheet legible.
    val scrimAlpha = if (Fx.blurSupported) 1f else 1.35f
    val scrim by animateFloatAsState(if (open) 1f else 0f, if (open) Motion.fadeIn(Motion.MEDIUM) else Motion.fadeOut(Motion.SHORT), label = "scrim")
    if (scrim > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = (scrim * scrimAlpha).coerceAtMost(1f) }.background(C.scrim)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { sheets.dismiss() })
    if (open) BackHandler { sheets.dismiss() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(open, enter = com.lockwallet.app.ui.foundation.LwMotion.sheetEnter(), exit = com.lockwallet.app.ui.foundation.LwMotion.sheetExit()) {
            val drag = remember { Animatable(0f) }
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current
            val threshold = with(density) { 120.dp.toPx() }
            var armed by remember { mutableStateOf(false) }
            LaunchedEffect(open) { if (open) drag.snapTo(0f) }
            val shape = LwShape.sheet
            // Handle stretches with the pull; the sheet follows the finger downwards and rubber-bands upwards.
            val handleW by animateDpAsState(if (armed) 56.dp else 40.dp, Motion.bouncy(), label = "handle")
            // Drag-to-dismiss through nested scroll: pulling down at the top of the content moves the sheet (works with
            // scrollable content and the platform stretch overscroll); released past the threshold or flung ⇒ dismiss.
            val connection = remember(sheets) {
                object : NestedScrollConnection {
                    fun move(dy: Float) {
                        scope.launch {
                            drag.snapTo((drag.value + dy).coerceAtLeast(0f))
                            val nowArmed = drag.value > threshold
                            if (nowArmed != armed) { armed = nowArmed; h(Haptic.TICK) }
                        }
                    }
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                        if (drag.value > 0f && available.y < 0f) { val use = maxOf(available.y, -drag.value); move(use); Offset(0f, use) } else Offset.Zero
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                        if (available.y > 0f && source == NestedScrollSource.UserInput) { move(available.y); Offset(0f, available.y) } else Offset.Zero
                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (drag.value <= 0f) return Velocity.Zero
                        if (drag.value > threshold || available.y > 2400f) sheets.dismiss() else drag.animateTo(0f, Motion.bouncy())
                        armed = false
                        return available
                    }
                }
            }

            Column(Modifier.fillMaxWidth().widthIn(max = 640.dp).offset { IntOffset(0, drag.value.roundToInt()) }
                .graphicsLayer { val k = (drag.value / (threshold * 6)).coerceIn(-0.02f, 0.04f); scaleX = 1f - k; scaleY = 1f - k }
                .glass(shape, strong = true)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .nestedScroll(connection)
                .navigationBarsPadding().imePadding().padding(horizontal = Space.xl).padding(bottom = 20.dp)
                .heightIn(max = 640.dp).verticalScroll(rememberScrollState()).testTag("sheet"),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(handleW, 5.dp).clip(CircleShape).background(if (armed) C.dim else C.faint))
                }
                last?.invoke(this)
            }
        }
    }
}

// ======================================================================= "?" help

/** One plain-language explanation: what it is, what it is for, one example. */
data class HelpTopic(val title: String, val what: String, val why: String, val example: String)

@Composable
fun HelpIcon(topic: HelpTopic, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    val sheets = LocalSheets.current
    val helpPrefix = tr("Help", "帮助", "सहायता", "Ayuda", "مساعدة", "Aide", "সহায়তা", "Ajuda", "Bantuan", "مدد")
    Box(modifier.size(size + 12.dp).clip(CircleShape).pressable(haptic = Haptic.TICK, pressScale = 0.9f) { sheets.show { HelpBody(topic) } }
        .semantics { contentDescription = "$helpPrefix: ${topic.title}" }.testTag("help"), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).clip(CircleShape).border(1.4.dp, C.dim, CircleShape), contentAlignment = Alignment.Center) {
            Text("?", color = C.dim, fontSize = (size.value * 0.62f).sp, fontWeight = FontWeight.Bold, lineHeight = (size.value * 0.62f).sp)
        }
    }
}

@Composable
fun ColumnScope.HelpBody(t: HelpTopic) {
    val sheets = LocalSheets.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) { Icon(Ic.HELP, size = 22.dp) }
        Spacer(Modifier.width(14.dp))
        Text(t.title, color = C.text, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    }
    HelpPart(tr("What it is", "这是什么", "यह क्या है", "Qué es", "ما هذا", "Ce que c’est", "এটি কী", "O que é", "Apa itu", "یہ کیا ہے"), t.what)
    HelpPart(tr("What it is for", "有什么作用", "यह किसलिए है", "Para qué sirve", "ما فائدته", "À quoi ça sert", "কী কাজে লাগে", "Para que serve", "Fungsinya", "کس کام آتا ہے"), t.why)
    Column(Modifier.fillMaxWidth().surface(LwShape.md).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.SPARK, C.dim, 16.dp); Spacer(Modifier.width(6.dp))
            Label(tr("Example", "示例", "उदाहरण", "Ejemplo", "مثال", "Exemple", "উদাহরণ", "Exemplo", "Contoh", "مثال"))
        }
        Text(t.example, color = C.text, fontSize = 15.sp, lineHeight = 22.sp)
    }
    PillButton(tr("Got it", "明白了", "समझ गया", "Entendido", "فهمت", "Compris", "বুঝেছি", "Entendi", "Mengerti", "سمجھ گیا"), Modifier.fillMaxWidth()) { sheets.dismiss() }
}

@Composable
private fun HelpPart(h: String, b: String) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Label(h); Text(b, color = C.text, fontSize = 16.sp, lineHeight = 23.sp)
}

// ======================================================================= typography

@Composable fun Label(text: String, color: Color = C.dim, modifier: Modifier = Modifier) =
    Text(text, color = color, fontSize = Type.label, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp, modifier = modifier)

@Composable fun Body(text: String, color: Color = C.dim, modifier: Modifier = Modifier, align: TextAlign? = null) =
    Text(text, color = color, fontSize = Type.bodySmall, lineHeight = 22.sp, modifier = modifier, textAlign = align,
        style = TextStyle(lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None)))

/** Page title: compact on narrow phones and with large fonts so it never needs more than two lines. */
@Composable fun Title(text: String, modifier: Modifier = Modifier, align: TextAlign? = null) {
    val compact = LocalConfiguration.current.screenWidthDp <= 360 || LocalDensity.current.fontScale > 1.3f
    val size = if (compact) Type.titleCompact else Type.title
    Text(text, color = C.text, fontSize = size, fontWeight = FontWeight.Bold, lineHeight = size * 1.2f, letterSpacing = (-0.5).sp, modifier = if (align == TextAlign.Center) modifier.fillMaxWidth() else modifier, textAlign = align)
}

@Composable fun Mono(text: String, color: Color = C.text, size: Int = 14, modifier: Modifier = Modifier) =
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
    ) {
        Text(text, color = color, fontSize = size.sp, fontFamily = FontFamily.Monospace, lineHeight = (size * 1.45).sp, modifier = modifier)
    }

// ======================================================================= press feedback + buttons

/**
 * The one press feedback: the surface sinks to [pressScale] and a soft ink wash covers it, both released with the
 * chrome spring. Full-width rows pass a shallow scale (0.985) so they read as pressed without shrinking visibly.
 * Reduced motion keeps the wash (instant feedback) and drops the scale.
 */
@Composable
fun Modifier.pressable(enabled: Boolean = true, haptic: Haptic? = Haptic.PRESS, role: Role = Role.Button, pressScale: Float = 0.96f, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val down = pressed && enabled
    val s by animateFloatAsState(if (down && !Motion.reduced) pressScale else 1f, if (down) Motion.press() else Motion.release(), label = "press")
    val wash by animateFloatAsState(if (down) 1f else 0f, Motion.fade(if (down) 90 else 260), label = "wash")
    val glow = C.glow
    val h = LocalHaptics.current
    return this.scale(s).drawWithContent { drawContent(); if (wash > 0f) drawRect(glow, alpha = wash * 0.6f) }
        .clickable(src, indication = null, enabled = enabled, role = role) { haptic?.let(h); onClick() }
}

@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: Ic? = null, filled: Boolean = true, tag: String? = null, onClick: () -> Unit) {
    val bg by animateColorAsState(when { !enabled -> C.surface; filled -> C.text; else -> Color.Transparent }, Motion.soft(), label = "pbg")
    val fg by animateColorAsState(when { !enabled -> C.dim; filled -> C.bg; else -> C.text }, Motion.soft(), label = "pfg")
    // Filled = solid ink pill (X "Follow"); outlined = hairline ring on the canvas (X "Message").
    Row(modifier.heightIn(min = 52.dp).clip(CircleShape).background(bg)
        .then(if (!filled && enabled) Modifier.border(1.dp, C.glassBorder, CircleShape) else Modifier)
        .pressable(enabled) { onClick() }.then(if (tag != null) Modifier.testTag(tag) else Modifier).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, fg, 19.dp); Spacer(Modifier.width(8.dp)) }
        // Shrinks first and only then wraps to a second line, so long CTAs never clip on small phones with large fonts.
        androidx.compose.foundation.text.BasicText(
            text,
            style = androidx.compose.ui.text.TextStyle(color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 20.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 16.sp, stepSize = 0.5.sp),
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

@Composable fun Primary(text: String, enabled: Boolean = true, icon: Ic? = null, tag: String? = null, onClick: () -> Unit) =
    PillButton(text, Modifier.fillMaxWidth(), enabled, icon, true, tag, onClick)

@Composable fun Secondary(text: String, enabled: Boolean = true, icon: Ic? = null, tag: String? = null, onClick: () -> Unit) =
    PillButton(text, Modifier.fillMaxWidth(), enabled, icon, false, tag, onClick)

@Composable
fun TextAction(text: String, modifier: Modifier = Modifier, color: Color = C.text, onClick: () -> Unit) =
    Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
        modifier = modifier.clip(CircleShape).pressable { onClick() }.padding(horizontal = 16.dp, vertical = 12.dp))

@Composable
fun CircleButton(ic: Ic, desc: String, modifier: Modifier = Modifier, size: Dp = 44.dp, filled: Boolean = false, tag: String? = null, onClick: () -> Unit) =
    Box(modifier.size(size).then(if (filled) Modifier.clip(CircleShape).background(C.text) else Modifier.glass(CircleShape, strong = true))
        .pressable { onClick() }.semantics { contentDescription = desc }.then(if (tag != null) Modifier.testTag(tag) else Modifier),
        contentAlignment = Alignment.Center) { Icon(ic, if (filled) C.bg else C.text, size * 0.46f) }

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, icon: Ic? = null, inverted: Boolean = false, color: Color? = null, onClick: (() -> Unit)? = null) {
    val fg by animateColorAsState(color ?: if (inverted) C.bg else C.text, Motion.fadeIn(Motion.SHORT), label = "chip-fg")
    val bg by animateColorAsState(if (inverted) C.text else (color?.copy(alpha = 0.14f) ?: C.surface), Motion.fadeIn(Motion.SHORT), label = "chip-bg")
    Row(modifier.clip(CircleShape).background(bg)
        .then(if (onClick != null) Modifier.pressable { onClick() } else Modifier).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, fg, 14.dp); Spacer(Modifier.width(5.dp)) }
        // Shrinks before truncating so status pills like “AUTORIZAÇÃO NECESSÁRIA” survive large font scales.
        androidx.compose.foundation.text.BasicText(
            text,
            style = androidx.compose.ui.text.TextStyle(color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.5.sp, maxFontSize = 13.sp, stepSize = 0.5.sp),
        )
    }
}

// ======================================================================= scaffolding

/**
 * Elastic rubber-band overscroll (One UI / iOS feel) with optional pull-to-refresh capsule (§16.2, §16.3).
 * At rest (`pull == 0f && !refreshing`), renders zero extra nodes so layout bounds stay pristine.
 */
@Composable
fun ElasticScrollBox(
    modifier: Modifier = Modifier,
    onRefresh: (suspend () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHaptics.current
    val offsetPx = remember { Animatable(0f) }
    var refreshing by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    val thresholdPx = with(density) { 76.dp.toPx() }
    val holdPx = with(density) { 54.dp.toPx() }
    val maxStretchPx = with(density) { 132.dp.toPx() }

    val connection = remember(onRefresh, thresholdPx, holdPx, maxStretchPx) {
        object : NestedScrollConnection {
            private fun applyDelta(dy: Float) {
                if (Motion.reduced && onRefresh == null) return
                scope.launch {
                    val current = offsetPx.value
                    val resistance = 0.44f / (1f + kotlin.math.abs(current) / maxStretchPx)
                    val next = (current + dy * resistance).coerceIn(-maxStretchPx, maxStretchPx)
                    offsetPx.snapTo(next)
                    if (onRefresh != null && !refreshing) {
                        val nowArmed = next >= thresholdPx
                        if (nowArmed != armed) {
                            armed = nowArmed
                            haptic(Haptic.TICK)
                        }
                    }
                }
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val cur = offsetPx.value
                if (refreshing || cur == 0f) return Offset.Zero
                if ((cur > 0f && available.y < 0f) || (cur < 0f && available.y > 0f)) {
                    val consume = if (cur > 0f) maxOf(available.y, -cur * 2f) else minOf(available.y, -cur * 2f)
                    scope.launch {
                        val next = if (cur > 0f) (cur + consume * 0.5f).coerceAtLeast(0f) else (cur + consume * 0.5f).coerceAtMost(0f)
                        offsetPx.snapTo(next)
                        if (next < thresholdPx) armed = false
                    }
                    return Offset(0f, consume)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y == 0f || refreshing) return Offset.Zero
                if (available.y < 0f && Motion.reduced) return Offset.Zero
                applyDelta(available.y)
                return Offset(0f, available.y * 0.5f)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val cur = offsetPx.value
                if (cur == 0f && !refreshing) return Velocity.Zero
                if (onRefresh != null && !refreshing && cur >= thresholdPx) {
                    refreshing = true
                    armed = false
                    haptic(Haptic.CONFIRM)
                    scope.launch {
                        offsetPx.animateTo(if (!Motion.reduced) holdPx else 0f, Motion.bouncy())
                        try {
                            onRefresh()
                        } finally {
                            refreshing = false
                            offsetPx.animateTo(0f, Motion.bouncy())
                        }
                    }
                } else if (!refreshing) {
                    armed = false
                    offsetPx.animateTo(0f, Motion.bouncy())
                }
                return Velocity.Zero
            }
        }
    }

    Box(modifier.nestedScroll(connection)) {
        val currentOffset = offsetPx.value
        val stretchScale = if (!Motion.reduced) (1f + kotlin.math.abs(currentOffset) / 3600f).coerceAtMost(1.035f) else 1f
        val originY = if (currentOffset >= 0f) 0f else 1f
        Box(
            Modifier.fillMaxSize()
                .offset { IntOffset(0, currentOffset.roundToInt()) }
                .graphicsLayer {
                    scaleY = stretchScale
                    transformOrigin = TransformOrigin(0.5f, originY)
                },
            content = content,
        )
        if (onRefresh != null && (refreshing || currentOffset > 10f)) {
            val progress = (currentOffset / thresholdPx).coerceIn(0f, 1.25f)
            val pillAlpha = (currentOffset / (thresholdPx * 0.55f)).coerceIn(0f, 1f).let { if (refreshing) 1f else it }
            Row(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .graphicsLayer {
                        alpha = pillAlpha
                        val s = (0.86f + 0.14f * progress.coerceAtMost(1f)).let { if (refreshing) 1f else it }
                        scaleX = s; scaleY = s
                    }
                    .shadowSoft(CircleShape)
                    .glass(CircleShape, strong = true)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("pull-refresh-indicator"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = C.text, strokeWidth = 2.dp, trackColor = C.faint)
                    Text(S.REFRESHING, color = C.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(Ic.REFRESH, C.text, 16.dp, Modifier.graphicsLayer { rotationZ = progress * 210f })
                    Text(if (armed) S.RELEASE_TO_REFRESH else S.PULL_TO_REFRESH, color = C.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
fun Screen(title: String, onBack: (() -> Unit)? = null, scroll: Boolean = true, help: HelpTopic? = null,
           actions: @Composable RowScope.() -> Unit = {}, bottom: (@Composable ColumnScope.() -> Unit)? = null,
           imeAware: Boolean = false, onRefresh: (suspend () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    // System back (gesture or button) follows the on-screen back arrow; sheets register their own handler later and win.
    if (onBack != null) BackHandler { onBack() }
    val scrollState = rememberScrollState()
    Column(Modifier.fillMaxSize().safeDrawingPadding().then(if (imeAware) Modifier.imePadding() else Modifier)) {
        // X-style top bar: back, one bold title, actions. A hairline fades in once content scrolls under it.
        TopBar(title, onBack, help, actions, lifted = scroll && scrollState.value > 4)
        val g = Space.gutter()
        if (scroll) {
            // Content scrolling under a pinned bottom action bar dissolves into it (no hard cut through a row), and a
            // hairline marks the bar while there is more to read below.
            val more = bottom != null && scrollState.canScrollForward
            val fade by animateFloatAsState(if (more) 1f else 0f, Motion.fade(200), label = "bottomFade")
            ElasticScrollBox(Modifier.fillMaxWidth().weight(1f)
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (fade > 0f) {
                        val h = 36.dp.toPx()
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = fade)), startY = size.height - h, endY = size.height),
                            topLeft = Offset(0f, size.height - h), blendMode = androidx.compose.ui.graphics.BlendMode.DstOut)
                        drawRect(C.hairline.copy(alpha = C.hairline.alpha * fade), topLeft = Offset(0f, size.height - 1.dp.toPx()))
                    }
                }, onRefresh = onRefresh) {
                Column(Modifier.fillMaxSize().padding(horizontal = g).verticalScroll(scrollState).padding(top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = g).padding(top = 6.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        }
        if (bottom != null) Column(Modifier.fillMaxWidth().padding(horizontal = g, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = bottom)
    }
}

/** Top bar used by every pushed screen: 56 dp, back button, bold title that shrinks before it wraps (max two lines). */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, help: HelpTopic? = null, actions: @Composable RowScope.() -> Unit = {}, lifted: Boolean = false) {
    val line by animateFloatAsState(if (lifted) 1f else 0f, Motion.fade(200), label = "barLine")
    val hair = C.hairline
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).drawBehind { if (line > 0f) drawRect(hair, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()), alpha = line) }
        .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) CircleButton(Ic.BACK, S.BACK, size = 40.dp, tag = "back", onClick = onBack) else Spacer(Modifier.width(4.dp))
        Spacer(Modifier.width(10.dp))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (title.isNotEmpty()) WordSafeText(title,
                TextStyle(color = C.text, fontSize = Type.bar, fontWeight = FontWeight.Bold, lineHeight = 23.sp, letterSpacing = (-0.2).sp),
                Modifier.weight(1f, fill = false).semantics { heading() }, maxLines = 2)
            if (help != null) { Spacer(Modifier.width(2.dp)); HelpIcon(help, 20.dp) }
        }
        actions()
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(LwShape.lg).background(C.surface).padding(padding), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

/** Grouped list (settings style): a small caption, then rows separated by hairlines on one flat surface. */
@Composable
fun Group(title: String? = null, help: HelpTopic? = null, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (title != null) Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(title); if (help != null) HelpIcon(help, 16.dp)
    }
    Column(Modifier.fillMaxWidth().clip(LwShape.lg).background(C.surface), content = content)
}

@Composable
fun ListRow(title: String, icon: Ic? = null, subtitle: String? = null, value: String? = null, help: HelpTopic? = null, chevron: Boolean = true,
            tag: String? = null, enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) =
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val titleStyle = TextStyle(color = if (enabled) C.text else C.dim, fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp)
    val valueStyle = TextStyle(color = C.dim, fontSize = 15.sp)
    // Narrow phone / big font: when the value beside the title would squeeze the title's longest word below 85 %,
    // the value moves under the title instead (settings rows stay readable, words never split).
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val stacked = value != null && remember(title, value, constraints.maxWidth, density, icon != null, help != null, onClick != null && chevron && trailing == null) {
        with(density) {
            val longest = title.split(' ', '\n').filter { it.isNotEmpty() }.maxOfOrNull { measurer.measure(it, titleStyle, maxLines = 1, softWrap = false).size.width } ?: 0
            val valW = minOf(measurer.measure(value, valueStyle, maxLines = 1, softWrap = false).size.width, 132.dp.roundToPx()) + 10.dp.roundToPx()
            val fixed = 32.dp.roundToPx() + (if (icon != null) 38.dp.roundToPx() else 0) + (if (help != null) 20.dp.roundToPx() else 0) +
                (if (onClick != null && chevron && trailing == null) 22.dp.roundToPx() else 0)
            longest * 0.85f > constraints.maxWidth - fixed - valW
        }
    }
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.pressable(enabled, Haptic.TICK, pressScale = 0.985f) { onClick() } else Modifier)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, if (enabled) C.text else C.dim, 22.dp); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WordSafeText(title, titleStyle, Modifier.weight(1f, fill = false), maxLines = 3)
                if (help != null) HelpIcon(help, 16.dp)
            }
            if (stacked) Text(value!!, color = C.dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp)
        }
        // The title has priority: a long value shortens with an ellipsis instead of squeezing the title mid-word.
        if (value != null && !stacked) Text(value, style = valueStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp).widthIn(max = 132.dp))
        trailing?.let { Spacer(Modifier.width(10.dp)); it() }
        if (onClick != null && chevron && trailing == null) { Spacer(Modifier.width(6.dp)); Icon(Ic.CHEVRON, C.dim, 16.dp) }
    }
    }

/**
 * Text that wraps between words but never inside one: when the longest word is wider than the space (narrow phone,
 * 200 % font, a long translation), the whole text steps down just enough for that word to fit ("Renomear", not
 * "Renome/ar"). Down to 45 % of the (already font-scaled) size.
 */
@Composable
fun WordSafeText(text: String, style: TextStyle, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Ellipsis) =
    // A plain BasicText with a custom auto-size policy: works everywhere (FlowRow, intrinsic measurement), unlike a
    // BoxWithConstraints wrapper.
    androidx.compose.foundation.text.BasicText(text, modifier, style = style, maxLines = maxLines, overflow = overflow,
        autoSize = remember(style.fontSize) { WordSafeAutoSize(style.fontSize) })

/** Largest size (down to 45 %) at which no line breaks inside a word and nothing overflows. */
private class WordSafeAutoSize(private val max: androidx.compose.ui.unit.TextUnit) : androidx.compose.foundation.text.TextAutoSize {
    override fun androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope.getFontSize(
        constraints: androidx.compose.ui.unit.Constraints, text: androidx.compose.ui.text.AnnotatedString,
    ): androidx.compose.ui.unit.TextUnit {
        if (!max.isSpecified) return max
        val str = text.text
        var f = 1f
        while (f > 0.45f) {
            val size = max * f
            val r = performLayout(constraints, text, size)
            val split = (0 until r.lineCount - 1).any { i ->
                val e = r.getLineEnd(i)
                e in 1 until str.length && str[e - 1].isLetterOrDigit() && str[e].isLetterOrDigit() && !cjk(str[e - 1]) && !cjk(str[e])
            }
            val wide = (0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1f }
            if (!split && !wide && !r.didOverflowHeight) return size
            f -= 0.05f
        }
        return max * 0.45f
    }
    // Chinese / Japanese break between any two characters by design: that is not a split word.
    private fun cjk(c: Char) = Character.UnicodeScript.of(c.code).let {
        it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA
    }
    override fun equals(other: Any?) = other is WordSafeAutoSize && other.max == max
    override fun hashCode() = max.hashCode()
}

/** Empty / offline state: icon in a hairline disc, one clear title, one calm line of what happens next. */
@Composable
fun EmptyState(icon: Ic, title: String, body: String? = null, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(C.surfaceHi).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, C.text, 22.dp)
        }
        Spacer(Modifier.height(4.dp))
        WordSafeText(title, TextStyle(color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center), maxLines = 3)
        if (body != null) Text(body, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
    }

/** Hairline that fades out at the right edge (softer than a hard rule). */
@Composable fun Divider() {
    Box(Modifier.fillMaxWidth().padding(start = 54.dp).height(1.dp).background(C.hairline))
}

@Composable
/** App-wide switch = the dark QuietSwitch (no white knob when off; ink knob only when on). */
fun Toggle(checked: Boolean, tag: String? = null, onChange: (Boolean) -> Unit) =
    com.lockwallet.app.ui.foundation.QuietSwitch(checked, tag, onChange)

@Composable
fun ToggleRow(title: String, checked: Boolean, icon: Ic? = null, subtitle: String? = null, help: HelpTopic? = null, tag: String? = null, onChange: (Boolean) -> Unit) =
    ListRow(title, icon, subtitle, help = help, chevron = false, trailing = { Toggle(checked, tag, onChange) })

/** Large selectable card: icon bubble, title, subtitle; selected = inverted ring. */
@Composable
fun ChoiceCard(title: String, subtitle: String, icon: Ic, selected: Boolean = false, enabled: Boolean = true, help: HelpTopic? = null, tag: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ring by animateColorAsState(if (selected) C.text else Color.Transparent, Motion.fade(), label = "ring")
    Row(modifier.fillMaxWidth().clip(LwShape.lg).background(C.surface).border(1.5.dp, ring, LwShape.lg)
        .pressable(enabled, pressScale = 0.985f) { onClick() }.then(if (tag != null) Modifier.testTag(tag) else Modifier).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
        val bubble by animateColorAsState(if (selected) C.text else C.surfaceHi, Motion.fade(), label = "bubble")
        Box(Modifier.size(46.dp).clip(CircleShape).background(bubble), contentAlignment = Alignment.Center) { Icon(icon, if (selected) C.bg else C.text, 24.dp) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WordSafeText(title, TextStyle(color = if (enabled) C.text else C.dim, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
            WordSafeText(subtitle, TextStyle(color = C.dim, fontSize = 14.sp, lineHeight = 19.sp))
        }
        if (help != null) HelpIcon(help, 18.dp) else Icon(Ic.CHEVRON, C.dim, 18.dp)
    }
}

/** Notice card: icon + text (+ optional help). Monochrome; severity is in the icon and words. */
@Composable
fun Notice(text: String, icon: Ic = Ic.INFO, help: HelpTopic? = null, strong: Boolean = false) =
    Row(Modifier.fillMaxWidth().clip(LwShape.md).background(if (strong) C.surfaceHi else C.surface)
        .then(if (strong) Modifier.border(1.dp, C.text.copy(alpha = 0.40f), LwShape.md) else Modifier)
        .padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, C.text, 20.dp, Modifier.padding(top = 1.dp)); Spacer(Modifier.width(12.dp))
        Text(text, color = C.text, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
        if (help != null) HelpIcon(help, 16.dp)
    }

@Composable
fun ErrorText(msg: String?) {
    var last by remember { mutableStateOf(msg) }
    val h = LocalHaptics.current
    LaunchedEffect(msg) { if (msg != null) { last = msg; h(Haptic.REJECT) } }
    AnimatedVisibility(msg != null, enter = com.lockwallet.app.ui.foundation.LwMotion.reveal(), exit = com.lockwallet.app.ui.foundation.LwMotion.conceal()) {
        Box(Modifier.shake(msg, amplitude = 6.dp)) { Notice(last ?: "", Ic.WARN, strong = true) }
    }
}

@Composable
fun Busy(text: String = S.WORKING) = Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(20.dp), color = C.text, strokeWidth = 2.dp, trackColor = C.faint)
    Spacer(Modifier.width(12.dp)); Text(text, color = C.dim)
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, tag: String? = null, mono: Boolean = false,
          keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false, minLines: Int = 1, trailing: (@Composable () -> Unit)? = null,
          revealed: Boolean = false) =
    OutlinedTextField(value, onChange, modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier),
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = minLines == 1, minLines = minLines, shape = LwShape.lg,
        textStyle = TextStyle(fontSize = 16.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default, color = C.text),
        // Password keyboard type also tells IMEs not to learn/suggest (no Compose flag for IME_FLAG_NO_PERSONALIZED_LEARNING).
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
        visualTransformation = if (secret && minLines == 1 && !revealed) PasswordVisualTransformation() else VisualTransformation.None, trailingIcon = trailing,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = C.text, unfocusedBorderColor = C.glassBorder, focusedLabelColor = C.text,
            unfocusedLabelColor = C.dim, cursorColor = C.text, focusedContainerColor = C.surface, unfocusedContainerColor = C.surface))

/**
 * [Field] driven by a TextFieldValue, so the caller owns the cursor (needed when the app edits the text, e.g. a
 * tapped suggestion). Same look and the same strict keyboard flags: password keyboard, no autocorrect/learning.
 */
@Composable
fun Field(value: androidx.compose.ui.text.input.TextFieldValue, onChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
          label: String, modifier: Modifier = Modifier, tag: String? = null, secret: Boolean = false, minLines: Int = 1) =
    OutlinedTextField(value, onChange, modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier),
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = minLines == 1, minLines = minLines, shape = LwShape.lg,
        textStyle = TextStyle(fontSize = 17.sp, lineHeight = 26.sp, color = C.text),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = false),
        visualTransformation = if (secret && minLines == 1) PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = C.text, unfocusedBorderColor = C.glassBorder, focusedLabelColor = C.text,
            unfocusedLabelColor = C.dim, cursorColor = C.text, focusedContainerColor = C.surface, unfocusedContainerColor = C.surface))

// ======================================================================= fitting text + soft shadow

/** One-line label that shrinks (down to 70 %) instead of clipping or wrapping — tabs, tiles, segments at large fonts. */
@Composable
fun FitText(text: String, color: Color, size: androidx.compose.ui.unit.TextUnit, weight: FontWeight = FontWeight.Medium, modifier: Modifier = Modifier) =
    androidx.compose.foundation.text.BasicText(text, modifier, style = TextStyle(color = color, fontSize = size, fontWeight = weight, textAlign = TextAlign.Center),
        maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = size * 0.4f, maxFontSize = size, stepSize = 0.5.sp))

/**
 * One-line number (amount, balance, percentage): tabular figures, shrinks to fit the width it is given (down to half
 * size) and is never ellipsized, so a value can not silently lose digits or its unit.
 */
@Composable
fun NumberText(text: String, color: Color, size: androidx.compose.ui.unit.TextUnit, weight: FontWeight = FontWeight.SemiBold, modifier: Modifier = Modifier,
               align: TextAlign = TextAlign.End, minScale: Float = 0.35f) =
    androidx.compose.foundation.text.BasicText(text, modifier,
        style = TextStyle(color = color, fontSize = size, fontWeight = weight, textAlign = align, fontFeatureSettings = "tnum"),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = size * minScale, maxFontSize = size, stepSize = 0.25.sp))

/** Soft, wide, low-contrast shadow for floating glass (pill bar). Monochrome; lighter in the light theme. */
fun Modifier.shadowSoft(shape: androidx.compose.ui.graphics.Shape): Modifier {
    val a = if (C.dark) 0.6f else 0.18f
    return this.shadow(18.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = a), spotColor = Color.Black.copy(alpha = a))
}

// ======================================================================= loading

@Composable
fun shimmerBrush(): Brush {
    // Reduced motion: a still, evenly lit placeholder instead of a sweep.
    if (Motion.reduced) return androidx.compose.ui.graphics.SolidColor(C.surfaceHi)
    val t = rememberInfiniteTransition(label = "shimmer")
    // Soft eased sweep with a pause between passes; wide feathered band (no hard edge).
    val x by t.animateFloat(-600f, 1600f, infiniteRepeatable(tween(1600, delayMillis = 250, easing = Motion.Emphasized), RepeatMode.Restart), label = "x")
    val base = C.glass; val hi = C.glow
    return Brush.linearGradient(listOf(base, base, hi.copy(alpha = hi.alpha * 0.6f), hi, hi.copy(alpha = hi.alpha * 0.6f), base, base),
        start = Offset(x, 0f), end = Offset(x + 600f, 260f))
}

@Composable
fun Skeleton(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape = LwShape.sm) {
    val b = shimmerBrush()
    Box(modifier.clip(shape).drawBehind { drawRect(b) }.testTag("skeleton"))
}

@Composable
fun SkeletonRow() = Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Skeleton(Modifier.size(44.dp), CircleShape); Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { Skeleton(Modifier.width(120.dp).height(14.dp)); Skeleton(Modifier.width(80.dp).height(12.dp)) }
    Skeleton(Modifier.width(70.dp).height(14.dp))
}

// ======================================================================= secrets

/**
 * Draws secret characters straight from a CharArray (never a String) on a Canvas. v3: the text never clips — if it
 * is wider than the space it gets, it shrinks to fit (down to 60 %), so long words fit 320 dp phones at 1.3× font.
 */
@Composable
fun SecretChars(chars: CharArray, modifier: Modifier = Modifier, sizeSp: Int = 17, color: Color = C.text) {
    val density = LocalDensity.current
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) } }
    val base = with(density) { sizeSp.sp.toPx() }
    paint.color = color.toArgb()
    val h = with(density) { (sizeSp * 1.6).sp.toDp() }
    Canvas(modifier.height(h).semantics { contentDescription = OS.HIDDEN_WORD }) {
        paint.textSize = base
        val w = paint.measureText(chars, 0, chars.size)
        if (w > size.width && w > 0f) paint.textSize = (base * size.width / w).coerceAtLeast(base * 0.6f)
        drawIntoCanvas { it.nativeCanvas.drawText(chars, 0, chars.size, 0f, size.height * 0.72f, paint) }
    }
}

/** Splits a space-separated secret into per-word copies (for the numbered grid). Caller wipes the result. */
fun secretWords(chars: CharArray): List<CharArray> {
    val out = ArrayList<CharArray>()
    var start = -1
    for (i in 0..chars.size) {
        val sep = i == chars.size || chars[i] == ' '
        if (!sep && start < 0) start = i
        if (sep && start >= 0) { out += chars.copyOfRange(start, i); start = -1 }
    }
    return out
}

/**
 * Numbered word chips with a tap-to-reveal blur. Adapts to the phone: two columns when each cell gets at least
 * 132 dp × font scale, otherwise one column (320 dp phones, large fonts). Wipes nothing itself: the owner wipes.
 */
@Composable
fun WordGrid(words: List<CharArray>, tag: String = "word-grid") {
    var revealed by remember { mutableStateOf(false) }
    val fontScale = LocalDensity.current.fontScale
    // BIP-39 words are always numbered 1..N in English left-to-right (§15.8).
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag)) {
            val cols = if ((maxWidth - 32.dp) / 2 >= 132.dp * fontScale) 2 else 1
            // Hiding is instant; revealing un-blurs with the settle spring.
            val veil by animateDpAsState(if (revealed) 0.dp else 18.dp, if (revealed) Motion.settle() else androidx.compose.animation.core.snap(), label = "veil")
            Column(Modifier.fillMaxWidth().surface().padding(12.dp).then(if (veil > 0.5.dp) Modifier.blur(veil) else Modifier),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val rows = (words.size + cols - 1) / cols
                for (r in 0 until rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (col in 0 until cols) {
                        val i = col * rows + r
                        Row(Modifier.weight(1f).clip(CircleShape).background(C.glass).padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (i < words.size) {
                                Text("${i + 1}", color = C.dim, fontSize = 13.sp, maxLines = 1, modifier = Modifier.widthIn(min = 26.dp).padding(end = 4.dp))
                                SecretChars(words[i], Modifier.weight(1f).testTag("word-${i + 1}"))
                            }
                        }
                    }
                }
            }
            if (!revealed) Column(Modifier.matchParentSize().clip(LwShape.lg).pressable { revealed = true }.testTag("reveal-words"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Ic.EYE, size = 28.dp); Spacer(Modifier.height(8.dp))
                Text(S.TAP_TO_REVEAL, color = C.text, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Wipes the given secret arrays when the composable leaves the screen. */
@Composable
fun WipeOnDispose(vararg secrets: CharArray) {
    DisposableEffect(Unit) { onDispose { secrets.forEach { it.fill('\u0000') } } }
}

/**
 * Adaptive 6-12 digit PIN pad. Digits live in a CharArray (never a String); [onComplete] receives a copy
 * which the callee owns and must wipe. The internal buffer is wiped after each completion and on dispose.
 * A live numeric counter and responsive progress dots show the selected length without clipping.
 * The dots shake (spring) whenever [message] changes to a new error.
 */
@Composable
fun PinPad(title: String, message: String?, enabled: Boolean = true, subtitle: String? = null, onBiometric: (() -> Unit)? = null, digits: Int = 6, onComplete: (CharArray) -> Unit) {
    require(digits in 6..12)
    val buf = remember(digits) { CharArray(digits) }
    var n by remember(digits) { mutableIntStateOf(0) }
    val h = LocalHaptics.current
    DisposableEffect(buf) { onDispose { buf.fill('\u0000') } }
    LaunchedEffect(message) { if (message != null) h(Haptic.REJECT) }
    // Completion pulse: every dot lights up together and fades out as the entry is handed over.
    val accept = remember { Animatable(0f) }
    var completions by remember { mutableIntStateOf(0) }
    LaunchedEffect(completions) {
        if (completions > 0 && !Motion.reduced) { accept.snapTo(1f); accept.animateTo(0f, Motion.fade(Motion.LONG)) }
    }
    var lastMessage by remember { mutableStateOf(message) }
    if (message != null) lastMessage = message
    // Compact keypad (v3): keys sized from the available width (never wider than 280 dp, never taller than 56 dp), so it
    // fits a 320 dp phone with large fonts and the thumb travels less. Digits react on press with a spring.
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 28.sp)
        if (subtitle != null) Text(subtitle, color = C.dim, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 2)
        // Fit all 6/8/10/12 indicators into the actual content width. Fixed 16 dp cells can
        // overflow on narrow devices or when the parent applies additional horizontal insets.
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("pin-progress").semantics { contentDescription = OS.pinProgress(n, digits) }) {
            val dotGap = when {
                digits >= 10 -> 4.dp
                digits >= 8 -> 8.dp
                else -> 14.dp
            }
            val dotCell = minOf(16.dp, ((maxWidth - dotGap * (digits - 1)) / digits).coerceAtLeast(4.dp))
            Row(
                Modifier.fillMaxWidth().shake(message, amplitude = 10.dp).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(dotGap, Alignment.CenterHorizontally),
            ) {
                repeat(digits) { i ->
                    val filled = i < n
                    val sz by animateDpAsState(if (filled) minOf(14.dp, dotCell) else minOf(10.dp, dotCell), Motion.chrome(), label = "dot")
                    val ink by animateColorAsState(if (filled) C.text else C.faint, Motion.fadeIn(Motion.MICRO), label = "dot-ink")
                    Box(Modifier.size(dotCell), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(sz).drawBehind {
                            val a = accept.value
                            val r = size.minDimension / 2f
                            drawCircle(if (a > 0f && !filled) androidx.compose.ui.graphics.lerp(ink, C.text, a) else ink, radius = if (filled) r else r * (1f + 0.4f * a))
                        })
                    }
                }
            }
        }
        AnimatedVisibility(message != null, enter = com.lockwallet.app.ui.foundation.LwMotion.reveal(), exit = com.lockwallet.app.ui.foundation.LwMotion.conceal()) { Text(lastMessage ?: "", color = C.text, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 300.dp)) }
        val delLabel = tr("delete", "删除", "मिटाएँ", "borrar", "حذف", "effacer", "মুছুন", "apagar", "hapus", "مٹائیں")
        val bioLabel = tr("use biometrics", "使用生物识别", "बायोमेट्रिक उपयोग करें", "usar biometría", "استخدام البصمة", "utiliser la biométrie", "বায়োমেট্রিক ব্যবহার করুন", "usar biometria", "gunakan biometrik", "بائیومیٹرک استعمال کریں")
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", if (onBiometric != null) "bio" else "", "0", "del")
        // Telephone/PIN keypad layout is universally 1-2-3 LTR even in RTL scripts (§15.8).
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
        ) {
            Column(Modifier.widthIn(max = 290.dp).fillMaxWidth().testTag("pinpad"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (row in keys.chunked(3)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (k in row) {
                        val src = remember { MutableInteractionSource() }
                        val pressed by src.collectIsPressedAsState()
                        val s by animateFloatAsState(if (pressed && !Motion.reduced) 0.9f else 1f, if (pressed) Motion.press() else Motion.release(), label = "key")
                        val bg by animateColorAsState(if (k.isEmpty()) Color.Transparent else if (pressed) C.surfaceHi else if (k.length > 1) Color.Transparent else C.surface, Motion.fade(90), label = "keybg")
                        Box(Modifier.weight(1f).height(56.dp).scale(s).clip(LwShape.xl).background(bg)
                            .clickable(src, indication = null, enabled = enabled && k.isNotEmpty()) {
                                h(Haptic.TICK)
                                when (k) {
                                    "del" -> if (n > 0) { n--; buf[n] = '\u0000' }
                                    "bio" -> onBiometric?.invoke()
                                    else -> if (n < digits) {
                                        buf[n] = k[0]; n++
                                        if (n == digits) { val copy = buf.copyOf(); buf.fill('\u0000'); n = 0; completions++; onComplete(copy) }
                                    }
                                }
                            }.semantics { contentDescription = when (k) { "del" -> delLabel; "bio" -> bioLabel; else -> k } }
                            .then(if (k == "bio") Modifier.testTag("pin-bio") else Modifier), contentAlignment = Alignment.Center) {
                            when (k) {
                                "del" -> Icon(Ic.BACK, size = 22.dp)
                                "bio" -> Icon(Ic.FINGER, size = 24.dp)
                                else -> Text(k, color = C.text, fontSize = 26.sp, fontWeight = FontWeight.Normal, style = TextStyle(fontFeatureSettings = "tnum"))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ======================================================================= animated numbers

/** Compares two formatted numeric strings to choose a coherent rolling direction (up when value grew, down when shrunk). */
internal fun numericRollDirection(previous: String, current: String): Int {
    fun parse(s: String): java.math.BigDecimal? {
        val clean = s.replace("−", "-").filter { it.isDigit() || it == ',' || it == '.' || it == '-' }
        if (clean.isEmpty() || clean == "-") return null
        val normalized = if (clean.contains(',')) clean.replace(".", "").replace(',', '.') else clean
        return runCatching { java.math.BigDecimal(normalized) }.getOrNull()
    }
    val a = parse(previous); val b = parse(current)
    if (a != null && b != null) return b.compareTo(a)
    return current.compareTo(previous)
}

/**
 * Fluid odometer-style number for INLINE values only (rows, hints, fiat lines — up to ~16 sp).
 * Digits use tabular figures (`tnum`) to prevent horizontal jitter, roll coherently in the direction of the
 * overall value change with soft depth (slide + fade + subtle scale), and auto-shrink on narrow screens or
 * large font scales. The whole string is exposed once to accessibility / tests.
 *
 * Hero amounts (40 sp) must use [com.lockwallet.app.ui.foundation.HeroNumberText] instead: a single text
 * node with a 6 % drift ([Motion.VALUE_DRIFT]), not a per-glyph roll ([Motion.DIGIT_ROLL]). The two used
 * to appear side by side on the Home screen with visibly different motion for the same idea ("the value
 * changed"). Enter/exit fades here are the canonical pair: fadeIn 200 ms / fadeOut 120 ms.
 */
@Composable
fun AnimatedNumber(text: String, sizeSp: Int = 44, color: Color = C.text, weight: FontWeight = FontWeight.Black, modifier: Modifier = Modifier,
                   align: Alignment = Alignment.Center) =
    BoxWithConstraints(modifier, contentAlignment = align) {
    // Fit: big balances on a 320 dp phone with large fonts shrink to the available width instead of clipping.
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val maxPx = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
    val spacing = if (sizeSp >= 30) (-0.8).sp else 0.sp
    // Each glyph is its own Text (so digits can roll), so the row is as wide as the SUM of the glyphs measured one by
    // one — kerning and the trailing letter-spacing of every cell included. Measuring the whole string instead (the
    // old way) under-estimated the row and the tail ("quatri", "SOL") was cut on narrow phones and big fonts.
    // Glyph widths are whole pixels, so they do not scale linearly: re-measure at the candidate size until it fits.
    val fit = remember(text, sizeSp, weight, density, maxPx) {
        fun widthAt(sp: Float): Int {
            val st = TextStyle(fontSize = sp.sp, fontWeight = weight, letterSpacing = spacing, fontFeatureSettings = "tnum")
            return text.sumOf { ch -> measurer.measure(ch.toString(), st, maxLines = 1, softWrap = false).size.width }
        }
        var f = 1f
        repeat(6) {
            val wpx = widthAt(sizeSp * f)
            if (wpx <= maxPx || wpx == 0 || f <= 0.2f) return@remember f
            f = (f * maxPx.toFloat() / wpx * 0.98f).coerceAtLeast(0.2f)
        }
        f
    }
    // Shrinking snaps (a value must never be drawn wider than the screen, even for one frame); growing back animates.
    val animFit by animateFloatAsState(fit, Motion.smooth(), label = "fit")
    val fitted = if (fit < animFit) fit else animFit
    val effSp = sizeSp * fitted
    var previous by remember { mutableStateOf(text) }
    val globalDir = remember(text) { numericRollDirection(previous, text) }
    androidx.compose.runtime.SideEffect { previous = text }
    Row(Modifier.animateContentSize(Motion.smooth()).clearAndSetSemantics { this.text = androidx.compose.ui.text.AnnotatedString(text) },
        verticalAlignment = Alignment.CenterVertically) {
        text.forEachIndexed { i, ch ->
            androidx.compose.runtime.key(text.length - i) {
                AnimatedContent(targetState = ch, transitionSpec = {
                    if (initialState.isDigit() && targetState.isDigit()) {
                        val up = if (globalDir != 0) globalDir > 0 else targetState > initialState
                        val enter = slideInVertically(Motion.digit()) { h -> if (up) (h * Motion.DIGIT_ROLL).roundToInt() else -(h * Motion.DIGIT_ROLL).roundToInt() } +
                            fadeIn(Motion.fadeIn()) + scaleIn(Motion.soft(), initialScale = 0.88f)
                        val exit = slideOutVertically(Motion.digit()) { h -> if (up) -(h * Motion.DIGIT_ROLL).roundToInt() else (h * Motion.DIGIT_ROLL).roundToInt() } +
                            fadeOut(Motion.fadeOut()) + androidx.compose.animation.scaleOut(Motion.soft(), targetScale = 0.88f)
                        (enter togetherWith exit) using SizeTransform(clip = true) { _, _ -> Motion.smooth() }
                    } else {
                        (fadeIn(Motion.fadeIn()) + scaleIn(Motion.soft(), initialScale = 0.94f) togetherWith
                            fadeOut(Motion.fadeOut())) using SizeTransform(clip = false) { _, _ -> Motion.smooth() }
                    }
                }, label = "digit") { ch2 ->
                    Text(
                        ch2.toString(),
                        color = color,
                        fontSize = effSp.sp,
                        fontWeight = weight,
                        letterSpacing = spacing,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

// ======================================================================= misc

fun statusIcon(s: com.lockwallet.custody.local.CheckStatus) = when (s) {
    com.lockwallet.custody.local.CheckStatus.OK -> Ic.CHECK
    com.lockwallet.custody.local.CheckStatus.WARN -> Ic.WARN
    com.lockwallet.custody.local.CheckStatus.RISK -> Ic.X_CIRCLE
    com.lockwallet.custody.local.CheckStatus.UNAVAILABLE -> Ic.INFO
    com.lockwallet.custody.local.CheckStatus.INFO -> Ic.INFO
}

fun shortAddress(a: String) = if (a.length > 10) a.take(4) + "…" + a.takeLast(4) else a

/** Full address in groups of 4 so a human can actually compare it character by character. */
fun groupedAddress(a: String) = a.chunked(4).joinToString(" ")

/** Long addresses as two balanced grouped lines (22+22 chars for a canonical key), so verification never
 *  ends with a lone orphan chunk on the last line at any width. */
fun groupedAddressLines(a: String): List<String> {
    if (a.length <= 24) return listOf(groupedAddress(a))
    val mid = (a.length + 1) / 2
    return listOf(a.take(mid).chunked(4).joinToString(" "), a.drop(mid).chunked(4).joinToString(" "))
}

/** Mono address block rendered as balanced lines (no mid-number wrap, no orphan group). */
@Composable
fun GroupedAddressLines(a: String, color: Color = C.text, size: Int = 13) =
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        groupedAddressLines(a).forEach { Mono(it, color, size, Modifier.fillMaxWidth()) }
    }

/** Monogram avatar with an optional locally stored profile photo. */
@Composable
fun Avatar(
    name: String,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
    photoPath: String? = null,
    photoRevision: Int = 0,
) {
    val photo = rememberProfilePicture(photoPath, null, photoRevision, size)
    Box(
        // Monogram avatar is a dark disc with a hairline and a light letter (no white blob on a black app).
        modifier.size(size).clip(CircleShape).background(if (photo == null) C.surfaceHi else Color.Transparent)
            .then(if (photo == null) Modifier.border(1.dp, C.hairline, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null) {
            ProfilePictureView(photo)
        } else {
            // Tight metrics: no font padding and a line exactly one em tall, so small discs never clip the letter.
            val em = (size.value * 0.44f).sp
            Text(avatarInitial(name), color = C.text, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                style = TextStyle(fontSize = em, lineHeight = em, fontWeight = FontWeight.Bold,
                    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both)))
        }
    }
}

/** First visible character of a name (a whole grapheme such as an emoji or accented letter), uppercased; "L" when blank. */
internal fun avatarInitial(name: String): String {
    val t = name.trim()
    if (t.isEmpty()) return "L"
    val it = java.text.BreakIterator.getCharacterInstance()
    it.setText(t)
    val end = it.next().takeIf { e -> e > 0 } ?: 1
    return t.substring(0, end).uppercase()
}

@Composable
fun SpacerH(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun BoxScope.Center(content: @Composable () -> Unit) = Box(Modifier.align(Alignment.Center)) { content() }

val NoPadding = PaddingValues(0.dp)
