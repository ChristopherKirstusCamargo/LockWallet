package com.lockwallet.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.lockwallet.app.Activity
import com.lockwallet.app.AppController
import com.lockwallet.app.AuthPurpose
import com.lockwallet.app.FlowMode
import com.lockwallet.app.Loadable
import com.lockwallet.app.Screen
import com.lockwallet.app.Tab
import com.lockwallet.app.valueOrNull
import com.lockwallet.core.solana.Amounts
import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.storage.WalletState
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.price.PriceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val PT: Locale = Locale.forLanguageTag("pt-BR")

/** Fiat for display: compact from one million up when "Valores grandes" is compact (see [Compact]). */
fun formatFiat(v: BigDecimal, f: Fiat): String = Compact.fiat(v, f, Compact.enabled)

/** Font size (sp) of the home balance at rest; it still shrinks to fit long values. */
const val HERO_SIZE = 44

fun formatPct(r: BigDecimal): String {
    val pct = r.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_EVEN)
    val num = pct.abs().toPlainString().let { if (I18n.lang.usesCommaDecimal) it.replace('.', ',') else it }
    return (if (pct.signum() > 0) "+" else if (pct.signum() < 0) "−" else "") + num + "%"
}

private fun tabLabel(t: Tab): String = when (t) {
    Tab.HOME -> tr("Home", "首页", "होम", "Inicio", "الرئيسية", "Accueil", "হোম", "Início", "Beranda", "ہوم")
    Tab.STAKE -> tr("Stake", "质押", "स्टेक", "Stake", "رهن", "Stake", "স্টেক", "Stake", "Stake", "اسٹیک")
    Tab.PRIVACY -> tr("Private", "隐私", "निजी", "Privado", "خاص", "Privé", "গোপন", "Privado", "Privat", "نجی")
    Tab.SETTINGS -> tr("Settings", "设置", "सेटिंग्स", "Ajustes", "الإعدادات", "Réglages", "সেটিংস", "Ajustes", "Pengaturan", "سیٹنگز")
}

private val TAB_ICONS = mapOf(Tab.HOME to Ic.HOME, Tab.STAKE to Ic.STAKE, Tab.PRIVACY to Ic.RINGS, Tab.SETTINGS to Ic.SETTINGS)
/** Space kept free under scrolling content for the navigation pill. */
val BOTTOM_CLEARANCE = 112.dp

data class Valuation(
    val lamports: Long?, val fiat: Fiat?, val price: BigDecimal?, val value: BigDecimal?, val change: BigDecimal?, val changeValue: BigDecimal?, val stale: Boolean,
    val staked: Long? = null, val total: Long? = null, val lastEpochReward: Long? = null, val liquidValue: BigDecimal? = null, val partial: Boolean = true,
)

fun valuation(c: AppController): Valuation {
    val st = c.priceState
    val quote = when (st) { is PriceState.Fresh -> st.quote; is PriceState.Stale -> st.quote; else -> null }
    val shown = if (quote?.prices?.get(c.fiat) != null) c.fiat else if (quote?.prices?.get(Fiat.USD) != null) Fiat.USD else null
    val price = shown?.let { quote?.prices?.get(it) }?.takeIf { c.priceEnabled }
    val stakes = c.chain.stakes.valueOrNull()
    val h = com.lockwallet.app.Holdings.of(c.chain.balance.valueOrNull(), stakes?.first, stakes?.second?.epoch, c.chain.wallet()?.address)
    return valuationOf(h, shown, price, quote?.change24h, st is PriceState.Stale)
}

fun valuationOf(h: com.lockwallet.app.SolHoldings, fiat: Fiat?, price: BigDecimal?, change24h: BigDecimal?, stale: Boolean): Valuation {
    val held = h.total ?: h.liquid
    val value = if (held != null && price != null) Amounts.toDecimal(held, 9).multiply(price) else null
    val liquidValue = if (h.liquid != null && price != null) Amounts.toDecimal(h.liquid, 9).multiply(price) else null
    val r = change24h?.takeIf { price != null }
    val pc = if (value != null) com.lockwallet.app.Portfolio.change(listOf(com.lockwallet.app.Holding(value, r))) else null
    return Valuation(h.liquid, fiat, price, value, pc?.ratio, pc?.changeValue, stale, h.staked, h.total, h.lastEpochReward, liquidValue, h.total == null)
}

/** Main screen: tab content with elastic overscroll + Home pull-to-refresh, bottom pill navigation, side drawer. */
@Composable
fun MainScreen(c: AppController, p: Platform) {
    LaunchedEffect(c.foreground, c.priceEnabled) {
        if (!c.foreground || !c.priceEnabled) return@LaunchedEffect
        while (isActive) { c.pollPrice(); delay(PriceService.POLL_INTERVAL_MS) }
    }
    LaunchedEffect(Unit) { while (isActive) { delay(1000); c.tickPrice() } }
    var drawer by remember { mutableStateOf(false) }
    val blur by animateDpAsState(if (drawer) Fx.backdrop else 0.dp, Motion.soft(), label = "blur")
    val gutter = Space.gutter()
    val backdrop = remember { Backdrop() }
    val rtlSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().softBlur(blur).backdropSource(backdrop)) {
            AnimatedContent(c.tab, transitionSpec = {
                val dir = (if (targetState.ordinal > initialState.ordinal) 1 else -1) * rtlSign
                (slideInHorizontally(Motion.slide) { dir * it / 6 } + fadeIn(Motion.fade(280))) togetherWith
                    (slideOutHorizontally(Motion.slide) { -dir * it / 6 } + fadeOut(Motion.fade(160)))
            }, label = "tab") { tab ->
                val refreshAction: (suspend () -> Unit)? = if (tab == Tab.HOME && c.chain.wallet() != null) {
                    {
                        c.chain.safely { c.chain.refreshHome() }
                        if (c.priceEnabled) c.pollPrice()
                    }
                } else null
                ElasticScrollBox(Modifier.fillMaxSize(), onRefresh = refreshAction) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = gutter)
                            .padding(top = 8.dp, bottom = BOTTOM_CLEARANCE),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        when (tab) {
                            Tab.HOME -> HomeTab(c, p) { drawer = true }
                            Tab.STAKE -> StakeTab(c, p)
                            Tab.PRIVACY -> PrivacyTab(c)
                            Tab.SETTINGS -> SettingsTab(c, p)
                        }
                    }
                }
            }
        }
        val fadeTo = C.bg
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(BOTTOM_CLEARANCE - 8.dp)
            .background(Brush.verticalGradient(listOf(fadeTo.copy(alpha = 0f), fadeTo.copy(alpha = 0.30f), fadeTo.copy(alpha = 0.55f)))))
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 14.dp)) {
            PillBar(c, Modifier.align(Alignment.BottomCenter).backdropPane(backdrop, "pill", 36.dp))
        }
        Drawer(c, drawer) { drawer = false }
    }
}

@Composable
private fun PillBar(c: AppController, modifier: Modifier) {
    val screenW = LocalConfiguration.current.screenWidthDp.dp
    val itemW = minOf(84.dp, (screenW - 32.dp - 12.dp) / Tab.entries.size)
    val idx = c.tab.ordinal
    var last by remember { mutableIntStateOf(idx) }
    val forward = idx >= last
    SideEffect { last = idx }
    val start by animateDpAsState(itemW * idx, Motion.spring(0.8f, if (forward) 260f else 700f), label = "pillStart")
    val end by animateDpAsState(itemW * (idx + 1), Motion.spring(0.8f, if (forward) 700f else 260f), label = "pillEnd")
    Box(modifier.width(itemW * Tab.entries.size + 12.dp).height(72.dp).shadowSoft(RoundedCornerShape(36.dp)).glass(RoundedCornerShape(36.dp), strong = true).padding(6.dp)) {
        Box(Modifier.offset(x = start).width((end - start).coerceAtLeast(itemW * 0.6f)).fillMaxHeight().clip(RoundedCornerShape(30.dp)).background(C.text))
        Row(Modifier.fillMaxSize()) {
            Tab.entries.forEach { t ->
                val selected = t == c.tab
                val lbl = tabLabel(t)
                val color by animateColorAsState(if (selected) C.bg else C.dim, Motion.fade(220), label = "tabc")
                val iconScale by animateFloatAsState(if (selected) 1.08f else 1f, Motion.bouncy(), label = "tabs")
                Column(Modifier.width(itemW).fillMaxHeight().clip(RoundedCornerShape(30.dp)).pressable(haptic = Haptic.TICK) { c.tab = t }
                    .semantics { contentDescription = lbl }.testTag("tab-${t.name}"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                    Icon(TAB_ICONS[t]!!, color, 22.dp, Modifier.scale(iconScale))
                    FitText(lbl, color, 12.sp, if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

// ======================================================================= drawer (organic hierarchy §16.5)

@Composable
private fun Drawer(c: AppController, open: Boolean, close: () -> Unit) {
    val sheets = LocalSheets.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val slideSign = if (rtl) 1 else -1
    val scrim by animateFloatAsState(if (open) 1f else 0f, Motion.fade(320), label = "drawerScrim")
    if (scrim > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = scrim }.background(C.scrim).clickable(remember { MutableInteractionSource() }, null) { close() })
    if (open) BackHandler { close() }
    AnimatedVisibility(
        open,
        enter = slideInHorizontally(Motion.sheet) { slideSign * -it } + fadeIn(Motion.fade(220)),
        exit = slideOutHorizontally(Motion.sheet) { slideSign * -it } + fadeOut(Motion.fade(200)),
    ) {
        val w = c.chain.wallet()
        Column(
            Modifier.fillMaxHeight().widthIn(max = 334.dp).fillMaxWidth(0.85f)
                .glass(RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp), strong = true)
                .safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp).testTag("drawer"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 1. Active profile card (tappable directly to open Profile)
            if (w != null) {
                Row(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp)).pressable { close(); c.go(Screen.Detail(w.id)) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(w.name, 52.dp, Modifier.shared("avatar-${w.id}"), c.profilePhotoPath(w.id), c.profilePhotoRevision)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(w.name, color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("@" + shortAddress(w.address.toBase58()), color = C.dim, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    }
                    Icon(Ic.CHEVRON, C.dim, 18.dp)
                }
                SpacerH(8.dp)
                // 2. Accounts switcher + Add wallet
                Label(tr("Accounts", "账户", "खाते", "Cuentas", "الحسابات", "Comptes", "অ্যাকাউন্ট", "Contas", "Akun", "اکاؤنٹس"))
                c.wallets.filter { it.state == WalletState.ACTIVE }.forEach { x ->
                    AccountRow(c, x, x.id == w.id) { c.chain.select(x.id); close() }
                }
            } else {
                Text("Lock Wallet", color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).pressable { close(); c.startFlow(FlowMode.CREATE) }.padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(38.dp).clip(CircleShape).border(1.dp, C.glassBorder, CircleShape), contentAlignment = Alignment.Center) { Icon(Ic.PLUS, size = 18.dp) }
                Spacer(Modifier.width(12.dp))
                Text(tr("Add wallet", "添加钱包", "वॉलेट जोड़ें", "Añadir billetera", "إضافة محفظة", "Ajouter un portefeuille", "ওয়ালেট যোগ করুন", "Adicionar carteira", "Tambah dompet", "والیٹ شامل کریں"), color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }

            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(C.glassBorder))

            // 3. Identity & Fast Operations
            if (w != null) {
                DrawerItem(Ic.PERSON, tr("Profile", "个人资料", "प्रोफ़ाइल", "Perfil", "الملف الشخصي", "Profil", "প্রোফাইল", "Perfil", "Profil", "پروفائل")) {
                    close(); c.go(Screen.Detail(w.id))
                }
                DrawerItem(Ic.BOLT, tr("Lightning Send", "闪电发送", "त्वरित भेजें", "Envío Relámpago", "الإرسال السريع", "Envoi Éclair", "লাইটনিং সেন্ড", "Envio Relâmpago", "Kirim Kilat", "لائٹننگ سینڈ")) {
                    close(); c.error = null; c.go(Screen.LightningSend)
                }
            }
            DrawerItem(Ic.HISTORY, tr("Activity", "交易记录", "गतिविधि", "Actividad", "النشاط", "Activité", "কার্যকলাপ", "Atividade", "Aktivitas", "سرگرمی")) {
                close(); c.tab = Tab.HOME; c.homeSegment = 1
            }

            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(C.glassBorder))

            // 4. Protection, Configuration & Help
            DrawerItem(Ic.SHIELD, S.SECURITY_CENTER) { close(); c.go(Screen.SecurityCenter) }
            DrawerItem(Ic.SETTINGS, tabLabel(Tab.SETTINGS)) { close(); c.tab = Tab.SETTINGS }
            DrawerItem(Ic.HELP, tr("Help", "帮助", "सहायता", "Ayuda", "مساعدة", "Aide", "সহায়তা", "Ajuda", "Bantuan", "مدد")) {
                close(); sheets.show { HelpIndex() }
            }

            // 5. Separated emergency lock action at bottom
            if (c.vaultPresent) {
                SpacerH(4.dp)
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(C.glassBorder))
                DrawerItem(Ic.LOCK, S.LOCK_NOW) { close(); c.lockdown() }
            }
        }
    }
}

@Composable
private fun DrawerItem(ic: Ic, label: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).pressable(haptic = Haptic.TICK) { onClick() }.padding(vertical = 11.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).glass(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) { Icon(ic, size = 19.dp) }
        Spacer(Modifier.width(14.dp))
        Text(label, color = C.text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
    }

@Composable
private fun AccountRow(c: AppController, w: WalletInfo, selected: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (selected) C.glass else Color.Transparent).pressable { onClick() }
        .padding(horizontal = 10.dp, vertical = 10.dp).testTag("account-${w.name}"), verticalAlignment = Alignment.CenterVertically) {
        Avatar(w.name, 36.dp, photoPath = c.profilePhotoPath(w.id), photoRevision = c.profilePhotoRevision); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(w.name, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shortAddress(w.address.toBase58()), color = C.dim, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        if (selected) Icon(Ic.CHECK, size = 18.dp)
    }

@Composable
fun ColumnScope.HelpIndex() {
    val sheets = LocalSheets.current
    Text(tr("Help", "帮助", "सहायता", "Ayuda", "مساعدة", "Aide", "সহায়তা", "Ajuda", "Bantuan", "مدد"), color = C.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Help.INDEX.forEach { (group, topics) ->
        Label(group)
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp))) {
            topics.forEachIndexed { idx, t ->
                if (idx > 0) Divider()
                ListRow(t.title, onClick = { sheets.show { HelpBody(t) } })
            }
        }
    }
}

// ======================================================================= home tab

@Composable
private fun HomeTab(c: AppController, p: Platform, openDrawer: () -> Unit) {
    LaunchedEffect(c.foreground, c.chain.wallet()?.id, c.chain.config) {
        if (!c.foreground) return@LaunchedEffect
        while (isActive) { c.chain.safely { c.chain.refreshHome() }; delay(20_000) }
    }
    val w = c.chain.wallet()
    TopRow(c, p, w, openDrawer)
    HomeSecurityAttention(c)
    if (w == null) {
        Card {
            Body(S.HOME_EMPTY, C.text)
            PillButton(tr("Create a wallet", "创建钱包", "वॉलेट बनाएँ", "Crear una billetera", "إنشاء محفظة", "Créer un portefeuille", "ওয়ালেট তৈরি করুন", "Criar uma carteira", "Buat dompet", "والیٹ بنائیں"), Modifier.fillMaxWidth()) { c.startFlow(FlowMode.CREATE) }
            TextAction(tr("Add an existing wallet", "导入已有钱包", "मौजूदा वॉलेट जोड़ें", "Añadir billetera existente", "إضافة محفظة موجودة", "Importer un portefeuille existant", "বিদ্যমান ওয়ালেট যোগ করুন", "Adicionar uma carteira existente", "Tambahkan dompet yang ada", "موجودہ والیٹ شامل کریں"), Modifier.fillMaxWidth()) { c.startFlow(FlowMode.RESTORE) }
        }
        QuarantinedList(c)
        return
    }
    BalanceHeader(c)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        HomeAction(
            tr("Send", "发送", "भेजें", "Enviar", "إرسال", "Envoyer", "পাঠান", "Enviar", "Kirim", "بھیجیں"),
            Ic.SEND, "home-send", Modifier.weight(1f),
        ) { c.error = null; c.go(Screen.Send()) }
        HomeAction(
            tr("Receive", "收款", "प्राप्त करें", "Recibir", "استلام", "Recevoir", "গ্রহণ", "Receber", "Terima", "وصول"),
            Ic.RECEIVE, "home-receive", Modifier.weight(1f),
        ) { c.go(Screen.Receive) }
        HomeAction(
            tr("Stake", "质押", "स्टेक", "Stake", "رهن", "Stake", "স্টেক", "Stake", "Stake", "اسٹیک"),
            Ic.STAKE, "home-stake", Modifier.weight(1f),
        ) { c.error = null; c.go(Screen.StakeNew) }
        HomeAction(
            tr("Lightning Send", "闪电发送", "त्वरित भेजें", "Envío Relámpago", "الإرسال السريع", "Envoi Éclair", "লাইটনিং সেন্ড", "Envio Relâmpago", "Kirim Kilat", "لائٹننگ سینڈ"),
            Ic.BOLT, "home-lightning", Modifier.weight(1f), accented = true,
        ) { c.error = null; c.go(Screen.LightningSend) }
    }
    if (c.needsBackup(w)) BackupCard(c, w)
    (c.chain.balance as? Loadable.Failed)?.let {
        Notice(tr("Offline", "无网络连接", "ऑफ़लाइन", "Sin conexión", "غير متصل", "Hors ligne", "সংযোগ নেই", "Sem conexão", "Tanpa koneksi", "کنکশন نہیں"), Ic.GLOBE, Help.RPC)
    }
    val segTokens = tr("Tokens", "代币", "टोकन", "Tokens", "الرموز", "Jetons", "টোকেন", "Tokens", "Token", "ٹوکنز")
    val segActivity = tr("Activity", "活动", "गतिविधि", "Actividad", "النشاط", "Activité", "কার্যকলাপ", "Atividade", "Aktivitas", "سرگرمی")
    Segmented(listOf(segTokens, segActivity), c.homeSegment, segTags = listOf("Tokens", "Atividade")) { c.homeSegment = it }
    val rtlSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedContent(c.homeSegment, transitionSpec = {
        val d = (if (targetState > initialState) 1 else -1) * rtlSign
        (slideInHorizontally(Motion.slide) { d * it / 4 } + fadeIn()) togetherWith (slideOutHorizontally(Motion.slide) { -d * it / 4 } + fadeOut()) using SizeTransform(clip = false)
    }, label = "seg") { seg ->
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (seg == 0) Assets(c) else ActivityList(c, p)
        }
    }
    QuarantinedList(c)
    ErrorText(c.error)
}

@Composable
private fun HomeSecurityAttention(c: AppController) {
    if (!c.vaultPresent) return
    val warnings = buildList {
        if (c.legacyKekPinOnly) {
            add(tr(
                "This vault was created by an earlier version: the master key is PIN-protected without per-use strong biometrics. Back up and restore on a fresh install for full hardware protection.",
                "此保险库由旧版本创建：主密钥仅受 PIN 保护，未启用每次强生物识别。建议备份后重装恢复以启用最新保护。",
                "यह वॉल्ट पुराने संस्करण से बना है: मुख्य कुंजी केवल PIN से सुरक्षित है।",
                "Esta bóveda fue creada por una versión anterior: respalda y restaura para activar biometría por uso.",
                "أُنشئت هذه الخزنة بإصدار سابق: انسخ احتياطياً واستعد لتفعيل البصمة لكل استخدام.",
                "Ce coffre provient d’une version antérieure : sauvegardez et restaurez pour activer la biométrie par usage.",
                "এই ভল্টটি পুরনো সংস্করণে তৈরি: পূর্ণ সুরক্ষার জন্য ব্যাকআপ নিয়ে পুনরায় ইনস্টল করুন।",
                "Este cofre foi criado por uma versão anterior: a chave principal não exige biometria forte a cada uso e continua protegida pelo PIN. Para a proteção mais recente, faça o backup e restaure as carteiras em uma instalação nova.",
                "Brankas ini dibuat versi lama: cadangkan dan pulihkan ulang untuk proteksi terbaru.",
                "یہ والٹ پرانے ورژن سے بنایا گیا تھا: مکمل تحفظ کے لیے بیک اپ لے کر دوبارہ بحال کریں۔",
            ))
        }
        if (c.legacyKdfWalletCount > 0) {
            val n = c.legacyKdfWalletCount
            add(tr(
                "$n wallet(s) use legacy PIN KDF protection and will upgrade automatically after PIN unlock.",
                "有 $n 个钱包使用旧版 PIN 保护，将在下次 PIN 解锁后自动升级。",
                "$n वॉलेट में पुराना PIN संरक्षण है; PIN अनलॉक के बाद अपग्रेड होगा।",
                "Hay $n billetera(s) con protección PIN anterior; se actualizará tras desbloquear con PIN.",
                "توجد $n محفظة بحماية PIN سابقة؛ ستُرقى تلقائياً بعد الفتح برمز PIN.",
                "$n portefeuille(s) utilisent l’ancienne protection PIN ; mise à niveau au prochain PIN.",
                "${n}টি ওয়ালেটে পুরনো PIN সুরক্ষা রয়েছে; PIN আনলকের পর আপগ্রেড হবে।",
                "Há $n carteira(s) com a proteção de PIN de uma versão anterior. A atualização acontece após o desbloqueio por PIN.",
                "Ada $n dompet dengan proteksi PIN versi lama; diperbarui setelah buka PIN.",
                "$n والیٹس میں پرانا PIN تحفظ ہے جو PIN ان لاک کے بعد اپ گریڈ ہو جائے گا۔",
            ))
        } else if (c.legacyKdfWalletCount < 0) {
            add(tr(
                "Could not verify wallet PIN protection status. Check Security Center.",
                "无法核验钱包 PIN 保护状态，请查看安全中心。",
                "वॉलेट PIN सुरक्षा जाँची नहीं जा सकी। सुरक्षा केंद्र देखें।",
                "No se pudo verificar la protección PIN. Consulta el Centro de Seguridad.",
                "تعذر التحقق من حماية PIN. راجع مركز الأمان.",
                "Impossible de vérifier la protection PIN. Consultez le Centre de sécurité.",
                "PIN সুরক্ষা যাচাই করা যায়নি। নিরাপত্তা কেন্দ্র দেখুন।",
                "Não foi possível verificar a proteção de PIN das carteiras. Consulte a Central de Segurança.",
                "Gagal memeriksa status proteksi PIN. Buka Pusat Keamanan.",
                "PIN تحفظ چیک نہیں ہو سکا۔ سیکیورٹی سینٹر دیکھیں۔",
            ))
        }
        c.migrationWarning?.let { add(it) }
    }
    if (warnings.isEmpty()) return

    Card(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Ic.WARN, size = 20.dp)
            Text(tr("Security notice", "安全提示", "सुरक्षा ध्यान", "Atención de seguridad", "تنبيه أمني", "Alerte de sécurité", "নিরাপত্তা সতর্কতা", "Atenção de segurança", "Perhatian keamanan", "سیکیورٹی انتباہ"), color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Body(warnings.joinToString("\n\n"), C.text)
        TextAction(tr("View details in Security Center", "在安全中心查看详情", "सुरक्षा केंद्र में विवरण देखें", "Ver detalles en el Centro de Seguridad", "عرض التفاصيل في مركز الأمان", "Voir les détails dans le Centre de sécurité", "নিরাপত্তা কেন্দ্রে বিস্তারিত দেখুন", "Ver detalhes na Central de Segurança", "Lihat detail di Pusat Keamanan", "سیکیورٹی سینٹر میں تفصیلات دیکھیں"), Modifier.fillMaxWidth()) {
            c.go(Screen.SecurityCenter)
        }
    }
}

@Composable
private fun TopRow(c: AppController, p: Platform, w: WalletInfo?, openDrawer: () -> Unit) {
    val sheets = LocalSheets.current
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(CircleShape).pressable { openDrawer() }.testTag("avatar")) {
            Avatar(w?.name ?: "L", 40.dp, if (w != null) Modifier.shared("avatar-${w.id}") else Modifier, w?.let { c.profilePhotoPath(it.id) }, c.profilePhotoRevision)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.clip(CircleShape).pressable { sheets.show { AccountSheet(c) } }.padding(vertical = 2.dp).testTag("account-selector"), verticalAlignment = Alignment.CenterVertically) {
                Text(w?.name ?: "Lock Wallet", color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(4.dp)); Icon(Ic.CHEVRON_DOWN, C.dim, 16.dp)
            }
            if (w != null) Row(Modifier.clip(CircleShape).pressable(haptic = Haptic.CONFIRM) { p.copyAddress(w.address.toBase58()) }.testTag("copy-address"), verticalAlignment = Alignment.CenterVertically) {
                Text(shortAddress(w.address.toBase58()), color = C.dim, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(4.dp)); Icon(Ic.COPY, C.dim, 14.dp)
            }
        }
        CircleButton(Ic.SHIELD, S.SECURITY_CENTER, size = 40.dp, tag = "home-security") { c.go(Screen.SecurityCenter) }
    }
}

@Composable
private fun ColumnScope.AccountSheet(c: AppController) {
    val sheets = LocalSheets.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Accounts", "账户", "खाते", "Cuentas", "الحسابات", "Comptes", "অ্যাকাউন্ট", "Contas", "Akun", "اکاؤنٹس"), color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        HelpIcon(Help.ACCOUNT, 18.dp)
    }
    val sel = c.chain.wallet()?.id
    c.wallets.filter { it.state == WalletState.ACTIVE }.forEach { w -> AccountRow(c, w, w.id == sel) { c.chain.select(w.id); sheets.dismiss() } }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(tr("New", "新建", "नया", "Nueva", "جديدة", "Nouveau", "নতুন", "Nova", "Baru", "نیا"), Modifier.weight(1f), icon = Ic.PLUS) { sheets.dismiss(); c.startFlow(FlowMode.CREATE) }
        PillButton(tr("Import", "导入", "आयात", "Importar", "استيراد", "Importer", "ইমপোর্ট", "Importar", "Impor", "درآمد"), Modifier.weight(1f), icon = Ic.KEY, filled = false) { sheets.dismiss(); c.startFlow(FlowMode.RESTORE) }
    }
}

@Composable
private fun BalanceHeader(c: AppController) {
    val v = valuation(c)
    val hidden = c.hideBalance
    val loading = v.lamports == null && c.chain.balance !is Loadable.Failed
    val solAmount = (v.total ?: v.lamports)?.let { Amounts.toDecimal(it, 9) }
    val canToggle = !hidden && v.value != null && v.fiat != null
    val haptic = LocalHaptics.current
    val curCode = v.fiat?.name ?: tr("currency", "货币", "मुद्रा", "moneda", "عملة", "devise", "মুদ্রা", "moeda", "mata uang", "کرنسی")
    val unitLabel = if (c.balanceInSol) tr("View in $curCode", "按 $curCode 查看", "$curCode में देखें", "Ver en $curCode", "عرض بـ $curCode", "Voir en $curCode", "$curCode-এ দেখুন", "Ver em $curCode", "Lihat dalam $curCode", "$curCode میں دیکھیں")
    else tr("View in SOL", "按 SOL 查看", "SOL में देखें", "Ver en SOL", "عرض بـ SOL", "Voir en SOL", "SOL-এ দেখুন", "Ver em SOL", "Lihat dalam SOL", "SOL میں دیکھیں")
    val hideLabel = if (hidden) tr("Show balance", "显示余额", "बैलेंस दिखाएँ", "Mostrar saldo", "إظهار الرصيد", "Afficher le solde", "ব্যালেন্স দেখান", "Mostrar saldo", "Tampilkan saldo", "بیلنس دکھائیں")
    else tr("Hide balance", "隐藏余额", "बैलेंस छिपाएँ", "Ocultar saldo", "إخفاء الرصيد", "Masquer le solde", "ব্যালেন্স লুকান", "Ocultar saldo", "Sembunyikan saldo", "بیلنس چھپائیں")
    val exact = when {
        c.balanceInSol || v.value == null || v.fiat == null -> (v.total ?: v.lamports)?.let { Compact.exactSol(it) }
        else -> Compact.exactFiat(v.value, v.fiat)
    }
    val exactNow by rememberUpdatedState(exact)
    var showExact by remember { mutableStateOf(false) }
    LaunchedEffect(showExact) { if (showExact) { delay(4_000); showExact = false } }

    val hiddenDesc = tr("Hidden balance", "余额已隐藏", "बैलेंस छिपा हुआ", "Saldo oculto", "الرصيد مخفي", "Solde masqué", "ব্যালেন্স লুকানো", "Saldo oculto", "Saldo disembunyikan", "بیلنس پوشیدہ")
    val unavailWord = tr("unavailable", "不可用", "अनुपलब्ध", "no disponible", "غير متاح", "indisponible", "অনুপলব্ধ", "indisponível", "tidak tersedia", "غیر دستیاب")
    val balPrefix = tr("Balance: ", "余额：", "शेष: ", "Saldo: ", "الرصيد: ", "Solde : ", "ব্যালেন্স: ", "Saldo: ", "Saldo: ", "بیلنس: ")

    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr("Total balance", "总余额", "कुल शेष", "Saldo total", "الرصيد الإجمالي", "Solde total", "মোট ব্যালেন্স", "Saldo total", "Saldo total", "کل بیلنس"), color = C.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Box(
            Modifier.clip(RoundedCornerShape(20.dp))
                .pointerInput(canToggle, hidden) {
                    var lastUp = 0L
                    var lastToggledUnit = false
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var longPressed = false
                        val up = try {
                            withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                        } catch (_: PointerEventTimeoutCancellationException) { longPressed = true; null }
                        if (longPressed) {
                            if (!hidden && exactNow != null) { haptic(Haptic.PRESS); showExact = true }
                            waitForUpOrCancellation()?.consume(); lastUp = 0L
                            return@awaitEachGesture
                        }
                        if (up == null) return@awaitEachGesture
                        up.consume()
                        val t = up.uptimeMillis
                        if (lastUp != 0L && t - lastUp <= viewConfiguration.doubleTapTimeoutMillis) {
                            if (lastToggledUnit) c.toggleBalanceUnit()
                            haptic(Haptic.CONFIRM); c.setHideBalancePref(!c.hideBalance)
                            lastUp = 0L; lastToggledUnit = false
                        } else {
                            lastToggledUnit = canToggle && !c.hideBalance
                            if (lastToggledUnit) { haptic(Haptic.TICK); c.toggleBalanceUnit() }
                            lastUp = t
                        }
                    }
                }
                .semantics {
                    contentDescription = if (hidden) hiddenDesc else balPrefix + (exact ?: unavailWord)
                    customActions = buildList {
                        if (canToggle) add(CustomAccessibilityAction(unitLabel) { c.toggleBalanceUnit(); true })
                        add(CustomAccessibilityAction(hideLabel) { c.setHideBalancePref(!hidden); true })
                    }
                }
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("price"),
            contentAlignment = Alignment.Center,
        ) {
            val heroMode = when {
                loading -> "loading"
                hidden -> "hidden"
                c.balanceInSol && solAmount != null -> "value"
                !c.balanceInSol && ((v.value != null && v.fiat != null) || (v.total ?: v.lamports) != null) -> "value"
                else -> "empty"
            }
            val heroText = when {
                c.balanceInSol -> solAmount?.let { formatSolEquivalent(it) }
                v.value != null && v.fiat != null -> formatFiat(v.value, v.fiat)
                (v.total ?: v.lamports) != null -> Compact.sol(v.total ?: v.lamports!!, Compact.enabled)
                else -> null
            }
            val heroSp = when {
                c.balanceInSol -> HERO_SIZE - 2
                v.value != null && v.fiat != null -> HERO_SIZE
                else -> HERO_SIZE - 4
            }
            AnimatedContent(
                targetState = heroMode,
                transitionSpec = {
                    (fadeIn(Motion.fade(220)) + scaleIn(Motion.smooth(), initialScale = 0.96f)) togetherWith
                        (fadeOut(Motion.fade(160)) + scaleOut(Motion.smooth(), targetScale = 0.96f))
                },
                label = "heroMode",
            ) { mode ->
                when (mode) {
                    "loading" -> Skeleton(Modifier.fillMaxWidth(0.66f).height(50.dp), RoundedCornerShape(16.dp))
                    "hidden" -> Text("••••••", color = C.text, fontSize = HERO_SIZE.sp, fontWeight = FontWeight.Black)
                    "value" -> AnimatedNumber(heroText ?: "—", heroSp)
                    else -> Text("—", color = C.text, fontSize = HERO_SIZE.sp, fontWeight = FontWeight.Black)
                }
            }
        }
        val quoteOff = tr("Live quote off", "实时行情已关闭", "लाइव भाव बंद", "Cotización desactivada", "السعر المباشر متوقف", "Cours désactivé", "লাইভ দর বন্ধ", "Cotação desligada", "Harga langsung mati", "لائیو قیمت بند")
        val quoteUnavail = tr("Quote unavailable", "行情不可用", "भाव अनुपलब्ध", "Cotización no disponible", "السعر غير متاح", "Cours indisponible", "দর পাওয়া যায়নি", "Cotação indisponível", "Harga tidak tersedia", "قیمت دستیاب نہیں")
        val balUnavail = tr("Balance unavailable", "余额不可用", "शेष अनुपलब्ध", "Saldo no disponible", "الرصيد غير متاح", "Solde indisponible", "ব্যালেন্স পাওয়া যায়নি", "Saldo indisponível", "Saldo tidak tersedia", "بیلنس دستیاب نہیں")
        val secondaryLine = when {
            hidden -> tr("Double-tap to reveal", "双击显示余额", "दिखाने के लिए दो बार टैप करें", "Toca dos veces para mostrar", "انقر مرتين للإظهار", "Touchez deux fois pour afficher", "দেখতে দুবার ট্যাপ করুন", "Toque duas vezes para mostrar", "Ketuk dua kali untuk menampilkan", "دکھانے کے لیے ڈبل ٹیپ کریں")
            showExact && exact != null -> exact
            c.balanceInSol && v.stale -> tr("Stale quote", "行情未更新", "पुराना भाव", "Cotización atrasada", "سعر قديم", "Cours ancien", "পুরনো দর", "Cotação desatualizada", "Harga belum diperbarui", "پرانی قیمت")
            c.balanceInSol && v.value != null && v.fiat != null -> formatFiat(v.value, v.fiat)
            c.balanceInSol && !c.priceEnabled -> quoteOff
            c.balanceInSol && c.chain.balance is Loadable.Failed -> balUnavail
            c.balanceInSol -> quoteUnavail
            v.lamports != null && v.value != null -> Compact.sol(v.total ?: v.lamports, Compact.enabled)
            !c.priceEnabled -> quoteOff
            v.lamports != null && c.chain.balance !is Loadable.Failed -> quoteUnavail
            c.chain.balance is Loadable.Failed -> balUnavail
            else -> tr("Loading…", "加载中…", "लोड हो रहा है…", "Cargando…", "جارٍ التحميل…", "Chargement…", "লোড হচ্ছে…", "Carregando…", "Memuat…", "لوڈ ہو رہا ہے…")
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(secondaryLine, color = C.dim, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("sol-line"))
            if (!hidden && v.change != null) {
                val pctZero = v.change.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_EVEN).signum() == 0
                val col by animateColorAsState(if (pctZero) C.dim else if (v.change.signum() > 0) C.up else C.down, Motion.soft(), label = "chg")
                val sheets = LocalSheets.current
                Chip(formatPct(v.change) + " 24 h", Modifier.testTag("price-24h"), color = col) { sheets.show { HelpBody(Help.CHANGE_24H) } }
            }
            if (v.stale && !hidden && v.value != null) {
                Chip(tr("stale quote", "行情延迟", "पुराना भाव", "cotización atrasada", "سعر متأخر", "cours retardé", "বিলম্বিত দর", "cotação atrasada", "harga tertunda", "تاخیر شدہ قیمت"), icon = Ic.CLOCK)
            }
        }
        if (!hidden && v.lamports != null && ((v.staked ?: 0L) > 0L || (v.staked == null && c.chain.stakes is Loadable.Failed))) BalanceBreakdown(v)
    }
}

/**
 * Equal-width quick-action tile under the balance (§3.5, §16.4).
 * Supports clean 2-line wrapping so multi-word actions ("Envio Relâmpago", "Lightning Send")
 * align on the exact same circle grid and baseline without tiny squeezed fonts.
 */
@Composable
private fun HomeAction(
    label: String,
    ic: Ic,
    tag: String,
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .pressable(haptic = Haptic.PRESS, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(58.dp)
                .shadowSoft(CircleShape)
                .glass(CircleShape, strong = true)
                .then(if (accented) Modifier.border(1.3.dp, C.text.copy(alpha = 0.42f), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(ic, size = 24.dp)
        }
        BasicText(
            label,
            modifier = Modifier.fillMaxWidth(),
            style = TextStyle(
                color = C.text,
                fontSize = 12.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.5.sp, stepSize = 0.5.sp),
        )
    }
}

fun solEquivalent(valueFiat: BigDecimal?, solPriceFiat: BigDecimal?): BigDecimal? {
    if (valueFiat == null || solPriceFiat == null || valueFiat.signum() < 0 || solPriceFiat.signum() <= 0) return null
    if (valueFiat.signum() == 0) return BigDecimal.ZERO
    return runCatching { valueFiat.divide(solPriceFiat, 9, RoundingMode.HALF_EVEN) }.getOrNull()
}

private fun formatSolEquivalent(value: BigDecimal): String = Compact.solDecimal(value, Compact.enabled)

@Composable
private fun BalanceBreakdown(v: Valuation) {
    val unavail = tr("unavailable", "不可用", "अनुपलब्ध", "no disponible", "غير متاح", "indisponible", "অনুপলব্ধ", "indisponível", "tidak tersedia", "غیر دستیاب")
    Row(Modifier.fillMaxWidth().widthIn(max = 420.dp).glass(RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp).testTag("balance-breakdown"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Available", "可用", "उपलब्ध", "Disponible", "المتاح", "Disponible", "উপলব্ধ", "Disponível", "Tersedia", "دستیاب"), color = C.dim, fontSize = 11.sp)
            Box(Modifier.testTag("bal-liquid")) { FitText(Compact.sol(v.lamports ?: 0, Compact.enabled), C.text, 13.sp, FontWeight.SemiBold) }
        }
        Box(Modifier.width(1.dp).height(26.dp).background(C.glassBorder))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Staked", "质押中", "स्टेक में", "En stake", "في الرهن", "En stake", "স্টেকে", "Em stake", "Di stake", "اسٹیک میں"), color = C.dim, fontSize = 11.sp)
            Box(Modifier.testTag("bal-staked")) { FitText(v.staked?.let { Compact.sol(it, Compact.enabled) } ?: unavail, C.text, 13.sp, FontWeight.SemiBold) }
        }
        v.lastEpochReward?.let { r ->
            Box(Modifier.width(1.dp).height(26.dp).background(C.glassBorder))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tr("Last epoch", "上纪元奖励", "पिछला एपोक", "Última época", "آخر حقبة", "Dernière époque", "গত এপোক", "Última época", "Epoch lalu", "پچھلا ایپوک"), color = C.dim, fontSize = 11.sp)
                Box(Modifier.testTag("bal-reward")) { FitText("+" + Compact.sol(r, Compact.enabled), C.up, 13.sp, FontWeight.SemiBold) }
            }
        }
        HelpIcon(Help.TOTAL_BALANCE, 14.dp)
    }
}

@Composable
private fun BackupCard(c: AppController, w: WalletInfo) =
    Row(Modifier.fillMaxWidth().glass().pressable { c.exportResult = null; c.go(Screen.Authorize(AuthPurpose.ExportLwrp(w.id))) }.padding(16.dp).testTag("backup-card"),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(C.text), contentAlignment = Alignment.Center) { Icon(Ic.SHIELD, C.bg, 22.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Back up wallet", "请立即备份", "बैकअप लें", "Haz el respaldo", "انسخ احتياطياً", "Sauvegarder", "ব্যাকআপ নিন", "Faça o backup", "Buat cadangan", "بیک اپ لیں"), color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Chip(tr("Required", "必需", "अनिवार्य", "Obligatorio", "إلزامي", "Requis", "আবশ্যক", "Obrigatório", "Wajib", "لازمی"), inverted = true)
            }
        }
        HelpIcon(Help.BACKUP_REQUIRED, 16.dp)
    }

@Composable
fun Segmented(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    segTags: List<String>? = null,
    onSelect: (Int) -> Unit,
) {
    var widthPx by remember { mutableIntStateOf(0) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val seg = if (options.isEmpty()) 0 else widthPx / options.size
    val rawTarget = if (rtl && options.isNotEmpty()) seg * (options.size - 1 - selected) else seg * selected
    val x by androidx.compose.animation.core.animateIntAsState(rawTarget, Motion.spring(0.75f, 500f), label = "seg")
    Box(modifier.fillMaxWidth().height(44.dp).glass(CircleShape).padding(4.dp).onSizeChanged { widthPx = it.width }) {
        Box(Modifier.offset { IntOffset(x, 0) }.fillMaxHeight().fillMaxWidth(1f / options.size).clip(CircleShape).background(C.text))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, o ->
                val col by animateColorAsState(if (i == selected) C.bg else C.dim, Motion.fade(220), label = "segc")
                val tag = segTags?.getOrNull(i) ?: o
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).pressable(haptic = Haptic.TICK) { onSelect(i) }.testTag("seg-$tag"), contentAlignment = Alignment.Center) {
                    FitText(o, col, 14.sp, FontWeight.SemiBold)
                }
            }
        }
    }
}

// ======================================================================= assets (SOL + tokens)

@Composable
private fun Assets(c: AppController) {
    val v = valuation(c)
    val loading = v.lamports == null && c.chain.balance !is Loadable.Failed
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Tokens", "代币", "टोकन", "Tokens", "الرموز", "Jetons", "টোকেন", "Tokens", "Token", "ٹوکنز"), color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        HelpIcon(Help.TOKENS, 16.dp)
    }
    Column(Modifier.fillMaxWidth().glass().animateContentSize(Motion.soft()).padding(vertical = 6.dp, horizontal = 4.dp)) {
        if (loading) repeat(3) { Box(Modifier.padding(horizontal = 12.dp)) { SkeletonRow() } }
        else {
            AssetRow(
                logo = { SolLogo(44.dp, Modifier.shared("logo-sol")) },
                name = "Solana",
                sub = if (c.hideBalance) "••••" else (v.lamports?.let { Compact.sol(it, Compact.enabled) } ?: "—"),
                right = if (c.hideBalance) "••••" else (v.liquidValue?.let { formatFiat(it, v.fiat!!) } ?: ""),
                change = v.change.takeIf { !c.hideBalance },
                tag = "asset-sol",
            ) { c.error = null; c.go(Screen.Send()) }
            TokenRows(c)
        }
    }
}

@Composable
fun AssetRow(logo: @Composable () -> Unit, name: String, sub: String, right: String, change: BigDecimal?, tag: String? = null, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).pressable(haptic = Haptic.TICK) { onClick() }.padding(horizontal = 12.dp, vertical = 10.dp)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        logo(); Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = C.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = C.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = 168.dp), horizontalAlignment = Alignment.End) {
            if (right.isNotEmpty()) AnimatedNumber(right, 16, C.text, FontWeight.SemiBold)
            if (change != null) {
                val col by animateColorAsState(if (change.signum() >= 0) C.up else C.down, Motion.soft(), label = "rowchg")
                AnimatedNumber(formatPct(change), 13, col, FontWeight.Medium)
            }
        }
    }

@Composable
fun SolLogo(size: Dp = 44.dp, modifier: Modifier = Modifier) {
    val fg = C.bg
    Box(modifier.size(size).clip(CircleShape).background(C.text), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size * 0.5f)) {
            val w = this.size.width; val h = this.size.height; val bar = h * 0.2f; val skew = w * 0.18f
            for (k in 0..2) {
                val y = k * (h - bar) / 2
                val path = Path().apply {
                    if (k == 1) { moveTo(0f, y); lineTo(w - skew, y); lineTo(w, y + bar); lineTo(skew, y + bar) }
                    else { moveTo(skew, y); lineTo(w, y); lineTo(w - skew, y + bar); lineTo(0f, y + bar) }
                    close()
                }
                drawPath(path, fg)
            }
        }
    }
}

// ======================================================================= activity

@Composable
fun ActivityList(c: AppController, p: Platform) {
    val items = c.chain.activity
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Activity", "活动", "गतिविधि", "Actividad", "النشاط", "Activité", "কার্যকলাপ", "Atividade", "Aktivitas", "سرگرمی"), color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        HelpIcon(Help.TX_STATUS, 16.dp)
    }
    if (items.isEmpty()) {
        Column(Modifier.fillMaxWidth().glass().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Ic.HISTORY, C.dim, 28.dp)
            Body(
                if (c.chain.balance is Loadable.Failed) tr("Offline right now.", "当前无连接。", "अभी ऑफ़लाइन है।", "Sin conexión ahora.", "لا يوجد اتصال الآن.", "Hors ligne pour le moment.", "এখন সংযোগ নেই।", "Sem conexão agora.", "Sedang offline.", "اس وقت کنکشن نہیں ہے۔")
                else tr("No transactions yet.", "暂无交易记录。", "अभी कोई ट्रांज़ैक्शन नहीं।", "Aún no hay transacciones.", "لا توجد معاملات بعد.", "Aucune transaction pour l’instant.", "এখনো কোনো লেনদেন নেই।", "Nenhuma transação ainda.", "Belum ada transaksi.", "ابھی کوئی ٹرانزیکشن نہیں۔"),
                align = TextAlign.Center,
            )
        }
        return
    }
    Column(Modifier.fillMaxWidth().glass().padding(vertical = 6.dp, horizontal = 4.dp)) {
        items.take(15).forEach { a -> ActivityRow(a) { if (a.local != null) c.go(Screen.TxStatus(a.signature)) else a.url?.let(p.openUrl) } }
    }
}

@Composable
private fun ActivityRow(a: Activity, onClick: () -> Unit) {
    val incoming = a.amount?.startsWith("+") == true
    val dateFmt = remember(I18n.lang) { SimpleDateFormat("dd MMM, HH:mm", I18n.lang.locale) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).pressable(haptic = Haptic.TICK) { onClick() }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
            Icon(when { a.failed -> Ic.X_CIRCLE; incoming -> Ic.ARROW_DOWN; a.amount?.startsWith("−") == true || a.amount?.startsWith("-") == true -> Ic.ARROW_UP; else -> Ic.BOLT }, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.title, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(a.status + (a.timeMs?.let { " · " + dateFmt.format(Date(it)) } ?: ""), color = C.dim, fontSize = 12.sp)
        }
        a.amount?.let { Text(it, color = if (a.failed) C.dim else C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun QuarantinedList(c: AppController) {
    val q = c.wallets.filter { it.state == WalletState.QUARANTINED }
    if (q.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(tr("Quarantined", "已隔离", "क्वारंटीन में", "En cuarentena", "في الحجر", "En quarantaine", "কোয়ারেন্টাইনে", "Em quarentena", "Karantina", "قرنطینہ میں"))
        HelpIcon(Help.QUARANTINE, 14.dp)
    }
    Column(Modifier.fillMaxWidth().glass()) { q.forEach { w -> ListRow(w.name, Ic.WARN, shortAddress(w.address.toBase58())) { c.go(Screen.Detail(w.id)) } } }
}

// ======================================================================= receive (fixes BF-5)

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
        val matrix = remember(address) {
            QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H))
        }
        val appear by animateFloatAsState(1f, Motion.spring(0.6f, 300f), label = "qr")
        Column(Modifier.fillMaxWidth().glass().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(250.dp).graphicsLayer { scaleX = appear; scaleY = appear }.clip(RoundedCornerShape(24.dp)).background(Color.White).padding(14.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().testTag("qr")) {
                    val cell = size.width / matrix.width
                    for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix[x, y]) {
                        drawRoundRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f), androidx.compose.ui.geometry.CornerRadius(cell * 0.2f))
                    }
                }
                Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(Color.Black), contentAlignment = Alignment.Center) { Icon(Ic.LOCK, Color.White, 18.dp) }
                }
            }
            Text(w.name, color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Mono(groupedAddress(address), C.text, 15, Modifier.fillMaxWidth())
        }
        Notice(S.RECEIVE_NOTE, Ic.INFO)
        Primary(S.COPY_ADDRESS, icon = Ic.COPY, tag = "copy") { p.copyAddress(address) }
    }
}
