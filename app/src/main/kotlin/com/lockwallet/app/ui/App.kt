package com.lockwallet.app.ui

import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import com.lockwallet.app.AppController
import com.lockwallet.app.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Platform hooks installed by the activity (documents, clipboard, links). */
class Platform(
    val openDocument: (onBytes: (ByteArray?) -> Unit) -> Unit,
    val createDocument: (fileName: String) -> Unit,
    val copyAddress: (String) -> Unit,
    /**
     * Copy a confidential (shielded) address: the clip is marked sensitive
     * (`ClipDescription.EXTRA_IS_SENSITIVE`, M-46) so the system and keyboards treat it as
     * secret material. Defaults to [copyAddress] (tests / public-address callers).
     */
    val copySensitiveAddress: (String) -> Unit = copyAddress,
    val openUrl: (String) -> Unit = {},
    val paste: () -> String? = { null },
    /** Paste a secret (recovery phrase/key): returns the text and wipes the clipboard. */
    val pasteSecret: () -> String? = paste,
    val haptics: () -> Boolean = { true },
    /** System Photo Picker only; returns bounded bytes, never a filesystem or network location. */
    val pickProfilePhoto: ((walletId: String, onBytes: (ByteArray?) -> Unit) -> Unit) = { _, callback -> callback(null) },
)

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Shared-element morph between screens (e.g. a token's logo flies from the list into its detail header). */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.shared(key: String): Modifier {
    val s = LocalSharedScope.current ?: return this
    val a = LocalAnimScope.current ?: return this
    return with(s) {
        // Shared bounds use the canonical Motion.bounds() (0.95/420), the same
        // spec LwMotion.bounds() delegates to — the old 0.82/340 spring here
        // morphed shared elements with a different feel than every other bounds.
        this@shared.sharedElement(rememberSharedContentState(key), a,
            boundsTransform = { _: Rect, _: Rect -> Motion.bounds() })
    }
}

/** Navigation depth: forward = slide in from the right, back = from the left. */
private fun depth(s: Screen): Int = when (s) {
    Screen.Home, Screen.Lock -> 0
    Screen.Review, Screen.LightningReview, Screen.Quiz, Screen.Name, Screen.ShowPhrase -> 3
    is Screen.TxStatus, Screen.PinCreate, Screen.BioChoice -> 4
    is Screen.Authorize -> 5
    Screen.Warning, is Screen.RestoreInput, Screen.Length -> 2
    is Screen.Send, is Screen.LightningSend, is Screen.Token, is Screen.StakeAccount -> 1
    else -> 1
}

/** Which screens may render while the vault is locked. Everything else shows the lock screen instead. */
private fun allowedWhileLocked(s: Screen) = s == Screen.Lock || s == Screen.SecurityCenter

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun App(c: AppController, p: Platform) {
    // Transaction reconciliation: only in the foreground and unlocked; never creates or re-signs anything.
    LaunchedEffect(c.foreground, c.unlocked) {
        if (!c.foreground || !c.unlocked) return@LaunchedEffect
        while (isActive) { c.chain.safely { c.chain.reconcileTick() }; delay(2_500) }
    }
    // Inactivity lock: checked every few seconds while the app is in the foreground. M-13: the loop must
    // also run before any vault exists (first onboarding), so the phrase ceiling in checkIdle applies
    // there too; checkIdle itself returns early on the lock screen and on non-phrase screens without a vault.
    LaunchedEffect(c.foreground) {
        if (!c.foreground) return@LaunchedEffect
        c.touch()
        while (isActive) { delay(5_000); c.checkIdle() }
    }
    val sheets = remember { Sheets() }
    val haptic = rememberHapticPerformer { c.haptics }
    LockTheme(haptic) {
        CompositionLocalProvider(LocalSheets provides sheets) {
            Box(Modifier.fillMaxSize()) {
                AmbientBackground()
                // Real backdrop blur (RenderEffect) under sheets; the scrim alone where unsupported.
                val backdrop by animateDpAsState(if (sheets.content != null) Fx.backdrop else 0.dp, Motion.soft(), label = "backdrop")
                SharedTransitionLayout(Modifier.softBlur(backdrop)) {
                    AnimatedContent(
                        targetState = c.screen,
                        transitionSpec = {
                            val fwd = depth(targetState) >= depth(initialState)
                            if (targetState == Screen.Lock || initialState == Screen.Lock) {
                                // Lock: a calm zoom-through (content recedes, the lock rises).
                                // Canonical durations only: enter fades in over MEDIUM, exits fade out over SHORT.
                                (fadeIn(Motion.fadeIn(Motion.MEDIUM)) + scaleIn(Motion.smooth(), initialScale = 0.95f)) togetherWith
                                    (fadeOut(Motion.fadeOut(Motion.SHORT)) + scaleOut(Motion.fadeOut(Motion.MEDIUM), targetScale = 1.04f))
                            } else {
                                // R4 motion language (LwMotion): the new screen glides in 8 % and fades; the old one drifts 4 %
                                // underneath. Nothing slides across the whole screen or over another screen's content.
                                if (fwd) com.lockwallet.app.ui.foundation.LwMotion.push() else com.lockwallet.app.ui.foundation.LwMotion.pop()
                            }.using(androidx.compose.animation.SizeTransform(clip = false))
                        },
                        label = "screen",
                    ) { screen ->
                        CompositionLocalProvider(LocalSharedScope provides this@SharedTransitionLayout, LocalAnimScope provides this) {
                            when {
                                // Hard lock gate: no wallet data renders while locked, whatever the navigation state says.
                                c.locked && !allowedWhileLocked(screen) -> LockScreen(c, null)
                                else -> ScreenContent(c, p, screen)
                            }
                        }
                    }
                }
                SheetHost(sheets)
            }
        }
    }
    // A sheet never survives locking or a screen change.
    LaunchedEffect(c.screen, c.unlocked) { sheets.dismiss() }
}

@Composable
private fun ScreenContent(c: AppController, p: Platform, screen: Screen) {
    when (val s = screen) {
        Screen.Home -> if (c.wallets.isEmpty() && !c.vaultPresent) Welcome(c) else MainScreen(c, p)
        Screen.Receive -> Receive(c, p)
        Screen.Lock -> LockScreen(c, null)
        Screen.SecurityCenter -> SecurityCenter(c)
        Screen.Length -> LengthChoice(c)
        Screen.Warning -> Warning(c)
        Screen.ShowPhrase -> ShowPhrase(c)
        Screen.Quiz -> Quiz(c)
        Screen.RestoreMethod -> RestoreMethod(c)
        is Screen.RestoreInput -> RestoreInput(c, p, s.kind)
        Screen.Name -> NameWallet(c)
        Screen.PinCreate -> PinCreate(c)
        Screen.BioChoice -> BioChoice(c)
        is Screen.Authorize -> LockScreen(c, s.purpose)
        is Screen.Detail -> Detail(c, p, s.walletId)
        is Screen.Reveal -> Reveal(c)
        is Screen.Export -> Export(c, p)
        is Screen.Send -> if (s.tokenAccount == null) SendSol(c, p) else SendToken(c, p, s.tokenAccount)
        Screen.LightningSend -> LightningSendScreen(c)
        Screen.Review -> Review(c)
        Screen.LightningReview -> LightningReview(c)
        Screen.Privacy -> PrivacyScreen(c, p)
        is Screen.TxStatus -> TxStatus(c, p, s.signature)
        Screen.Network -> NetworkScreen(c)
        is Screen.Token -> TokenScreen(c, p, s.account)
        Screen.StakeNew -> StakeNew(c)
        is Screen.StakeAccount -> StakeAccountScreen(c, p, s.address)
        Screen.Contacts -> ContactsScreen(c, p)
        is Screen.Settings -> SettingsSectionScreen(c, p, s.section)
    }
}
