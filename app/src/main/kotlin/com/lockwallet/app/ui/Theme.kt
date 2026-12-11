package com.lockwallet.app.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Owner rules (design 3.0, "gourmet"): exactly two monochrome themes — white-on-black and black-on-white — equally
 * polished, with layered glass and a soft frosted "wool" grain. The only hues in the app are green/red for price
 * change. Status is told by icon + words, never colour.
 */
class Palette(
    val bg: Color, val text: Color, val dim: Color, val faint: Color, val glass: Color, val glassStrong: Color,
    val glassBorder: Color, val glow: Color, val scrim: Color, val up: Color, val down: Color,
    /** Top-edge highlight of glass (light catching the rim) and the bottom rim. */
    val edgeHi: Color, val edgeLo: Color,
    /** Soft vertical sheen inside glass (top) and the frosted grain strength. */
    val sheen: Color, val grain: Float,
    /** Solid content surface (grouped lists, cards) and the hairline that separates rows: flat, no rim, no sheen. */
    val surface: Color = Color(0xFF0F0F11), val hairline: Color = Color(0xFF1E1E21),
    /** Pressed / selected state of a surface row. */
    val surfaceHi: Color = Color(0xFF19191C),
)

// Liquid glass: one shared material (glass()), thin fills, sheets and the pill at ~72% over a real blurred backdrop, crisper rims so the
// edges still read. Contrast is pinned by GlassContrastTest (text ≥ 7:1 even over the opposite colour behind a sheet).
internal val Dark = Palette(
    bg = Color(0xFF000000), text = Color(0xFFFFFFFF), dim = Color(0xFF9A9AA0), faint = Color(0xFF2C2C2E),
    glass = Color(0x0DFFFFFF), glassStrong = Color(0xB40C0C0E), glassBorder = Color(0x1FFFFFFF), glow = Color(0x2EFFFFFF),
    scrim = Color(0x8C000000), up = Color(0xFF34C759), down = Color(0xFFFF453A),
    edgeHi = Color(0x40FFFFFF), edgeLo = Color(0x0FFFFFFF), sheen = Color(0x0FFFFFFF), grain = 0.03f,
    surface = Color(0xFF0F0F11), hairline = Color(0xFF1E1E21), surfaceHi = Color(0xFF1A1A1D),
)
internal val Light = Palette(
    bg = Color(0xFFFFFFFF), text = Color(0xFF000000), dim = Color(0xFF58585D), faint = Color(0xFFD1D1D6),
    glass = Color(0x08000000), glassStrong = Color(0xB8F8F8FA), glassBorder = Color(0x1A000000), glow = Color(0x1C000000),
    scrim = Color(0x5C000000), up = Color(0xFF1C7A35), down = Color(0xFFD70015),
    edgeHi = Color(0x14000000), edgeLo = Color(0x1F000000), sheen = Color(0x80FFFFFF), grain = 0.025f,
    surface = Color(0xFFF3F3F5), hairline = Color(0xFFE5E5EA), surfaceHi = Color(0xFFEAEAEE),
)

object C {
    /** Selected theme (source of truth; persisted by the controller). */
    var dark by mutableStateOf(true)
    /** 1 = dark, 0 = light; animated by [LockTheme] so a theme switch cross-fades every colour instead of snapping. */
    internal var mix by mutableFloatStateOf(1f)
    private fun pick(f: Palette.() -> Color): Color {
        val m = mix
        return if (m >= 1f) Dark.f() else if (m <= 0f) Light.f() else lerp(Light.f(), Dark.f(), m)
    }
    val bg get() = pick { bg }
    val text get() = pick { text }
    val dim get() = pick { dim }
    val faint get() = pick { faint }
    val glass get() = pick { glass }
    val glassStrong get() = pick { glassStrong }
    val glassBorder get() = pick { glassBorder }
    val glow get() = pick { glow }
    val scrim get() = pick { scrim }
    val edgeHi get() = pick { edgeHi }
    val edgeLo get() = pick { edgeLo }
    val sheen get() = pick { sheen }
    val surface get() = pick { surface }
    val surfaceHi get() = pick { surfaceHi }
    val hairline get() = pick { hairline }
    val grain: Float get() = Light.grain + (Dark.grain - Light.grain) * mix
    /** Price change only. */
    val up get() = pick { up }
    val down get() = pick { down }
    /** Monochrome aliases kept for call sites that name intent. */
    val accent get() = text
    val ok get() = text
    val warn get() = text
    val risk get() = text
    val line get() = hairline
}

/**
 * Shared motion — the single source of truth for the whole app.
 *
 * `LwMotion` (foundation/MotionSpec.kt) delegates to this object for every
 * spring and fade, so a curve can no longer be changed in one place and
 * silently diverge in the other. Durations are the documented language:
 * micro 120 ms (press, colour), short 200 ms (fades, chips), medium 280 ms
 * (screens, sheets), long 380 ms (hero shared bounds). Nothing user-blocking
 * lasts longer than [LONG], and content never bounces — only small floating
 * chrome (pill selection, toggles) may overshoot slightly ([chrome]).
 *
 * Fades: the canonical pair is [fadeIn] (200 ms, decelerate) / [fadeOut]
 * (120 ms, accelerate). [fade] (default 240 ms, emphasized) is kept only for
 * the call sites that already pass an explicit duration; new code should use
 * [fadeIn]/[fadeOut] so enter and exit stay a matched pair.
 */
object Motion {
    /** User preference "Animações": off ⇒ every transition snaps (no movement, no fades). */
    var enabled = true
    /** System "Remove animations" (animator duration scale 0). Refreshed by the activity on create/resume. */
    @Volatile var systemOff = false
    /**
     * Reduced motion: the user preference is off or the system removed animations. Every spec below snaps, loops
     * (shimmer, spin, sweeps) render a still frame and staggered entrances start at their final state.
     */
    val reduced: Boolean get() = !enabled || systemOff
    /** Stagger delay for the [index]-th item of an entrance (capped so long lists never wait). 0 when [reduced]. */
    fun stagger(index: Int, stepMs: Long = 36L, max: Int = 6): Long = if (reduced) 0L else stepMs * index.coerceIn(0, max)
    const val MICRO = 120
    const val SHORT = 200
    const val MEDIUM = 280
    const val LONG = 380
    /** Material "emphasized" curve: quick start, long soft landing. */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    /** Exit curve: a fade-out starts fast and is gone before the eye follows it. */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    private fun <T> sp(d: Float, k: Float): FiniteAnimationSpec<T> = if (!reduced) androidx.compose.animation.core.spring(dampingRatio = d, stiffness = k) else snap()
    fun <T> spring(dampingRatio: Float, stiffness: Float): FiniteAnimationSpec<T> = sp(dampingRatio, stiffness)
    /** Content (layout, size, offsets): critically damped, never overshoots. */
    fun <T> content(): FiniteAnimationSpec<T> = sp(1f, 520f)
    fun <T> soft(): FiniteAnimationSpec<T> = content()
    /** Settling (sheets, collapsing header): slightly softer, still no overshoot. */
    fun <T> settle(): FiniteAnimationSpec<T> = sp(1f, 380f)
    fun <T> smooth(): FiniteAnimationSpec<T> = settle()
    fun <T> digit(): FiniteAnimationSpec<T> = sp(0.84f, 320f)
    /** Small chrome only (pill selection, toggles): a hint of life. */
    fun <T> chrome(): FiniteAnimationSpec<T> = sp(0.82f, 600f)
    fun <T> bouncy(): FiniteAnimationSpec<T> = chrome()
    fun <T> snappy(): FiniteAnimationSpec<T> = sp(0.92f, Spring.StiffnessMediumLow)
    fun <T> gentle(): FiniteAnimationSpec<T> = sp(1f, 220f)
    /** Morphing shared bounds (avatar, balance): soft, almost no overshoot. */
    fun <T> bounds(): FiniteAnimationSpec<T> = sp(0.95f, 420f)
    fun <T> fade(ms: Int = 240): FiniteAnimationSpec<T> = if (!reduced) tween(ms, easing = Emphasized) else snap()
    fun <T> fadeIn(ms: Int = SHORT): FiniteAnimationSpec<T> = if (!reduced) tween(ms, easing = Decelerate) else snap()
    fun <T> fadeOut(ms: Int = MICRO): FiniteAnimationSpec<T> = if (!reduced) tween(ms, easing = EmphasizedAccelerate) else snap()
    /** Press: the surface sinks quickly and comes back with the chrome spring (pressable, keys, chips). */
    fun <T> press(): FiniteAnimationSpec<T> = sp(1f, 1400f)
    fun <T> release(): FiniteAnimationSpec<T> = chrome()
    /** Value change: cross-fade with a 6 % vertical drift in the direction of change, in a single text node. */
    const val VALUE_DRIFT = 0.06f
    /** Per-glyph odometer roll (inline numbers only, never a hero): 85 % of the glyph height. */
    const val DIGIT_ROLL = 0.85f
    /** One loading spin for the whole app (status orb, updater icon): 1200 ms per turn, linear.
     * The shimmer sweep (1600 ms, eased, with a pause) and the emblem sweep (9000 ms) are
     * deliberately slower and are not spins, so they keep their own specs. */
    const val SPIN_MS = 1200
    fun spin(): InfiniteRepeatableSpec<Float> = infiniteRepeatable(tween(SPIN_MS, easing = LinearEasing), RepeatMode.Restart)
    val slide: FiniteAnimationSpec<IntOffset> get() = content()
    val sheet: FiniteAnimationSpec<IntOffset> get() = settle()
}

/** Spacing scale (4-pt grid). */
object Space {
    val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp; val xxl = 32.dp
    /** Page gutter: tighter on narrow phones (≤ 360 dp) so content keeps its width. */
    @Composable fun gutter(): Dp = if (LocalConfiguration.current.screenWidthDp <= 360) 16.dp else 22.dp
}

/**
 * Corner radii. Four steps only, so nested surfaces read as one family: [sm] inner tiles and badges,
 * [md] list rows and inset surfaces, [lg] cards and groups, [xl] large tiles (keys, QR), [sheet] the top of a sheet.
 */
object Radius {
    val xs = 8.dp; val sm = 12.dp; val md = 16.dp; val lg = 22.dp; val xl = 28.dp; val sheet = 32.dp
}

/** Shapes built from [Radius] (allocated once). */
object LwShape {
    val sm = RoundedCornerShape(Radius.sm)
    val md = RoundedCornerShape(Radius.md)
    val lg = RoundedCornerShape(Radius.lg)
    val xl = RoundedCornerShape(Radius.xl)
    val sheet = RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet)
}

/** Type scale (sp). One place, so every screen uses the same rhythm; whole sp only. */
object Type {
    val display = 52.sp; val hero = 44.sp; val title = 28.sp; val titleCompact = 24.sp; val headline = 20.sp
    val body = 16.sp; val bodySmall = 15.sp; val meta = 14.sp; val caption = 13.sp; val label = 13.sp; val small = 12.sp; val micro = 11.sp
    /** Top bar title (X style: bold, one line, next to the back button). */
    val bar = 19.sp
}

/** Visual effects capability. RenderEffect blur needs API 31 (our minSdk); otherwise a denser scrim stands in. */
object Fx {
    val blurSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    /** Backdrop blur radius for content behind sheets, menus and the drawer. */
    val backdrop = 32.dp
}

/** Blur that degrades gracefully: no-op (and no cost) at 0 or where RenderEffect is missing. */
fun Modifier.softBlur(radius: Dp): Modifier = if (!Fx.blurSupported || radius <= 0.5.dp) this else this.blur(radius)

// ---------------------------------------------------------------------------------------------------- wool grain

/**
 * Frosted "wool" grain: a tiny tileable noise texture (96×96, fixed seed, built once — < 1 ms) drawn at a few percent
 * alpha over glass, which gives the surfaces a soft felt/frosted feel instead of flat plastic.
 */
internal object Wool {
    private const val N = 96
    val bitmap: ImageBitmap by lazy {
        val px = IntArray(N * N)
        var s = 0x2545F491L
        for (i in px.indices) {
            s = s xor (s shl 13); s = s xor (s ushr 7); s = s xor (s shl 17)
            val v = ((s ushr 24) and 0xFF).toInt()
            // Soft distribution around mid-grey (sum of two samples): fewer harsh specks.
            val w = ((v + ((s ushr 40) and 0xFF).toInt()) / 2)
            px[i] = (0xFF shl 24) or (w shl 16) or (w shl 8) or w
        }
        android.graphics.Bitmap.createBitmap(px, N, N, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    val brush: ShaderBrush by lazy { ShaderBrush(ImageShader(bitmap, TileMode.Repeated, TileMode.Repeated)) }
}

/** Flat content surface: solid, no rim, no sheen (grouped lists, cards, icon bubbles). Glass is for floating chrome only. */
fun Modifier.surface(shape: Shape = LwShape.lg, hi: Boolean = false): Modifier =
    this.clip(shape).background(if (hi) C.surfaceHi else C.surface)

/**
 * Layered glass: translucent fill → soft top sheen → frosted grain → rim light (bright top edge fading to a faint
 * bottom edge). Everything is cached per size with drawWithCache: no allocation per frame.
 */
fun Modifier.glass(shape: Shape = LwShape.lg, strong: Boolean = false): Modifier {
    // Strong glass (sheets/menus) is see-through only where the content behind is really blurred; otherwise near-opaque.
    val fill = if (strong) C.glassStrong.let { if (Fx.blurSupported) it else it.copy(alpha = maxOf(it.alpha, 0.985f)) } else C.glass
    val sheen = C.sheen; val hi = C.edgeHi; val lo = C.edgeLo; val grain = C.grain
    return this.clip(shape).drawWithCache {
        val outline: Outline = shape.createOutline(size, layoutDirection, this)
        val sheenBrush = Brush.verticalGradient(0f to sheen, 0.55f to Color.Transparent, startY = 0f, endY = size.height)
        val rim = Brush.verticalGradient(listOf(hi, lo), startY = 0f, endY = size.height)
        // Liquid-glass specular: a soft light pool near the top-left edge, as if the pane caught the light.
        val spec = Brush.radialGradient(listOf(sheen, Color.Transparent), center = Offset(size.width * 0.18f, 0f),
            radius = maxOf(size.width, size.height) * 0.75f)
        val stroke = Stroke(width = 1.dp.toPx())
        val hair = Stroke(width = 0.75.dp.toPx())
        val inset = 1.5.dp.toPx()
        val innerOutline = shape.createOutline(androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2), layoutDirection, this)
        val innerRim = Brush.verticalGradient(listOf(hi.copy(alpha = hi.alpha * 0.45f), Color.Transparent, lo.copy(alpha = lo.alpha * 0.6f)), startY = 0f, endY = size.height)
        val depth = Brush.verticalGradient(0.6f to Color.Transparent, 1f to lo.copy(alpha = lo.alpha * 0.8f), startY = 0f, endY = size.height)
        onDrawBehind {
            drawOutline(outline, fill)
            drawOutline(outline, spec, alpha = 0.6f)
            drawOutline(outline, sheenBrush)
            drawOutline(outline, Wool.brush, alpha = grain)
            // Soft depth: the lower edge of the pane is a touch denser, as if the glass had thickness.
            drawOutline(outline, depth)
            drawOutline(outline, rim, style = stroke)
            // Inner border: a second, fainter rim 1 dp inside the edge (the "double edge" of thick glass).
            if (size.width > inset * 4 && size.height > inset * 4) translate(inset, inset) { drawOutline(innerOutline, innerRim, style = hair) }
        }
    }
}

/**
 * Canvas: pure black (or white) like X and Phantom, with one faint light pool high on the screen so floating glass
 * (pill, top bar, sheets) still has something to refract. Content itself sits flat on the canvas.
 */
@Composable
fun AmbientBackground() {
    val glow = C.glow
    val bg = C.bg
    val m = Modifier.fillMaxSize().background(bg)
    Canvas(if (Fx.blurSupported) m.blur(120.dp) else m) {
        fun orb(c: Color, r: Float, at: Offset) =
            drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), center = at, radius = r), radius = r, center = at)
        orb(glow.copy(alpha = glow.alpha * 0.55f), size.minDimension * 0.70f, Offset(size.width * 0.10f, -size.height * 0.02f))
        orb(glow.copy(alpha = glow.alpha * 0.22f), size.minDimension * 0.55f, Offset(size.width * 1.0f, size.height * 0.98f))
    }
}

/** Haptic vocabulary (respects the user's "Vibração" setting). */
enum class Haptic { TICK, CONFIRM, REJECT, PRESS, SOFT }

val LocalHaptics = staticCompositionLocalOf<(Haptic) -> Unit> { {} }

@Composable
fun rememberHapticPerformer(enabled: () -> Boolean): (Haptic) -> Unit {
    val view = LocalView.current
    return { h ->
        if (enabled()) view.performHapticFeedback(when (h) {
            Haptic.TICK -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.CONFIRM -> HapticFeedbackConstants.CONFIRM
            Haptic.REJECT -> HapticFeedbackConstants.REJECT
            Haptic.PRESS -> HapticFeedbackConstants.CONTEXT_CLICK
            Haptic.SOFT -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        })
    }
}

@Composable
fun LockTheme(haptics: (Haptic) -> Unit = {}, content: @Composable () -> Unit) {
    // Theme cross-fade (LONG = 380 ms, emphasized): the documented ceiling — nothing
    // user-blocking lasts longer than LONG. Starts at the current theme: no flash on launch or in tests.
    val target = if (C.dark) 1f else 0f
    val anim = remember { Animatable(target) }
    LaunchedEffect(target) { C.mix = anim.value; anim.animateTo(target, if (!Motion.reduced) tween(Motion.LONG, easing = Motion.Emphasized) else snap()) { C.mix = value } }
    val dir = I18n.lang.layoutDirection
    MaterialTheme(
        colorScheme = if (C.dark) darkColorScheme(primary = C.text, onPrimary = C.bg, background = C.bg, surface = C.bg, onSurface = C.text,
            onBackground = C.text, outline = C.glassBorder, surfaceVariant = C.glass)
        else lightColorScheme(primary = C.text, onPrimary = C.bg, background = C.bg, surface = C.bg, onSurface = C.text,
            onBackground = C.text, outline = C.glassBorder, surfaceVariant = C.glass),
    ) {
        CompositionLocalProvider(
            LocalHaptics provides haptics,
            androidx.compose.ui.platform.LocalLayoutDirection provides dir,
            content = content,
        )
    }
}

// ---------------------------------------------------------------------------------------------- backdrop blur

/**
 * Real backdrop blur for floating glass ("Liquid Glass"). The content under a floating pane is recorded into a
 * graphics layer during its normal draw pass, and the region under each registered pane is drawn again through a
 * RenderEffect blur (API 31+, our minSdk), clipped to the pane's shape. Panes then draw their translucent glass on
 * top. Because the blurred copy is produced in the same pass as the content, it is never stale.
 */
class Backdrop {
    /** Pane bounds in root coordinates and corner radius in px. */
    internal var panes by mutableStateOf<Map<String, Pair<androidx.compose.ui.geometry.Rect, Float>>>(emptyMap())
    internal var origin = Offset.Zero
}

@Composable
fun Modifier.backdropSource(b: Backdrop, radius: Dp = 24.dp): Modifier {
    if (!Fx.blurSupported) return this
    val content = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val blurred = androidx.compose.ui.graphics.rememberGraphicsLayer()
    return this.onGloballyPositioned { b.origin = it.positionInRoot() }.drawWithContent {
        content.record { this@drawWithContent.drawContent() }
        drawLayer(content)
        val r = radius.toPx()
        blurred.renderEffect = androidx.compose.ui.graphics.BlurEffect(r, r, TileMode.Clamp)
        for ((rect, corner) in b.panes.values) {
            val local = rect.translate(-b.origin)
            if (local.width <= 0f || local.height <= 0f) continue
            blurred.record(androidx.compose.ui.unit.IntSize(local.width.toInt(), local.height.toInt())) {
                translate(-local.left, -local.top) { drawLayer(content) }
            }
            val path = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(local, androidx.compose.ui.geometry.CornerRadius(corner, corner)))
            }
            clipPath(path) { translate(local.left, local.top) { drawLayer(blurred) } }
        }
    }
}

/** Registers this pane so [backdropSource] blurs what is under it. */
@Composable
fun Modifier.backdropPane(b: Backdrop, key: String, corner: Dp): Modifier {
    val px = with(LocalDensity.current) { corner.toPx() }
    return this.onGloballyPositioned {
        val entry = it.boundsInRoot() to px
        if (b.panes[key] != entry) b.panes = b.panes + (key to entry)
    }
}
