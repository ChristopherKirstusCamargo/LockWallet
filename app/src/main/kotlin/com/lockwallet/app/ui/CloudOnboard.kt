package com.lockwallet.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lockwallet.app.AppController
import com.lockwallet.app.CloudState
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.custody.local.CloudBackupPasswords
import com.lockwallet.data.backup.CloudProviderId

// ======================================================================= brand marks

/** Monochrome sign-in marks of the cloud providers (24-unit artwork, filled, tinted by the caller). */
enum class BrandMark { GOOGLE, MICROSOFT, GITHUB }

private val googlePath: Path by lazy {
    PathParser().parsePathString(
        "M12.48 10.92v3.28h7.84c-.24 1.84-.853 3.187-1.787 4.133-1.147 1.147-2.933 2.4-6.053 2.4-4.827 0-8.6-3.893-8.6-8.72" +
            "s3.773-8.72 8.6-8.72c2.6 0 4.507 1.027 5.907 2.347l2.307-2.307C18.747 1.44 16.133 0 12.48 0 5.867 0 .307 5.387.307 12" +
            "s5.56 12 12.173 12c3.573 0 6.267-1.173 8.373-3.36 2.16-2.16 2.84-5.213 2.84-7.667 0-.76-.053-1.467-.173-2.053H12.48z",
    ).toPath()
}

private val githubPath: Path by lazy {
    PathParser().parsePathString(
        "M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04" +
            "-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236" +
            " 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38" +
            " 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405" +
            " 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92" +
            ".42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297" +
            "c0-6.627-5.373-12-12-12",
    ).toPath()
}

@Composable
fun BrandIcon(mark: BrandMark, color: Color = C.text, size: Dp = 26.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        when (mark) {
            BrandMark.GOOGLE -> scale(u, u, pivot = Offset.Zero) { drawPath(googlePath, color) }
            BrandMark.GITHUB -> scale(u, u, pivot = Offset.Zero) { drawPath(githubPath, color) }
            BrandMark.MICROSOFT -> {
                val s = 10.6f * u; val g = 1.2f * u; val o = (24f * u - 2 * s - g) / 2f
                for (x in 0..1) for (y in 0..1) {
                    drawRect(color, Offset(o + x * (s + g), o + y * (s + g)), Size(s, s))
                }
            }
        }
    }
}

// ======================================================================= welcome pill

/** Providers offered on the welcome screen, left to right. */
internal val WELCOME_PROVIDERS = listOf(CloudProviderId.GOOGLE_DRIVE, CloudProviderId.GITHUB_GIST)

internal fun welcomeTag(p: CloudProviderId) = when (p) {
    CloudProviderId.GOOGLE_DRIVE -> "welcome-cloud-google"
    CloudProviderId.MICROSOFT_ONEDRIVE -> "welcome-cloud-onedrive"
    CloudProviderId.GITHUB_GIST -> "welcome-cloud-github"
}

private fun mark(p: CloudProviderId) = when (p) {
    CloudProviderId.GOOGLE_DRIVE -> BrandMark.GOOGLE
    CloudProviderId.MICROSOFT_ONEDRIVE -> BrandMark.MICROSOFT
    CloudProviderId.GITHUB_GIST -> BrandMark.GITHUB
}

private fun continueWith(p: CloudProviderId) = when (p) {
    CloudProviderId.GOOGLE_DRIVE -> CS.WITH_GOOGLE
    CloudProviderId.MICROSOFT_ONEDRIVE -> CS.WITH_ONEDRIVE
    CloudProviderId.GITHUB_GIST -> CS.WITH_GITHUB
}

/** One large pill under create / add: a segment per provider, marks only, hairline dividers between them. */
@Composable
fun CloudPill(c: AppController, modifier: Modifier = Modifier) {
    val sheets = LocalSheets.current
    val f = c.cloud
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().height(56.dp).clip(CircleShape).border(1.dp, C.glassBorder, CircleShape),
            verticalAlignment = Alignment.CenterVertically) {
            WELCOME_PROVIDERS.forEachIndexed { i, p ->
                if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight(0.42f).clip(CircleShape).background(C.hairline))
                val ready = f.available(p)
                val tint by animateColorAsState(if (ready) C.text else C.dim, LwMotion.content(), label = "brand")
                val label = continueWith(p)
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .pressable(haptic = Haptic.TICK, role = Role.Button) {
                            when {
                                !ready -> f.message = CS.NOT_CONFIGURED
                                p == CloudProviderId.GITHUB_GIST -> sheets.show {
                                    Text(CS.GH_TITLE, color = C.text, fontSize = Type.headline, fontWeight = FontWeight.Bold)
                                    Text(CS.GH_BODY, color = C.dim, fontSize = Type.bodySmall, lineHeight = 21.sp)
                                    Spacer(Modifier.size(Space.xs))
                                    Primary(CS.GH_CONTINUE, tag = "cloud-gh-continue") { sheets.dismiss(); c.startCloudOnboarding(p, githubAccepted = true) }
                                    Secondary(S.CANCEL) { sheets.dismiss() }
                                }
                                else -> c.startCloudOnboarding(p)
                            }
                        }
                        .semantics { contentDescription = label }
                        .testTag(welcomeTag(p)),
                    contentAlignment = Alignment.Center,
                ) { BrandIcon(mark(p), tint, 26.dp) }
            }
        }
        val msg = f.message.takeIf { f.state == CloudState.DISCONNECTED || f.state == CloudState.FAILED }
        AnimatedVisibility(msg != null, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
            Text(msg ?: "", color = C.dim, fontSize = Type.caption, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("welcome-cloud-message"))
        }
        LaunchedEffect(msg) { if (msg != null) { kotlinx.coroutines.delay(3_500); if (f.message == msg) f.message = null } }
    }
}

// ======================================================================= unified cloud onboarding screen

/** Sign-in, then either the new wallet's backup password (no backup found) or its upload once sealed. */
@Composable
fun CloudOnboard(c: AppController) {
    val f = c.cloud
    val d = c.draft
    Screen(CS.ONBOARD_TITLE, onBack = { c.finishCloudOnboarding() }, imeAware = true) {
        // After the vault is sealed: the encrypted copy is uploaded and verified.
        if (d == null) {
            when (f.state) {
                CloudState.VERIFIED -> {
                    Notice(CS.VERIFIED, Ic.CHECK)
                    Notice(CS.PHRASE_LATER, Ic.INFO)
                    Primary(CS.WALLET_READY, icon = Ic.CHECK, tag = "cloud-onboard-done") { c.finishCloudOnboarding() }
                }
                CloudState.WORKING -> Busy(CS.IN_PROGRESS)
                else -> {
                    Notice(f.message ?: CS.FAILED, Ic.X_CIRCLE, strong = true)
                    if (f.hasPendingUpload && f.account != null) Primary(CS.RETRY, icon = Ic.REFRESH, tag = "cloud-onboard-retry") { f.uploadPending() }
                    Secondary(CS.SKIP_BACKUP, tag = "cloud-onboard-skip") { c.finishCloudOnboarding() }
                }
            }
            return@Screen
        }
        if (f.account == null) {
            if (f.state == CloudState.AUTHORIZING) { CloudAccountSection(c); return@Screen }
            // Picker closed without choosing an account: back to the welcome screen, nothing to explain.
            if (f.state == CloudState.DISCONNECTED && f.message == null) { LaunchedEffect(Unit) { c.finishCloudOnboarding() }; return@Screen }
            Notice(f.message ?: CS.ERR_AUTH, Ic.X_CIRCLE, strong = true)
            Secondary(S.BACK) { c.finishCloudOnboarding() }
            return@Screen
        }
        CloudAccountSection(c)
        if (f.state == CloudState.FAILED) {
            Notice(f.message ?: CS.FAILED, Ic.X_CIRCLE, strong = true)
            Secondary(S.BACK) { c.finishCloudOnboarding() }
            return@Screen
        }
        if (!d.cloudCreate) { Busy(CS.SEARCHING); return@Screen }
        val m = d.material
        if (m == null) {
            LaunchedEffect(d) { c.prepareCloudCreate() }
            ErrorText(c.error)
            Busy(); return@Screen
        }
        CloudCreatePassword(c)
    }
}

@Composable
private fun CloudCreatePassword(c: AppController) {
    var generated by remember { mutableStateOf<CharArray?>(null) }
    var own by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { generated?.fill('\u0000') } }
    Notice(CS.CREATE_NOTE, Ic.SHIELD)
    Notice(CS.PW_LOSS, Ic.WARN)
    ErrorText(c.error)
    if (c.busy) { Busy(CS.IN_PROGRESS); return }
    androidx.compose.animation.AnimatedContent(own, transitionSpec = { LwMotion.mode() }, label = "pwMode") { typing ->
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!typing) {
                val g = generated
                if (g == null) {
                    ChoiceCard(CS.PW_GENERATE, CS.PW_GENERATE_SUB, Ic.SPARK, tag = "cloud-create-generate") { generated = CloudBackupPasswords.generate() }
                    ChoiceCard(CS.PW_OWN, CS.PASSWORD, Ic.KEY, tag = "cloud-create-own") { own = true }
                } else {
                    androidx.compose.animation.AnimatedContent(g, transitionSpec = { LwMotion.mode() }, label = "pwWords") { shown ->
                        val gw = remember(shown) { secretWords(shown) }
                        DisposableEffect(gw) { onDispose { gw.forEach { it.fill('\u0000') } } }
                        WordGrid(gw, tag = "cloud-create-password")
                    }
                    Primary(CS.PW_SAVED, tag = "cloud-create-continue") { c.setCloudCreatePassword(g.copyOf()) }
                    Secondary(CS.PW_AGAIN, icon = Ic.REFRESH, tag = "cloud-create-regenerate") {
                        val old = generated; generated = CloudBackupPasswords.generate(); old?.fill('\u0000')
                    }
                }
            } else {
                StrongPasswordInput(CS.PW_SAVED, "cloud-create") { chars -> c.setCloudCreatePassword(chars) }
                Secondary(CS.PW_GENERATE, icon = Ic.SPARK) { own = false; if (generated == null) generated = CloudBackupPasswords.generate() }
            }
        }
    }
}

/**
 * Own password with a live strength bar, show/hide and confirmation. [onSubmit] receives a fresh CharArray it owns.
 * The field state is cleared on submit and when the composable leaves.
 */
@Composable
internal fun StrongPasswordInput(action: String, tagPrefix: String, onSubmit: (CharArray) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { pw = ""; pw2 = "" } }
    val verdict = remember(pw) { if (pw.isEmpty()) null else pw.toCharArray().let { a -> CloudBackupPasswords.evaluate(a).also { a.fill('\u0000') } } }
    val strength = remember(pw) { pw.toCharArray().let { a -> CloudBackupPasswords.strength(a).also { a.fill('\u0000') } } }
    val eye: @Composable () -> Unit = {
        Box(Modifier.size(44.dp).clip(CircleShape).pressable(haptic = Haptic.TICK, pressScale = 0.9f) { shown = !shown }
            .semantics { contentDescription = if (shown) CS.PW_HIDE else CS.PW_SHOW }.testTag("$tagPrefix-eye"), contentAlignment = Alignment.Center) {
            androidx.compose.animation.Crossfade(shown, label = "eye") { s -> Icon(if (s) Ic.EYE_OFF else Ic.EYE, C.dim, 20.dp) }
        }
    }
    Field(pw, { pw = it.take(256) }, CS.PASSWORD, secret = true, revealed = shown, trailing = eye, tag = "$tagPrefix-pw")
    val strong = verdict?.accepted == true
    val fill by androidx.compose.animation.core.animateFloatAsState(if (strong) 1f else strength / 100f * 0.9f, LwMotion.content(), label = "pwBar")
    val barColor by animateColorAsState(if (strong) C.text else C.dim, LwMotion.content(), label = "pwBarColor")
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(C.hairline)) {
        Box(Modifier.fillMaxWidth(fill.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(barColor).testTag("$tagPrefix-strength"))
    }
    AnimatedVisibility(verdict != null, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (strong) { Icon(Ic.CHECK, C.text, 16.dp); Spacer(Modifier.width(6.dp)) }
            Text(if (strong) CS.PW_STRONG else CS.PW_KEEP_TYPING, color = if (strong) C.text else C.dim, fontSize = Type.caption)
        }
    }
    AnimatedVisibility(strong, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(pw2, { pw2 = it.take(256) }, S.EXPORT_CONFIRM, secret = true, revealed = shown, tag = "$tagPrefix-pw2")
            if (pw2.isNotEmpty() && pw != pw2) ErrorText(S.EXPORT_MISMATCH)
        }
    }
    Primary(action, enabled = strong && pw == pw2, tag = "$tagPrefix-continue") {
        val chars = pw.toCharArray(); pw = ""; pw2 = ""
        onSubmit(chars)
    }
}
