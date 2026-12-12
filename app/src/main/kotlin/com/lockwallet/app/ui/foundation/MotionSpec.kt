package com.lockwallet.app.ui.foundation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.Motion
import kotlinx.coroutines.delay

/**
 * One motion language for the whole app (X / Phantom feel: quick, soft landing, no bounce on content).
 *
 * Rules
 *  1. Content never bounces. Only small floating chrome (pill bar selection, toggles) may overshoot slightly.
 *  2. Durations: micro 120 ms (press, colour), short 200 ms (fades, chips), medium 280 ms (screens, sheets),
 *     long 380 ms (hero shared bounds). Nothing user-blocking lasts longer than [LONG].
 *  3. Screen push: the new screen slides in 8 % of the width and fades; the old one drifts 4 % the other way and
 *     fades out underneath. Nothing ever slides fully across the screen or over the content of another screen.
 *  4. Values (balances, amounts): cross-fade with a 6 % vertical drift in the direction of change. The text is a
 *     single node so the number can never be laid out in pieces mid-animation.
 *  5. Shared element (avatar / balance moving between Home, Profile and the collapsing bar): the element is drawn
 *     once, in exactly one place at a time, by [com.lockwallet.app.ui.foundation.CollapsingHeaderScaffold] or a
 *     `SharedTransitionLayout` keyed by [SharedKeys]; it morphs bounds with [bounds] and never leaves its parent's
 *     clip, so it can not cover the list below it.
 *  6. Reduced motion ([Motion.reduced]: "Animations" off or the system removed animations): every spec snaps,
 *     loops show a still frame and entrances start where they end.
 *  7. Direction follows the reading direction: in RTL languages forward pushes come from the left.
 */
/**
 * Motion language for screens and values. Every spring and fade below
 * delegates to [Motion] — the single source of truth in Theme.kt — so the
 * two systems can no longer drift apart (they used to agree only by
 * comment: `soft = content`, `smooth = settle`, `bouncy = chrome`, while
 * `fade` was 240 ms here against 200/120 ms there, and shared-element
 * bounds used 0.82/340 in App.kt against 0.95/420 here). The transforms
 * ([push], [pop], [tab], [value], [mode], [sheetEnter], [sheetExit]) live
 * here because they are screen/value choreography, not raw specs.
 */
object LwMotion {
    // Durations mirror Motion's constants; kept as consts for call sites that use them as values.
    const val MICRO = Motion.MICRO
    const val SHORT = Motion.SHORT
    const val MEDIUM = Motion.MEDIUM
    const val LONG = Motion.LONG

    /** Material 3 emphasized decelerate: fast start, long soft landing. */
    val EmphasizedDecelerate get() = Motion.Decelerate
    val EmphasizedAccelerate get() = Motion.EmphasizedAccelerate
    val Standard get() = Motion.Emphasized

    /** Critically damped, quick: layout, size, offsets of content. Never overshoots. */
    fun <T> content(): FiniteAnimationSpec<T> = Motion.content()
    /** Slightly softer, still no overshoot: sheets, collapsing header settle. */
    fun <T> settle(): FiniteAnimationSpec<T> = Motion.settle()
    /** Chrome only (pill selection, switches): a hint of life. */
    fun <T> chrome(): FiniteAnimationSpec<T> = Motion.chrome()
    /** Morphing shared bounds (avatar, balance). */
    fun <T> bounds(): FiniteAnimationSpec<T> = Motion.bounds()

    fun <T> fadeIn(ms: Int = SHORT): FiniteAnimationSpec<T> = Motion.fadeIn(ms)
    fun <T> fadeOut(ms: Int = MICRO): FiniteAnimationSpec<T> = Motion.fadeOut(ms)

    private val dir: Int get() = if (I18n.lang.isRtl) -1 else 1

    /** Forward screen push (rule 3), mirrored in RTL (rule 7). */
    fun push(): ContentTransform {
        val d = dir
        return (slideInHorizontally(content<IntOffset>()) { d * (it * 0.08f).toInt() } + fadeIn(fadeIn(MEDIUM))) togetherWith
            (slideOutHorizontally(content<IntOffset>()) { -d * (it * 0.04f).toInt() } + fadeOut(fadeOut(SHORT)))
    }

    /** Back navigation: mirror of [push]. */
    fun pop(): ContentTransform {
        val d = dir
        return (slideInHorizontally(content<IntOffset>()) { -d * (it * 0.04f).toInt() } + fadeIn(fadeIn(MEDIUM))) togetherWith
            (slideOutHorizontally(content<IntOffset>()) { d * (it * 0.08f).toInt() } + fadeOut(fadeOut(SHORT)))
    }

    /** One step forward or back in a stepped flow (quiz, PIN create/confirm):
     * the same push/pop as screen navigation, not a 1/3-width slide. */
    fun step(forward: Boolean): ContentTransform = if (forward) push() else pop()

    /** Tab switch: pure cross-fade with a tiny scale, no lateral movement (X / Phantom tabs). */
    fun tab(): ContentTransform =
        (fadeIn(fadeIn(SHORT)) + scaleIn(content(), initialScale = 0.985f)) togetherWith fadeOut(fadeOut(MICRO))

    /** Value change (rule 4). [up] = the value grew. */
    fun value(up: Boolean): ContentTransform {
        val enter: EnterTransition = slideInVertically(content<IntOffset>()) { h -> if (up) (h * 0.06f).toInt() else -(h * 0.06f).toInt() } + fadeIn(fadeIn(SHORT))
        val exit: ExitTransition = slideOutVertically(content<IntOffset>()) { h -> if (up) -(h * 0.06f).toInt() else (h * 0.06f).toInt() } + fadeOut(fadeOut(MICRO))
        return ContentTransform(enter, exit, 0f, SizeTransform(clip = false) { _, _ -> content<IntSize>() })
    }

    /** Mode change of a block (loading → value, hidden ↔ shown): fade + 2 % scale from the start edge. */
    fun mode(): ContentTransform = ContentTransform(
        fadeIn(fadeIn(SHORT)) + scaleIn(content(), initialScale = 0.98f, transformOrigin = TransformOrigin(0f, 0.5f)),
        fadeOut(fadeOut(MICRO)) + scaleOut(content(), targetScale = 0.98f, transformOrigin = TransformOrigin(0f, 0.5f)),
        0f,
        SizeTransform(clip = false) { _, _ -> content<IntSize>() },
    )

    /** In-window sheet enter and exit (the only sheet spec; used by SheetHost). Rises from half its height with a
     * slight scale from the bottom edge; leaves fully downwards so a dragged sheet continues the gesture. */
    fun sheetEnter(): EnterTransition =
        slideInVertically(settle<IntOffset>()) { it / 2 } + fadeIn(fadeIn(SHORT)) +
            scaleIn(content(), initialScale = 0.96f, transformOrigin = TransformOrigin(0.5f, 1f))
    fun sheetExit(): ExitTransition = slideOutVertically(settle<IntOffset>()) { it } + fadeOut(fadeOut(SHORT))

    /** Inline block appearing in a column (errors, details, advanced options): grows from the top and fades. */
    fun reveal(): EnterTransition = expandVertically(content(), expandFrom = Alignment.Top) + fadeIn(fadeIn(SHORT))
    fun conceal(): ExitTransition = shrinkVertically(content(), shrinkTowards = Alignment.Top) + fadeOut(fadeOut(MICRO))

    /** Small glyph or badge appearing in place (check marks, status icons): chrome spring from 60 %. */
    fun popIn(): EnterTransition = scaleIn(chrome(), initialScale = 0.6f) + fadeIn(fadeIn(MICRO))
    fun popOut(): ExitTransition = scaleOut(content(), targetScale = 0.8f) + fadeOut(fadeOut(MICRO))
}

/**
 * Entrance progress 0 → 1 for a block that appears with its screen or when [key] changes. Starts at 1 (no
 * movement) when motion is reduced; otherwise waits [delayMs] (use [Motion.stagger]) and settles without overshoot.
 * Single node, no duplicated content: safe for tagged blocks.
 */
@Composable
fun rememberAppear(key: Any? = Unit, delayMs: Long = 0L): Animatable<Float, AnimationVector1D> {
    val a = remember(key) { Animatable(if (Motion.reduced) 1f else 0f) }
    LaunchedEffect(a) {
        if (a.value < 1f) {
            if (delayMs > 0) delay(delayMs)
            a.animateTo(1f, Motion.settle())
        }
    }
    return a
}

/** Fades in and rises by [rise] as [progress] goes 0 → 1 (pairs with [rememberAppear]). Drawing only. */
fun Modifier.appear(progress: Animatable<Float, AnimationVector1D>, rise: Dp = 10.dp, scaleFrom: Float = 1f): Modifier =
    graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * rise.toPx()
        if (scaleFrom != 1f) { val k = scaleFrom + (1f - scaleFrom) * p; scaleX = k; scaleY = k }
    }

/**
 * Horizontal "no" shake whenever [trigger] changes to a value for which [active] is true (wrong PIN, rejected
 * input). Decaying, 270 ms in total, symmetric so it reads the same in RTL; skipped when motion is reduced.
 */
fun Modifier.shake(trigger: Any?, active: Boolean = trigger != null, amplitude: Dp = 8.dp): Modifier = composed {
    val x = remember { Animatable(0f) }
    val px = with(LocalDensity.current) { amplitude.toPx() }
    LaunchedEffect(trigger) {
        if (!active || Motion.reduced) { x.snapTo(0f); return@LaunchedEffect }
        for (f in floatArrayOf(1f, -0.85f, 0.6f, -0.35f, 0.15f, 0f)) x.animateTo(f * px, Motion.fade(45))
    }
    graphicsLayer { translationX = x.value }
}

/** Keys for shared-element transitions between screens; one key = one visual element. */
object SharedKeys {
    const val AVATAR = "lw-avatar"
    const val BALANCE = "lw-balance"
    const val ACCOUNT_NAME = "lw-account-name"
    fun asset(mint: String) = "lw-asset-$mint"
}

/** Convenience for `AnimatedContent(transitionSpec = { valueTransition(initialState, targetState) })`. */
fun <S : Comparable<S>> AnimatedContentTransitionScope<S>.valueTransition(): ContentTransform =
    LwMotion.value(targetState >= initialState)
