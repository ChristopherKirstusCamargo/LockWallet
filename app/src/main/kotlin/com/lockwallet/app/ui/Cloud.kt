package com.lockwallet.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.CloudState
import com.lockwallet.custody.local.CloudBackupPasswords
import com.lockwallet.custody.local.UnlockedWallet
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.backup.RemoteBackup

/** Decodes a provider photo (already capped at 256 KiB) to a small bitmap; null on anything unexpected. */
private fun decodeAccountPhoto(bytes: ByteArray?): ImageBitmap? = runCatching {
    val data = bytes ?: return null
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, o)
    if (o.outWidth <= 0 || o.outHeight <= 0 || o.outWidth > 4096 || o.outHeight > 4096) return null
    var sample = 1
    while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= 128) sample *= 2
    BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

private fun providerName(p: CloudProviderId) = when (p) {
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
private fun CloudAccountSection(c: AppController) {
    val f = c.cloud
    val sheets = LocalSheets.current
    val account = f.account
    if (account == null) {
        if (f.state == CloudState.AUTHORIZING) {
            val code = f.deviceCode
            if (code != null) {
                Notice(CS.GH_CODE, Ic.KEY)
                Text(code.userCode, color = C.text, fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Secondary(CS.GH_OPEN, icon = Ic.LINK) { c.openCloudSignIn(code.verificationUrl) }
            }
            Busy(CS.WAITING)
            Secondary(S.CANCEL) { f.cancelAuthorization() }
            return
        }
        for (p in CloudProviderId.entries) {
            ChoiceCard(providerName(p), providerSub(c, p), if (p == CloudProviderId.GITHUB_GIST) Ic.WARN else Ic.SHIELD,
                enabled = f.available(p), tag = "cloud-${p.name.lowercase()}") {
                if (p == CloudProviderId.GITHUB_GIST) sheets.show {
                    Text(CS.GH_TITLE, color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.size(12.dp))
                    Text(CS.GH_BODY, color = C.dim, fontSize = 15.sp, lineHeight = 21.sp)
                    Spacer(Modifier.size(18.dp))
                    Primary(CS.GH_CONTINUE, tag = "cloud-gh-continue") { sheets.dismiss(); f.connect(p, githubAccepted = true) }
                    Secondary(S.CANCEL) { sheets.dismiss() }
                } else f.connect(p)
            }
        }
        return
    }
    val photo = remember(f.avatar) { decodeAccountPhoto(f.avatar) }
    val name = account.displayName ?: providerName(account.provider)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(C.surface).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (photo != null) Image(photo, null, Modifier.size(44.dp).clip(CircleShape).border(1.dp, C.hairline, CircleShape), contentScale = ContentScale.Crop)
        else Avatar(name, 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(providerName(account.provider), color = C.dim, fontSize = 13.sp)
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
            Text(CS.DELETE, color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.size(12.dp))
            Notice(CS.DELETE_CONFIRM, Ic.WARN, strong = true)
            Spacer(Modifier.size(18.dp))
            Primary(CS.DELETE_YES, icon = Ic.TRASH, tag = "cloud-delete-yes") { sheets.dismiss(); c.cloud.delete(b) }
            Secondary(S.CANCEL) { sheets.dismiss() }
        }
    }
}

/** Cloud destination of the encrypted backup screen. Manual file export stays on the same screen, untouched. */
@Composable
fun CloudExport(c: AppController, s: UnlockedWallet, onClose: () -> Unit) {
    val f = c.cloud
    var generated by remember { mutableStateOf<CharArray?>(null) }
    var own by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { generated?.fill('\u0000'); pw = ""; pw2 = "" } }
    Notice(CS.OPTIONAL, Ic.SHIELD)
    CloudAccountSection(c)
    f.message?.let { m -> Notice(m, if (f.state == CloudState.VERIFIED) Ic.CHECK else Ic.X_CIRCLE, strong = f.state != CloudState.VERIFIED) }
    if (f.account == null) { Secondary(S.CANCEL) { f.disconnect(); onClose() }; return }
    if (f.state == CloudState.WORKING) { Busy(CS.IN_PROGRESS); return }
    if (f.state == CloudState.VERIFIED) {
        Primary(S.DONE) { c.home() }
        return
    }
    Notice(CS.PW_LOSS, Ic.WARN, strong = true)
    if (!own) {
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
        val verdict = remember(pw) { if (pw.isEmpty()) null else pw.toCharArray().let { a -> CloudBackupPasswords.evaluate(a).also { a.fill('\u0000') } } }
        Field(pw, { pw = it.take(256) }, CS.PASSWORD, secret = true, tag = "cloud-pw")
        Field(pw2, { pw2 = it.take(256) }, S.EXPORT_CONFIRM, secret = true, tag = "cloud-pw2")
        val strong = verdict?.accepted == true
        if (verdict != null && !strong) ErrorText(CS.PW_WEAK)
        if (pw2.isNotEmpty() && pw != pw2) ErrorText(S.EXPORT_MISMATCH)
        Primary(CS.BACKUP_NOW, enabled = strong && pw == pw2, tag = "cloud-backup") {
            val chars = pw.toCharArray(); pw = ""; pw2 = ""
            c.cloudBackup(chars)
        }
    }
    if (f.backups.isNotEmpty()) {
        Text(CS.BACKUPS, color = C.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        for (b in f.backups) {
            Text(b.label(), color = C.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            val g = generated
            val typed = own && pw.isNotEmpty() && pw == pw2
            if (g != null || typed) Secondary(CS.VERIFY, icon = Ic.CHECK) {
                val chars = g?.copyOf() ?: pw.toCharArray()
                f.verify(b, chars, s.info.address)
            }
            DeleteRemote(c, b)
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
    DisposableEffect(Unit) { onDispose { pw = "" } }
    Screen(CS.RESTORE_TITLE, onBack = { c.dropCloudPreview(); f.disconnect(); c.go(com.lockwallet.app.Screen.RestoreMethod) }, imeAware = true) {
        val preview = c.cloudPreview
        if (preview != null) {
            Notice(CS.CONFIRM_ADDRESS, Ic.SHIELD)
            Text(preview.address.toBase58(), color = C.text, fontSize = 15.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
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
        Text(CS.BACKUPS, color = C.dim, fontSize = 13.sp)
        for (b in f.backups) ChoiceCard(b.label(), providerName(b.provider), Ic.FILE, selected = chosen?.remoteId == b.remoteId) { chosen = b }
        val sel = chosen
        if (sel != null) {
            Field(pw, { pw = it.take(256) }, CS.PASSWORD, secret = true, tag = "cloud-restore-pw")
            if (c.busy) Busy(CS.RESTORING) else Primary(CS.OPEN, enabled = pw.isNotEmpty(), tag = "cloud-restore-open") {
                val chars = pw.toCharArray(); pw = ""
                f.restore(sel, chars)
            }
        }
        Secondary(CS.DISCONNECT) { f.disconnect() }
    }
}
