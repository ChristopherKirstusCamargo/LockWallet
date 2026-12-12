package com.lockwallet.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.lockwallet.app.AppController
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.custody.local.storage.WalletState
import kotlinx.coroutines.delay

// ======================================================================= receive (R4 redesign; fixes BF-5)

/**
 * Receive: account chips (several accounts), a white QR tile as the hero, the owner's identity under it, the full
 * address in balanced mono groups on a flat surface, one ink "Copy" pill that confirms in place, and the
 * network note. QR = the bare base58 address (ECC H, so the centre badge never breaks decoding).
 */
@Composable
fun Receive(c: AppController, p: Platform) {
    val active = c.wallets.filter { it.state == WalletState.ACTIVE }
    var sel by rememberSaveable { mutableIntStateOf(maxOf(0, active.indexOfFirst { it.id == c.chain.wallet()?.id })) }
    val safeSel = sel.coerceIn(0, (active.size - 1).coerceAtLeast(0))
    if (safeSel != sel) sel = safeSel
    Screen(tr("Receive", "收款", "प्राप्त करें", "Recibir", "استلام", "Recevoir", "গ্রহণ করুন", "Receber", "Terima", "وصول کریں"), onBack = { c.home() }, help = Help.ADDRESS) {
        val w = active.getOrNull(safeSel) ?: return@Screen
        if (active.size > 1) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                active.forEachIndexed { i, x -> Chip(x.name.take(16), inverted = i == safeSel) { sel = i } }
            }
        }
        val address = w.address.toBase58()
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
            val sheets = LocalSheets.current
            val side = minOf(maxWidth, 288.dp)
            Box(Modifier.clip(LwShape.xl).pressable(haptic = Haptic.TICK) { sheets.show { QrPopupContent(address) } }.testTag("qr-open")) {
                QrTile(address, side)
            }
        }
        // Whose address this is: avatar + name, centred under the code (X profile identity, small).
        val roomy = androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Avatar(w.name, 28.dp, photoPath = c.profilePhotoPath(w.id), photoRevision = c.profilePhotoRevision)
            Spacer(Modifier.width(10.dp))
            Text(w.name, color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (roomy) Spacer(Modifier.width(8.dp))
            if (roomy) Text("Solana", color = C.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                modifier = Modifier.clip(CircleShape).background(C.surface).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Column(Modifier.fillMaxWidth().surface().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(tr("Your Solana address", "您的 Solana 地址", "आपका Solana पता", "Tu dirección de Solana", "عنوان Solana الخاص بك", "Votre adresse Solana", "আপনার Solana ঠিকানা", "Seu endereço Solana", "Alamat Solana Anda", "آپ کا Solana ایڈریس"))
            GroupedAddressLines(address, C.text, 15)
        }
        CopyPill(address, p)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.Top) {
            Icon(Ic.INFO, C.dim, 16.dp, Modifier.padding(top = 2.dp)); Spacer(Modifier.width(10.dp))
            Text(S.RECEIVE_NOTE, color = C.dim, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        }
    }
}

/** Ink pill that copies, then reads "Copied" with a check for two seconds (no toast needed). */
@Composable
private fun CopyPill(address: String, p: Platform) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    AnimatedContent(copied, transitionSpec = { fadeIn(LwMotion.fadeIn()) togetherWith fadeOut(LwMotion.fadeOut()) }, label = "copy") { done ->
        if (done) Primary(tr("Address copied", "地址已复制", "पता कॉपी हो गया", "Dirección copiada", "تم نسخ العنوان", "Adresse copiée", "ঠিকানা কপি হয়েছে", "Endereço copiado", "Alamat disalin", "ایڈریس کاپی ہو گیا"), icon = Ic.CHECK, tag = "copy") { p.copyAddress(address) }
        else Primary(S.COPY_ADDRESS, icon = Ic.COPY, tag = "copy") { p.copyAddress(address); copied = true }
    }
}

/** White rounded QR tile with rounded modules and a black lock badge in the middle; settles in once. */
/** The bare QR code (white tile, rounded modules, lock badge) at [side], without the entry animation. */
@Composable
fun QrImage(address: String, side: Dp) = QrTile(address, side, animate = false)

@Composable
private fun QrTile(address: String, side: Dp, animate: Boolean = true) {
    val matrix = remember(address) {
        QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H))
    }
    val appear = remember(address) { Animatable(if (Motion.reduced || !animate) 1f else 0f) }
    LaunchedEffect(address) { appear.animateTo(1f, LwMotion.settle()) }
    Box(
        Modifier.size(side).graphicsLayer { val s = 0.96f + 0.04f * appear.value; scaleX = s; scaleY = s; alpha = appear.value }
            .clip(LwShape.xl).background(Color.White).padding(side * 0.06f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().testTag("qr")) {
            val cell = size.width / matrix.width
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix[x, y]) {
                drawRoundRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f), CornerRadius(cell * 0.28f))
            }
        }
        val badge = side * 0.17f
        Box(Modifier.size(badge).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
            Box(Modifier.size(badge * 0.8f).clip(CircleShape).background(Color.Black), contentAlignment = Alignment.Center) { Icon(Ic.LOCK, Color.White, badge * 0.38f) }
        }
    }
}
