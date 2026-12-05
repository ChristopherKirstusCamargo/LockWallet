package com.lockwallet.app.ui.foundation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.lockwallet.app.ui.Motion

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
 *  6. "Animações" off ([Motion.enabled] = false): every spec snaps.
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

    /** Forward screen push (rule 3). */
    fun push(): ContentTransform =
        (slideInHorizontally(content<IntOffset>()) { (it * 0.08f).toInt() } + fadeIn(fadeIn(MEDIUM))) togetherWith
            (slideOutHorizontally(content<IntOffset>()) { -(it * 0.04f).toInt() } + fadeOut(fadeOut(SHORT)))

    /** Back navigation: mirror of [push]. */
    fun pop(): ContentTransform =
        (slideInHorizontally(content<IntOffset>()) { -(it * 0.04f).toInt() } + fadeIn(fadeIn(MEDIUM))) togetherWith
            (slideOutHorizontally(content<IntOffset>()) { (it * 0.08f).toInt() } + fadeOut(fadeOut(SHORT)))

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

    /** Bottom sheet / dialog enter and exit. */
    fun sheetEnter(): EnterTransition = slideInVertically(settle<IntOffset>()) { it / 3 } + fadeIn(fadeIn(SHORT))
    fun sheetExit(): ExitTransition = slideOutVertically(settle<IntOffset>()) { it / 3 } + fadeOut(fadeOut(MICRO))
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
