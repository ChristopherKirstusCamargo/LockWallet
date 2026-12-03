package com.lockwallet.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text

/** Height of the profile banner below the status bar. Kept short so the profile never eats half the screen. */
private val BANNER = 112.dp
private val AVATAR_RING = 4.dp
/** How far the avatar sinks into the banner (half of an 84 dp avatar plus its ring). */
private val OVERLAP = 46.dp

/**
 * X-style profile: a short banner (the user's own photo, blurred and dimmed; otherwise a soft monochrome wash), the
 * avatar sitting on its lower edge with a ring of canvas colour, round actions on the right, then the content. The
 * banner scrolls away with a light parallax and a slim glass bar with the name fades in — nothing slides over the
 * content and nothing animates across the screen.
 */
@Composable
fun ProfileScaffold(
    title: String,
    onBack: () -> Unit,
    photoPath: String?,
    photoRevision: Int,
    avatar: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler { onBack() }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val gutter = Space.gutter()
    val collapsePx = with(density) { (BANNER - 8.dp).toPx() }
    val progress = (scroll.value / collapsePx).coerceIn(0f, 1f)
    val bar by animateFloatAsState(if (progress >= 0.98f) 1f else 0f, Motion.fade(180), label = "profileBar")
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).navigationBarsPadding().padding(bottom = 28.dp)) {
            Box(Modifier.fillMaxWidth().height(top + BANNER).clip(androidx.compose.ui.graphics.RectangleShape)
                .graphicsLayer { translationY = scroll.value * 0.45f; alpha = 1f - progress * 0.6f }) {
                ProfileBanner(photoPath, photoRevision)
            }
            // Avatar row: drawn OVERLAP higher than its slot, so it straddles the banner edge without leaving a gap.
            val overlapPx = with(density) { OVERLAP.roundToPx() }
            Row(Modifier.fillMaxWidth().padding(horizontal = gutter).layout { m, cs ->
                val pl = m.measure(cs)
                layout(pl.width, (pl.height - overlapPx).coerceAtLeast(0)) { pl.place(0, -overlapPx) }
            }, verticalAlignment = Alignment.Bottom) {
                Box(Modifier.clip(CircleShape).background(C.bg).padding(AVATAR_RING)) { avatar() }
                Spacer(Modifier.weight(1f))
                Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = gutter).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        }
        // Fixed top bar: back stays reachable; the name joins it on a glass strip once the banner has scrolled away.
        Box(Modifier.fillMaxWidth().graphicsLayer { alpha = 1f }.then(if (bar > 0f) Modifier.background(C.bg.copy(alpha = 0.86f * bar)) else Modifier)
            .padding(top = top).heightIn(min = 56.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircleButton(Ic.BACK, S.BACK, size = 40.dp, tag = "back", onClick = onBack)
                Spacer(Modifier.width(12.dp))
                Text(title, color = C.text.copy(alpha = bar), fontSize = Type.bar, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
            }
            if (bar > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp).background(C.hairline.copy(alpha = bar)))
        }
    }
}

/** Banner: the profile photo blurred and dimmed (motion only if the photo is animated and animations are on). */
@Composable
private fun ProfileBanner(photoPath: String?, photoRevision: Int) {
    val pic = rememberProfilePicture(photoPath, null, photoRevision, 160.dp)
    val bg = C.bg
    val tone = C.surfaceHi
    val glow = C.glow
    Box(Modifier.fillMaxSize().background(tone)) {
        if (pic != null) {
            Box(Modifier.fillMaxSize().then(if (Fx.blurSupported) Modifier.blur(28.dp) else Modifier).graphicsLayer { scaleX = 1.25f; scaleY = 1.25f }) {
                ProfilePictureView(pic)
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.10f), bg.copy(alpha = 0.55f)))))
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.linearGradient(listOf(tone, bg), start = Offset(0f, 0f), end = Offset(size.width, size.height)))
                drawCircle(Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset(size.width * 0.82f, size.height * 0.1f), radius = size.width * 0.6f),
                    radius = size.width * 0.6f, center = Offset(size.width * 0.82f, size.height * 0.1f))
                // Fine diagonal hairlines: a quiet texture, never a pattern that competes with the avatar.
                val step = 14.dp.toPx(); var x = -size.height
                val line = glow.copy(alpha = glow.alpha * 0.35f)
                while (x < size.width) { drawLine(line, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 1f); x += step }
            }
        }
    }
}
