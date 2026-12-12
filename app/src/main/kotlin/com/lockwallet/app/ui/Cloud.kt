package com.lockwallet.app.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.CloudState
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.app.ui.foundation.appear
import com.lockwallet.app.ui.foundation.rememberAppear
import com.lockwallet.custody.local.CloudBackupPasswords
import com.lockwallet.custody.local.UnlockedWallet
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.backup.RemoteBackup

/** Decodes a provider photo (already capped at 256 KiB) to a small bitmap; null on anything unexpected. */
internal fun decodeAccountPhoto(bytes: ByteArray?): ImageBitmap? = runCatching {
    val data = bytes ?: return null
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, o)
    if (o.outWidth <= 0 || o.outHeight <= 0 || o.outWidth > 4096 || o.outHeight > 4096) return null
    var sample = 1
    while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= 128) sample *= 2
    BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

internal fun providerName(p: CloudProviderId) = when (p) {
    CloudProviderId.GOOGLE_DRIVE -> "Google Drive"
    CloudProviderId.MICROSOFT_ONEDRIVE -> "OneDrive"
    CloudProviderId.GITHUB_GIST -> "GitHub Gist"
}

private fun providerSub(c: AppController, p: CloudProviderId): String = if (!c.cloud.available(p)) CS.NOT_CONFIGURED else when (p) {
    CloudProviderId.GOOGLE_DRIVE -> CS.GOOGLE_SUB
    CloudProviderId.MICROSOFT_ONEDRIVE -> CS.ONEDRIVE_SUB
    CloudProviderId.GITHUB_GIST -> CS.GITHUB_SUB
}

/** Provider choice, sign-in progress and the connected account card. Shared by backup and restore. */
@Composable
internal fun CloudAccountSection(c: AppController) {
    val f = c.cloud
    val sheets = LocalSheets.current
    val account = f.account
    if (account == null) {
        if (f.state == CloudState.AUTHORIZING) {
            val code = f.deviceCode
            if (code != null) {
                Notice(CS.GH_CODE, Ic.KEY)
                val codeIn = rememberAppear(code.userCode)
                Box(Modifier.fillMaxWidth().appear(codeIn, rise = 8.dp, scaleFrom = 0.97f).surface(LwShape.lg, hi = true).padding(vertical = 18.dp),
                    contentAlignment = Alignment.Center) {
                    Text(code.userCode, color = C.text, fontSize = Type.title, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                        letterSpacing = 3.sp, textAlign = TextAlign.Center)
                }
                Secondary(CS.GH_OPEN, icon = Ic.LINK) { c.openCloudSignIn(code.verificationUrl) }
            }
            Busy(CS.WAITING)
            Secondary(S.CANCEL) { f.cancelAuthorization() }
            return
        }
        f.binding?.let { b -> Notice(CS.BOUND_TO + " · " + providerName(b.provider) + (b.label?.let { " · $it" } ?: ""), Ic.SHIELD) }
        for ((i, p) in f.userProviders().withIndex()) {
            val cardIn = rememberAppear(Unit, Motion.stagger(i, 40L))
            ChoiceCard(providerName(p), providerSub(c, p), if (p == CloudProviderId.GITHUB_GIST) Ic.WARN else Ic.SHIELD,
                enabled = f.available(p), tag = "cloud-${p.name.lowercase()}", modifier = Modifier.appear(cardIn, rise = 8.dp)) {
                if (p == CloudProviderId.GITHUB_GIST) sheets.show {
                    Text(CS.GH_TITLE, color = C.text, fontSize = Type.headline, fontWeight = FontWeight.Bold)
                    Text(CS.GH_BODY, color = C.dim, fontSize = Type.bodySmall, lineHeight = 21.sp)
                    Spacer(Modifier.size(Space.xs))
                    Primary(CS.GH_CONTINUE, tag = "cloud-gh-continue") { sheets.dismiss(); f.connect(p, githubAccepted = true) }
                    Secondary(S.CANCEL) { sheets.dismiss() }
                } else f.connect(p)
            }
        }
        return
    }
    val photo = remember(f.avatar) { decodeAccountPhoto(f.avatar) }
    val name = account.displayName ?: providerName(account.provider)
    val accountIn = rememberAppear(account.provider to name)
    Row(Modifier.fillMaxWidth().appear(accountIn, rise = 8.dp, scaleFrom = 0.98f).clip(LwShape.lg).background(C.surface).padding(Space.l),
        verticalAlignment = Alignment.CenterVertically) {
        if (photo != null) Image(photo, null, Modifier.size(44.dp).clip(CircleShape).border(1.dp, C.hairline, CircleShape), contentScale = ContentScale.Crop)
        else Avatar(name, 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = C.text, fontSize = Type.body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(providerName(account.provider), color = C.dim, fontSize = Type.caption)
        }
    }
    Notice(CS.ACCOUNT_NOTE, Ic.INFO)
}

private fun RemoteBackup.label(): String = name.value.removePrefix("lwb-").take(8) + " · " + sizeBytes + " B"

@Composable
private fun DeleteRemote(c: AppController, b: RemoteBackup) {
    val sheets = LocalSheets.current
    Secondary(CS.DELETE, icon = Ic.TRASH, tag = "cloud-delete") {
        sheets.show {
            Text(CS.DELETE, color = C.text, fontSize = Type.headline, fontWeight = FontWeight.Bold)
            Notice(CS.DELETE_CONFIRM, Ic.WARN, strong = true)
            Spacer(Modifier.size(Space.xs))
            Primary(CS.DELETE_YES, icon = Ic.TRASH, tag = "cloud-delete-yes") { sheets.dismiss(); c.cloud.delete(b) }
            Secondary(S.CANCEL) { sheets.dismiss() }
        }
    }
}

/** Cloud destination of the encrypted backup screen. Manual file export stays on the same screen, untouched. */
@Composable
fun CloudExport(c: AppController, s: UnlockedWallet, onClose: () -> Unit) {
    val f = c.cloud
    // A wallet backed up once stays on that provider and account: only it is offered, another account is refused.
    androidx.compose.runtime.LaunchedEffect(s.info.id) { if (f.account == null) f.binding = c.prefs.cloudBinding(s.info.id) }
    DisposableEffect(Unit) { onDispose { f.binding = null } }
    var generated by remember { mutableStateOf<CharArray?>(null) }
    var own by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { generated?.fill('\u0000'); pw = ""; pw2 = "" } }
    Notice(CS.OPTIONAL, Ic.SHIELD)
    CloudAccountSection(c)
    f.message?.let { m ->
        val msgIn = rememberAppear(m)
        Box(Modifier.appear(msgIn, rise = 6.dp)) { Notice(m, if (f.state == CloudState.VERIFIED) Ic.CHECK else Ic.X_CIRCLE, strong = f.state != CloudState.VERIFIED) }
    }
    if (f.account == null) { Secondary(S.CANCEL) { f.disconnect(); onClose() }; return }
    if (f.state == CloudState.WORKING) { Busy(CS.IN_PROGRESS); return }
    if (f.state == CloudState.VERIFIED) {
        Primary(S.DONE) { c.home() }
        return
    }
    val alreadyBacked = f.binding != null && f.backups.isNotEmpty()
    if (alreadyBacked) Notice(CS.ALREADY_BACKED, Ic.CHECK)
    if (!alreadyBacked) Notice(CS.PW_LOSS, Ic.WARN, strong = true)
    if (alreadyBacked) Unit else if (!own) {
        val g = generated
        if (g == null) {
            ChoiceCard(S.EXPORT_GENERATE, CS.PASSWORD, Ic.SPARK, tag = "cloud-pw-generate") { generated = CloudBackupPasswords.generate() }
            ChoiceCard(S.EXPORT_OWN, CS.PASSWORD, Ic.KEY, tag = "cloud-pw-own") { own = true }
        } else {
            val gw = remember(g) { secretWords(g) }
            DisposableEffect(gw) { onDispose { gw.forEach { it.fill('\u0000') } } }
            WordGrid(gw, tag = "cloud-password")
            Primary(CS.BACKUP_NOW, tag = "cloud-backup") { c.cloudBackup(g.copyOf()) }
        }
    } else {
        StrongPasswordInput(CS.BACKUP_NOW, "cloud") { chars -> c.cloudBackup(chars) }
    }
    if (f.backups.isNotEmpty()) {
        Text(CS.BACKUPS, color = C.dim, fontSize = Type.caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = Space.s))
        for ((i, b) in f.backups.withIndex()) {
            val rowIn = rememberAppear(b.remoteId, Motion.stagger(i, 40L))
            Card(Modifier.appear(rowIn, rise = 8.dp), padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.FILE, C.dim, 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(b.label(), color = C.text, fontSize = Type.meta, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val g = generated
                val typed = own && pw.isNotEmpty() && pw == pw2
                if (g != null || typed) Secondary(CS.VERIFY, icon = Ic.CHECK) {
                    val chars = g?.copyOf() ?: pw.toCharArray()
                    f.verify(b, chars, s.info.address)
                }
                DeleteRemote(c, b)
            }
        }
    }
    Secondary(CS.DISCONNECT, tag = "cloud-disconnect") { f.disconnect() }
}

/** Onboarding: restore from a cloud package. Never replaces an existing wallet; ends in the regular PIN flow. */
@Composable
fun CloudRestore(c: AppController) {
    val f = c.cloud
    var pw by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<RemoteBackup?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { if (f.account == null) f.binding = null }
    DisposableEffect(Unit) { onDispose { pw = "" } }
    Screen(CS.RESTORE_TITLE, onBack = { c.dropCloudPreview(); f.disconnect(); if (c.draft?.cloudAuto == true) c.home() else c.go(com.lockwallet.app.Screen.RestoreMethod) }, imeAware = true) {
        val preview = c.cloudPreview
        if (preview != null) {
            Notice(CS.CONFIRM_ADDRESS, Ic.SHIELD)
            val previewIn = rememberAppear(preview.address)
            Box(Modifier.fillMaxWidth().appear(previewIn, rise = 8.dp).surface(LwShape.lg).padding(Space.l)) {
                Text(preview.address.toBase58(), color = C.text, fontSize = Type.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth())
            }
            Primary(S.CONTINUE, tag = "cloud-restore-confirm") { c.confirmCloudRecovery() }
            Secondary(S.CANCEL) { c.dropCloudPreview() }
            return@Screen
        }
        Notice(CS.RESTORE_NOTE, Ic.INFO)
        CloudAccountSection(c)
        f.message?.let { ErrorText(it) }
        ErrorText(c.error)
        if (f.account == null) return@Screen
        if (f.backups.isEmpty()) { Notice(CS.NO_BACKUPS, Ic.INFO); Secondary(CS.DISCONNECT) { f.disconnect() }; return@Screen }
        Text(CS.BACKUPS, color = C.dim, fontSize = Type.caption, fontWeight = FontWeight.SemiBold)
        for ((i, b) in f.backups.withIndex()) {
            val rowIn = rememberAppear(b.remoteId, Motion.stagger(i, 40L))
            ChoiceCard(b.label(), providerName(b.provider), Ic.FILE, selected = chosen?.remoteId == b.remoteId, modifier = Modifier.appear(rowIn, rise = 8.dp)) { chosen = b }
        }
        val sel = chosen
        AnimatedVisibility(sel != null, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { if (sel != null) {
            Field(pw, { pw = it.take(256) }, CS.PASSWORD, secret = true, tag = "cloud-restore-pw")
            if (c.busy) Busy(CS.RESTORING) else Primary(CS.OPEN, enabled = pw.isNotEmpty(), tag = "cloud-restore-open") {
                val chars = pw.toCharArray(); pw = ""
                f.restore(sel, chars)
            }
            } }
        }
        Secondary(CS.DISCONNECT) { f.disconnect() }
    }
}
