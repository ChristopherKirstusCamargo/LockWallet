package com.lockwallet.app.ui.foundation

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.pressable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.launch

/**
 * Collapse state of a [CollapsingHeaderScaffold]: [offsetPx] is how much of the header has scrolled away
 * (0 = fully expanded, [maxOffsetPx] = only the slim bar is left).
 */
@Stable
class CollapsingHeaderState(initialOffset: Float = 0f) {
    var maxOffsetPx by mutableFloatStateOf(0f)
        internal set
    var offsetPx by mutableFloatStateOf(initialOffset)
        private set

    /** 0 = expanded … 1 = collapsed. */
    val progress: Float get() = if (maxOffsetPx <= 0f) 0f else (offsetPx / maxOffsetPx).coerceIn(0f, 1f)

    internal fun updateMax(max: Float) {
        maxOffsetPx = max
        if (offsetPx > max) offsetPx = max
    }

    /** Moves the header by a finger delta (negative = up = collapse). Returns the part of [dy] used. */
    fun dragBy(dy: Float): Float {
        val old = offsetPx
        offsetPx = (old - dy).coerceIn(0f, maxOffsetPx)
        return old - offsetPx
    }

    private val anim = Animatable(0f)

    /** Settles to the nearest end (no half-collapsed header is ever left on screen). */
    suspend fun settle(velocityY: Float = 0f) {
        if (offsetPx <= 0f || offsetPx >= maxOffsetPx) return
        val target = when {
            velocityY < -300f -> maxOffsetPx
            velocityY > 300f -> 0f
            progress > 0.5f -> maxOffsetPx
            else -> 0f
        }
        animateTo(target)
    }

    suspend fun expand() = animateTo(0f)
    suspend fun collapse() = animateTo(maxOffsetPx)

    private suspend fun animateTo(target: Float) {
        anim.snapTo(offsetPx)
        anim.animateTo(target, LwMotion.settle()) { offsetPx = value.coerceIn(0f, maxOffsetPx) }
    }

    /**
     * Collapse before the list scrolls; expand only after the list reached its top (X / Twitter profile behaviour).
     */
    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            settle(available.y + consumed.y)
            return super.onPostFling(consumed, available)
        }
    }

    companion object {
        val Saver: Saver<CollapsingHeaderState, Float> = Saver(save = { it.offsetPx }, restore = { CollapsingHeaderState(it) })
    }
}

@Composable
fun rememberCollapsingHeaderState(): CollapsingHeaderState = rememberSaveable(saver = CollapsingHeaderState.Saver) { CollapsingHeaderState() }

/**
 * Header that scrolls away under a pinned slim [bar]; [content] (must be scrollable: LazyColumn or verticalScroll)
 * always starts exactly at the header's bottom edge, so the header can never cover it, at any font size or width.
 *
 * - [header] is measured at its natural height (it adapts to font scale); it moves up 1:1 with the gesture and is
 *   clipped to its own box. Use [CollapsingHeaderState.progress] inside it for parallax / fades.
 * - [bar] is pinned at the top and drawn over the header only (never over [content]); its own height is the
 *   collapsed height. It should include the status-bar inset.
 */
@Composable
fun CollapsingHeaderScaffold(
    modifier: Modifier = Modifier,
    state: CollapsingHeaderState = rememberCollapsingHeaderState(),
    header: @Composable (progress: Float) -> Unit,
    bar: @Composable (progress: Float) -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val drag = rememberDraggableState { d -> state.dragBy(d) }
    Layout(
        contents = listOf(
            { Box(Modifier.clipToBounds().draggable(drag, Orientation.Vertical, onDragStopped = { v -> scope.launch { state.settle(v) } }).testTag("collapsing-header")) { header(state.progress) } },
            { Box(Modifier.testTag("collapsing-bar")) { bar(state.progress) } },
            { Box(Modifier.testTag("collapsing-content")) { content() } },
        ),
        modifier = modifier.fillMaxSize().nestedScroll(state.connection),
    ) { (headerM, barM, contentM), c ->
        val w = c.maxWidth
        val total = c.maxHeight
        val bar = barM.first().measure(Constraints(minWidth = w, maxWidth = w))
        val head = headerM.first().measure(Constraints(minWidth = w, maxWidth = w))
        val collapsedH = bar.height
        state.updateMax((head.height - collapsedH).coerceAtLeast(0).toFloat())
        val offset = state.offsetPx.toInt().coerceIn(0, state.maxOffsetPx.toInt())
        val headerBottom = (head.height - offset).coerceAtLeast(collapsedH)
        val contentH = (total - collapsedH).coerceAtLeast(0)
        val body = contentM.first().measure(Constraints(minWidth = w, maxWidth = w, minHeight = contentH, maxHeight = contentH))
        layout(w, total) {
            head.place(0, headerBottom - head.height)
            body.place(0, headerBottom)
            bar.place(0, 0, zIndex = 1f)
        }
    }
}

/**
 * X-style profile header for the scaffold: short banner (photo or monochrome wash) with parallax, avatar resting on
 * its lower edge with a canvas-coloured ring, actions on the right, then name, handle and an optional [extra] block
 * (e.g. the balance hero). Nothing is positioned outside the header's own height.
 */
@Composable
fun ProfileHeader(
    progress: Float,
    name: String,
    handle: String?,
    modifier: Modifier = Modifier,
    bannerHeight: Dp = 96.dp,
    avatarSize: Dp = 72.dp,
    banner: (@Composable () -> Unit)? = null,
    avatar: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val ring = 3.dp
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            // Banner: drifts at half speed and dims as the header collapses.
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                Column(Modifier.fillMaxWidth().graphicsLayer { translationY = progress * size.height * 0.35f }) {
                    Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                    Box(Modifier.fillMaxWidth().height(bannerHeight)) { (banner ?: { DefaultBanner() })() }
                }
                Box(Modifier.matchParentSize().drawWithContent { drawRect(Color.Black, alpha = 0.55f * progress) })
            }
            // Avatar slot + actions: the row is at least half an avatar tall, and grows with large fonts.
            Row(Modifier.fillMaxWidth().heightIn(min = avatarSize / 2 + 8.dp).padding(horizontal = HeroMetrics.Gutter),
                verticalAlignment = Alignment.Top) {
                Spacer(Modifier.width(avatarSize + ring * 2))
                Spacer(Modifier.weight(1f))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
            }
            // Name and handle hand over to the bar: they fade out as the header collapses and leave the semantics tree
            // once the bar title takes over (≥ 50 %), so the name is never drawn or read twice, one under the other.
            val nameAlpha = (1f - progress / 0.5f).coerceIn(0f, 1f)
            Column(Modifier.fillMaxWidth().padding(horizontal = HeroMetrics.Gutter).padding(top = 4.dp, bottom = 12.dp)
                .graphicsLayer { alpha = nameAlpha }
                .then(if (progress >= 0.5f) Modifier.clearAndSetSemantics { } else Modifier)) {
                // One line: steps down to 15 sp before it would wrap, so the header stays compact at any font scale.
                androidx.compose.foundation.text.BasicText(name, Modifier.testTag("profile-name"),
                    style = androidx.compose.ui.text.TextStyle(color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 15.sp, maxFontSize = 22.sp, stepSize = 1.sp))
                if (!handle.isNullOrEmpty()) {
                    Text(handle, color = C.dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp).testTag("profile-handle"))
                }
                extra()
            }
        }
        // Avatar resting on the banner's lower edge; shrinks toward its bottom-left corner while collapsing.
        Box(Modifier.padding(start = HeroMetrics.Gutter).windowInsetsPadding(WindowInsets.statusBars).padding(top = bannerHeight - avatarSize / 2 - ring)
            .graphicsLayer {
                val s = 1f - 0.35f * progress
                scaleX = s; scaleY = s; alpha = (1f - progress * 1.4f).coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(0f, 1f)
            }
            .size(avatarSize + ring * 2).clip(CircleShape).background(C.bg).padding(ring).clip(CircleShape).testTag("profile-avatar")) { avatar() }
    }
}

@Composable
private fun DefaultBanner() {
    val glow = C.glow
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(glow.copy(alpha = glow.alpha * 0.9f), Color.Transparent),
        start = Offset(0f, 0f), end = Offset(900f, 420f))))
}

/**
 * Slim bar: back + title (fades in once the name has scrolled under it) + actions. Background goes from transparent
 * (over the banner) to solid canvas by 30 % of the collapse, with a hairline when fully collapsed. The title is not
 * composed while invisible, so screen readers never read the name twice.
 */
@Composable
fun CollapsingBar(
    progress: Float,
    title: String,
    subtitle: String? = null,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val titleAlpha = ((progress - 0.55f) / 0.45f).coerceIn(0f, 1f)
    // Solid by 30 % of the collapse: until then only the banner is under the bar, so nothing ever ghosts through it.
    val solid = (progress / 0.3f).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().drawWithContent {
        drawRect(C.bg, alpha = solid)
        drawRect(C.glass, alpha = solid)
        drawContent()
        if (progress >= 0.99f) drawRect(C.glassBorder, topLeft = Offset(0f, size.height - 1f), size = androidx.compose.ui.geometry.Size(size.width, 1f))
    }) {
        Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (navigation != null) { navigation(); Spacer(Modifier.width(8.dp)) }
            Column(Modifier.weight(1f).graphicsLayer { alpha = titleAlpha; translationY = (1f - titleAlpha) * 12f }) {
                if (titleAlpha > 0f) {
                Text(title, color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("bar-title"))
                if (subtitle != null) Text(subtitle, color = C.dim, style = heroTextStyle(13.sp, FontWeight.Medium), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("bar-subtitle"))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

/** 36 dp round translucent button for the bar / banner (X header icons). */
@Composable
fun BarIconButton(onClick: () -> Unit, contentDescription: String, modifier: Modifier = Modifier, icon: @Composable () -> Unit) {
    Box(modifier.size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.42f)).border(1.dp, C.glassBorder, CircleShape)
        .semantics { this.contentDescription = contentDescription }
        .pressable { onClick() }, contentAlignment = Alignment.Center) { icon() }
}
