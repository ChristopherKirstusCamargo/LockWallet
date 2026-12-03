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
private val BANNER = 104.dp

/**
 * X-style profile on the R4 foundation [com.lockwallet.app.ui.foundation.CollapsingHeaderScaffold]: a short banner
 * (the user's own photo, blurred and dimmed; otherwise a quiet monochrome wash), the avatar resting on its lower edge,
 * round actions on the right, then name, handle and [extra]. Scrolling first collapses the header into a slim bar
 * (back + name); the content always starts below the header, so nothing ever slides over it or across the screen.
 */
@Composable
fun ProfileScaffold(
    title: String,
    handle: String?,
    onBack: () -> Unit,
    photoPath: String?,
    photoRevision: Int,
    avatar: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    extra: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler { onBack() }
    val gutter = Space.gutter()
    com.lockwallet.app.ui.foundation.CollapsingHeaderScaffold(
        modifier = Modifier.imePadding(),
        header = { progress ->
            com.lockwallet.app.ui.foundation.ProfileHeader(
                progress = progress, name = title, handle = handle, bannerHeight = BANNER, avatarSize = 72.dp,
                banner = { ProfileBanner(photoPath, photoRevision) }, avatar = avatar, actions = actions, extra = extra,
            )
        },
        bar = { progress ->
            com.lockwallet.app.ui.foundation.CollapsingBar(progress, title, navigation = {
                CircleButton(Ic.BACK, S.BACK, size = 40.dp, tag = "back", onClick = onBack)
            })
        },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = gutter).padding(top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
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
