package com.lockwallet.app.ui

import com.lockwallet.app.ui.foundation.SectionCaption
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.AuthPurpose
import com.lockwallet.app.FlowMode
import com.lockwallet.app.Screen
import com.lockwallet.app.SettingsSection
import com.lockwallet.app.Tab
import com.lockwallet.app.update.AppUpdater
import com.lockwallet.custody.local.CheckStatus
import com.lockwallet.custody.local.api.RecoveryPasswords
import com.lockwallet.custody.local.storage.WalletState
import com.lockwallet.data.price.Fiat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings (Ajustes): profile card + organically ordered section groups (§16.5) + live 10-language selector (§15.2).
 */
@Composable
fun SettingsTab(c: AppController, p: Platform) {
    Row(Modifier.padding(top = 8.dp)) {
        Title(tr("Settings", "设置", "सेटिंग्स", "Ajustes", "الإعدادات", "Réglages", "সেটিংস", "Ajustes", "Pengaturan", "سیٹنگز"))
    }

    c.chain.wallet()?.let { w ->
        Row(Modifier.fillMaxWidth().surface().pressable { c.go(Screen.Detail(w.id)) }.padding(16.dp).testTag("profile-card"),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(w.name, 52.dp, Modifier, photoPath = c.profilePhotoPath(w.id), photoRevision = c.profilePhotoRevision)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(w.name, color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("View profile", "查看个人资料", "प्रोफ़ाइल देखें", "Ver perfil", "عرض الملف الشخصي", "Voir le profil", "প্রোফাইল দেখুন", "Ver perfil", "Lihat profil", "پروفائل دیکھیں"), color = C.dim, fontSize = 14.sp)
            }
            Icon(Ic.CHEVRON, C.dim, 18.dp)
        }
    }

    fun open(s: SettingsSection) {
        if (s == SettingsSection.LIGHTNING) c.openLightningSettings()
        else { c.error = null; c.chain.notice = null; c.go(Screen.Settings(s)) }
    }
    Group {
        SECTIONS.forEachIndexed { i, (sec, ic) ->
            if (i > 0) Divider()
            ListRow(sectionTitle(sec), ic, tag = "settings-${sec.name.lowercase()}") { open(sec) }
        }
    }
}

/** Organic ordering (§16.5): Accounts → Security → Lightning Send → Privacy → Currency → Appearance (Theme & Language) → About. */
private val SECTIONS = listOf(
    SettingsSection.WALLETS to Ic.WALLET,
    SettingsSection.SECURITY to Ic.SHIELD,
    SettingsSection.LIGHTNING to Ic.BOLT,
    SettingsSection.PRIVACY to Ic.EYE_OFF,
    SettingsSection.CURRENCY to Ic.COIN,
    SettingsSection.APPEARANCE to Ic.MOON,
    SettingsSection.ABOUT to Ic.INFO,
)

private fun sectionTitle(s: SettingsSection): String = when (s) {
    SettingsSection.WALLETS -> tr("Wallets", "钱包管理", "वॉलेट", "Billeteras", "المحافظ", "Portefeuilles", "ওয়ালেটসমূহ", "Carteiras", "Dompet", "والیٹس")
    SettingsSection.SECURITY -> tr("Security", "安全与保护", "सुरक्षा", "Seguridad", "الأمان", "Sécurité", "নিরাপত্তা", "Segurança", "Keamanan", "سیکیورٹی")
    SettingsSection.LIGHTNING -> tr("Lightning Send", "闪电发送", "त्वरित भेजें", "Envío Relámpago", "الإرسال السريع", "Envoi Éclair", "লাইটনিং সেন্ড", "Envio Relâmpago", "Kirim Kilat", "لائٹننگ سینڈ")
    SettingsSection.PRIVACY -> tr("Privacy", "隐私与节点", "गोपनीयता", "Privacidad", "الخصوصية", "Confidentialité", "গোপনীয়তা", "Privacidade", "Privasi", "پرائیویسی")
    SettingsSection.CURRENCY -> tr("Currency", "计价货币", "मुद्रा", "Moneda", "العملة", "Devise", "মুদ্রা", "Moeda", "Mata uang", "کرنسی")
    SettingsSection.APPEARANCE -> tr("Appearance & Language", "外观与语言", "दिखावट और भाषा", "Apariencia e idioma", "المظهر واللغة", "Apparence et langue", "চেহারা ও ভাষা", "Aparência", "Tampilan & bahasa", "ظاہری شکل اور زبان")
    SettingsSection.ABOUT -> tr("About", "关于与更新", "बारे में", "Acerca de", "حول", "À propos", "সম্পর্কে", "Sobre", "Tentang", "تعارف")
}

@Composable
fun SettingsSectionScreen(c: AppController, p: Platform, section: SettingsSection) {
    if (section == SettingsSection.LIGHTNING) {
        LightningSettingsScreen(c)
        return
    }
    val sheets = LocalSheets.current
    Screen(sectionTitle(section), onBack = { c.error = null; c.tab = Tab.SETTINGS; c.home() }) {
        when (section) {
            SettingsSection.WALLETS -> {
                val all = c.wallets
                val qSuffix = tr(" · quarantined", " · 已隔离", " · क्वारंटीन", " · cuarentena", " · محجورة", " · quarantaine", " · কোয়ারেন্টাইন", " · quarentena", " · karantina", " · قرنطینہ")
                if (all.isNotEmpty()) Group(S.CUSTODY_LOCAL, Help.ACCOUNT) {
                    all.forEachIndexed { i, w ->
                        if (i > 0) Divider()
                        ListRow(
                            w.name, Ic.WALLET,
                            value = shortAddress(w.address.toBase58()) + if (w.state == WalletState.QUARANTINED) qSuffix else "",
                            tag = "wallet-${w.name}",
                        ) { c.go(Screen.Detail(w.id)) }
                    }
                }
                Group(tr("Add", "添加", "जोड़ें", "Añadir", "إضافة", "Ajouter", "যোগ করুন", "Adicionar", "Tambah", "شامل کریں")) {
                    ListRow(tr("Create wallet", "创建钱包", "वॉलेट बनाएँ", "Crear billetera", "إنشاء محفظة", "Créer un portefeuille", "ওয়ালেট তৈরি করুন", "Criar carteira", "Buat dompet", "والیٹ بنائیں"), Ic.PLUS, tag = "wallet-create") { c.startFlow(FlowMode.CREATE) }
                    Divider()
                    ListRow(tr("Import wallet", "导入钱包", "वॉलेट आयात करें", "Importar billetera", "استيراد محفظة", "Importer un portefeuille", "ওয়ালেট ইমপোর্ট করুন", "Importar carteira", "Impor dompet", "والیٹ درآمد کریں"), Ic.KEY, tag = "wallet-import") { c.startFlow(FlowMode.RESTORE) }
                }
            }
            SettingsSection.SECURITY -> {
                Group {
                    ListRow(S.SECURITY_CENTER, Ic.SHIELD, help = Help.SECURITY_CENTER, tag = "security-center") { c.go(Screen.SecurityCenter) }
                }
                if (c.vaultPresent) Group(tr("Access", "解锁与锁定", "पहुँच", "Acceso", "الوصول", "Accès", "অ্যাক্সেস", "Acesso", "Akses", "رسائی")) {
                    val digitsVal = tr("${c.pinLength} digits", "${c.pinLength} 位数字", "${c.pinLength} अंक", "${c.pinLength} dígitos", "${c.pinLength} أرقام", "${c.pinLength} chiffres", "${c.pinLength} সংখ্যা", "${c.pinLength} dígitos", "${c.pinLength} digit", "${c.pinLength} ہندسے")
                    ListRow(tr("Vault PIN", "保险库 PIN", "वॉल्ट PIN", "PIN de la bóveda", "رمز PIN للخزنة", "PIN du coffre", "ভল্ট PIN", "PIN do cofre", "PIN brankas", "والٹ PIN"), Ic.KEY, value = digitsVal, help = Help.PIN, chevron = false, tag = "pin-info")
                    if (c.bioCapable) {
                        Divider()
                        ToggleRow(tr("Unlock with biometrics", "使用生物识别解锁查看", "बायोमेट्रिक से अनलॉक करें", "Desbloquear con huella", "فتح بالبصمة", "Déverrouiller par biométrie", "বায়োমেট্রিকে আনলক", "Desbloquear com digital", "Buka dengan sidik jari", "بائیومیٹرک سے ان لاک"), c.bioEnabled, Ic.FINGER, help = Help.BIO_UNLOCK, tag = "bio-toggle") { c.setBiometricUnlock(it) }
                        if (c.bioEnabled && !c.bioReady) {
                            Text(tr("Biometrics unavailable right now. Use your PIN.", "当前生物识别不可用，请使用 PIN。", "अभी बायोमेट्रिक अनुपलब्ध है। PIN का उपयोग करें।", "Huella no disponible ahora. Usa el PIN.", "البصمة غير متاحة الآن. استخدم رمز PIN.", "Biométrie indisponible. Utilisez le PIN.", "এখন বায়োমেট্রিক অনুপলব্ধ। PIN ব্যবহার করুন।", "Digital indisponível agora. Use o PIN.", "Sidik jari tidak tersedia saat ini. Gunakan PIN.", "بائیومیٹرک اس وقت دستیاب نہیں۔ PIN استعمال کریں۔"), color = C.dim, fontSize = 13.sp, modifier = Modifier.padding(start = 68.dp, end = 16.dp, bottom = 10.dp))
                        }
                        val win = c.bioWindowHours
                        if (c.bioEnabled && win != null) {
                            Divider()
                            SegmentHeader(tr("Require PIN every", "要求重输 PIN 间隔", "इतने समय पर PIN माँगें", "Exigir PIN cada", "طلب PIN كل", "Exiger le PIN toutes les", "PIN চাওয়ার ব্যবধান", "Exigir PIN a cada", "Minta PIN setiap", "ہر اتنے وقت بعد PIN مانگیں"), Help.BIO_WINDOW)
                            val opts = com.lockwallet.custody.local.bio.BioVault.WINDOWS_H
                            Segmented(opts.map { "$it h" }, opts.indexOf(win).coerceAtLeast(0), Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) { c.setBioWindow(opts[it]) }
                        }
                    }
                    Divider()
                    SegmentHeader(tr("Lock after inactivity", "无操作自动锁定", "निष्क्रियता के बाद लॉक", "Bloquear tras inactividad", "القفل بعد عدم النشاط", "Verrouiller après inactivité", "নিষ্ক্রিয়তার পর লক", "Bloquear após inatividade", "Kunci setelah tidak aktif", "غیر فعالیت کے بعد لاک"), Help.AUTO_LOCK)
                    val opts = com.lockwallet.app.IDLE_LOCK_OPTIONS
                    Segmented(opts.map { "$it min" }, opts.indexOf(c.idleLockMinutes).coerceAtLeast(0),
                        Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).testTag("idle-lock")) { c.setIdleLockPref(opts[it]) }
                    Divider()
                    ListRow(S.LOCK_NOW, Ic.LOCK, help = Help.LOCKDOWN, tag = "lock-now") { c.lockdown() }
                }
                if (c.vaultPresent) SendProtectionsGroup(c)
                c.chain.wallet()?.takeIf { it.state == WalletState.ACTIVE }?.let { w ->
                    val bkpLabel = tr("Backup · ${w.name}", "备份 · ${w.name}", "बैकअप · ${w.name}", "Respaldo · ${w.name}", "نسخ احتياطي · ${w.name}", "Sauvegarde · ${w.name}", "ব্যাকআপ · ${w.name}", "Backup · ${w.name}", "Cadangan · ${w.name}", "بیک اپ · ${w.name}")
                    Group(bkpLabel, Help.PHRASE) {
                        if (w.isMnemonic) { ListRow(S.VIEW_PHRASE, Ic.EYE, tag = "view-phrase") { c.go(Screen.Authorize(AuthPurpose.RevealPhrase(w.id))) }; Divider() }
                        ListRow(S.EXPORT_LWRP, Ic.FILE, help = Help.LWRP, tag = "export") { c.exportResult = null; c.go(Screen.Authorize(AuthPurpose.ExportLwrp(w.id))) }
                    }
                }
            }
            SettingsSection.PRIVACY -> {
                val cfgWord = tr("Configured", "已配置", "कॉन्फ़िगर किया गया", "Configurado", "مُعَدّ", "Configuré", "কনফিগার করা", "Configurado", "Terkonfigurasi", "ترتیب شدہ")
                val offWord = tr("Off", "未启用", "बंद", "Desactivado", "متوقف", "Désactivé", "বন্ধ", "Desligado", "Mati", "بند")
                val customWord = tr("Custom", "自定义", "कस्टम", "Propio", "مخصص", "Personnalisé", "কাস্টম", "Próprio", "Kustom", "کسٹم")
                val defWord = tr("Default", "默认", "डिफ़ॉल्ट", "Predeterminado", "افتراضي", "Par défaut", "ডিফল্ট", "Padrão", "Bawaan", "ڈیفالٹ")
                Group {
                    ListRow(tr("Confidential balance", "隐私余额", "गोपनीय शेष", "Saldo confidencial", "الرصيد السري", "Solde confidentiel", "গোপনীয় ব্যালেন্স", "Saldo confidencial", "Saldo rahasia", "خفیہ بیلنس"), Ic.RINGS, value = if (c.prefs.customSpr) cfgWord else offWord, tag = "privacy-ring") {
                        c.error = null; c.chain.notice = null; c.tab = Tab.PRIVACY; c.home()
                    }
                    Divider()
                    ListRow(tr("Network server", "网络服务器", "नेटवर्क सर्वर", "Servidor de red", "خادم الشبكة", "Serveur réseau", "নেটওয়ার্ক সার্ভার", "Servidor da rede", "Server jaringan", "نیٹ ورک سرور"), Ic.GLOBE, value = if (c.prefs.customRpc) customWord else defWord, help = Help.RPC, tag = "network") {
                        c.chain.notice = null; c.error = null; c.go(Screen.Network)
                    }
                }
                Body(tr(
                    "Zero telemetry, accounts, or proprietary backend. Lock Wallet connects only to Solana Mainnet and, when live quotes are on, Coinbase or Kraken.",
                    "无遥测、无账号、无自有服务器。应用仅连接 Solana 主网，并在开启实时行情时连接 Coinbase 或 Kraken。",
                    "कोई टेलीमेट्री, खाता या निजी सर्वर नहीं। ऐप केवल Solana और Coinbase/Kraken से जुड़ता है।",
                    "Sin telemetría, cuenta ni servidor propio. La app habla solo con Solana y Coinbase o Kraken.",
                    "بلا تتبع أو حسابات أو خادم خاص. يتصل التطبيق فقط بشبكة Solana وCoinbase أو Kraken.",
                    "Aucune télémétrie, aucun compte ni serveur propriétaire.",
                    "কোনো টেলিমেট্রি, অ্যাকাউন্ট বা নিজস্ব সার্ভার নেই।",
                    "Sem telemetria, conta ou servidor próprio. O app fala só com a rede Solana e, com a cotação ligada, com Coinbase ou Kraken.",
                    "Tanpa telemetri, akun, atau server sendiri.",
                    "کوئی ٹیلی میٹری، اکاؤنٹ یا ذاتی سرور نہیں۔",
                ))
            }
            SettingsSection.CURRENCY -> {
                Group(tr("Display currency", "显示货币", "प्रदर्शन मुद्रा", "Moneda de visualización", "عملة العرض", "Devise d’affichage", "প্রদর্শন মুদ্রা", "Moeda de exibição", "Mata uang tampilan", "نمائشی کرنسی"), Help.CURRENCY) {
                    ListRow(tr("Currency", "货币", "मुद्रा", "Moneda", "العملة", "Devise", "মুদ্রা", "Moeda", "Mata uang", "کرنسی"), Ic.COIN, value = "${fiatSymbol(c.fiat)} · ${c.fiat.name}", tag = "currency") { sheets.show { CurrencySheet(c) } }
                }
                Group(tr("Large amounts", "大额数字格式", "बड़ी राशियाँ", "Valores grandes", "المبالغ الكبيرة", "Grands montants", "বড় অঙ্ক", "Valores grandes", "Jumlah besar", "بڑی رقوم")) {
                    val compWord = tr("Compact", "简写", "संक्षिप्त", "Compacto", "مختصر", "Compact", "সংক্ষিপ্ত", "Compacto", "Ringkas", "مختصر")
                    val fullWord = tr("Full", "完整", "पूर्ण", "Completo", "كامل", "Complet", "পূর্ণ", "Completo", "Penuh", "مکمل")
                    Segmented(listOf(compWord, fullWord), if (c.compactAmounts) 0 else 1,
                        Modifier.padding(16.dp).testTag("compact-format"), segTags = listOf("Compacto", "Completo")) { c.setCompactAmountsPref(it == 0) }
                }
                Group(tr("Prices", "行情报价", "कीमतें", "Precios", "الأسعار", "Prix", "দর", "Preços", "Harga", "قیمتیں"), Help.PRICE) {
                    ToggleRow(tr("Live quote", "实时行情", "लाइव भाव", "Cotización en vivo", "السعر المباشر", "Cours en direct", "লাইভ দর", "Cotação ao vivo", "Harga langsung", "لائیو قیمت"), c.priceEnabled, Ic.BOLT, tag = "price-toggle") { c.setPriceOn(it) }
                }
                Body(
                    if (c.compactAmounts) tr(
                        "From 1 million up, amounts appear abbreviated (e.g. $1.25 B). Long-press the balance to see the exact value.",
                        "满 100 万以上的金额以简写显示；长按首页余额可查看完整精确值。",
                        "10 लाख से ऊपर की राशियाँ संक्षिप्त दिखती हैं। सटीक मान देखने के लिए बैलेंस दबाए रखें।",
                        "Desde 1 millón los valores aparecen abreviados. Mantén pulsado el saldo para ver el valor exacto.",
                        "بدءاً من مليون تظهر المبالغ مختصرة. اضغط مطولاً على الرصيد لرؤية القيمة الدقيقة.",
                        "À partir d’un million, les montants sont abrégés. Appui long sur le solde pour la valeur exacte.",
                        "১০ লাখের উপরে মান সংক্ষিপ্ত দেখায়। সঠিক মান দেখতে ব্যালেন্স চেপে ধরুন।",
                        "A partir de 1 milhão, valores aparecem abreviados (por exemplo, R$ 1,25 bi). Toque e segure o saldo para ver o valor exato.",
                        "Mulai 1 juta ke atas nilai disingkat. Tekan lama saldo untuk melihat nilai persis.",
                        "10 لاکھ سے اوپر رقوم مختصر نظر آتی ہیں۔ پوری رقم کے لیے بیلنس دبا کر رکھیں۔",
                    ) else tr(
                        "Full numbers are always shown and scale down smoothly to fit.",
                        "始终显示完整数字，超长金额自动缩放适配屏幕。",
                        "हमेशा पूरी संख्याएँ दिखाई जाती हैं।",
                        "Valores siempre completos; los números grandes se ajustan a la pantalla.",
                        "تُعرض الأرقام كاملة دائماً وتتكيف مع عرض الشاشة.",
                        "Valeurs toujours complètes ; les grands nombres s’ajustent à l’écran.",
                        "সর্বদা পূর্ণ সংখ্যা দেখানো হয়।",
                        "Valores sempre completos; números grandes diminuem para caber na tela.",
                        "Nilai selalu lengkap; angka besar menyesuaikan layar.",
                        "ہمیشہ مکمل اعداد دکھائے جاتے ہیں۔",
                    )
                )
            }
            SettingsSection.APPEARANCE -> {
                val darkWord = tr("Dark Glass", "深色液态玻璃", "डार्क", "Oscuro", "داكن", "Sombre", "ডার্ক", "Escuro", "Gelap", "ڈارک")
                val lightWord = tr("Light", "浅色", "लाइट", "Claro", "فاتح", "Clair", "লাইট", "Claro", "Terang", "لائٹ")
                val langValue = if (c.languageTag == null) {
                    tr("Auto", "自动", "ऑटो", "Auto", "تلقائي", "Auto", "অটো", "Auto", "Otomatis", "خودکار") + " · " + I18n.lang.nativeName
                } else {
                    I18n.lang.nativeName
                }
                Group {
                    ListRow(S.LANGUAGE, Ic.LANGUAGE, value = langValue, help = Help.LANGUAGE, tag = "language") {
                        sheets.show { LanguageSheet(c) }
                    }
                    Divider()
                    ListRow(tr("Theme", "外观主题", "थीम", "Tema", "المظهر", "Thème", "থিম", "Tema", "Tema", "تھیم"), Ic.MOON, value = if (C.dark) darkWord else lightWord, help = Help.THEME, tag = "theme") { c.setDarkTheme(!C.dark) }
                    Divider()
                    ToggleRow(tr("Animations", "界面动画", "एनिमेशन", "Animaciones", "الحركات", "Animations", "অ্যানিমেশন", "Animações", "Animasi", "اینیمیشنز"), c.animations, Ic.SPARK, help = Help.ANIMATIONS, tag = "animations-toggle") { c.setAnimationsPref(it) }
                    Divider()
                    ToggleRow(tr("Haptics", "触感振动", "कंपन", "Vibración", "الاهتزاز", "Vibrations", "ভাইব্রেশন", "Vibração", "Getaran", "وائبریشن"), c.haptics, Ic.VIBRATE, help = Help.HAPTICS, tag = "haptics-toggle") { c.setHapticsPref(it) }
                }
            }
            SettingsSection.ABOUT -> {
                val upPhase = AppUpdater.phase
                if (upPhase !is AppUpdater.Phase.Idle) {
                    BackgroundUpdateBanner(upPhase) { sheets.show { UpdateSheet(c) } }
                }
                Group {
                    ListRow(tr("Help", "帮助指南", "सहायता", "Ayuda", "مساعدة", "Aide", "সহায়তা", "Ajuda", "Bantuan", "مدد"), Ic.HELP, tag = "help-index") { sheets.show { HelpIndex() } }
                    Divider()
                    ListRow(tr("Check for updates", "检查更新", "अपडेट जांचें", "Verificar actualizaciones", "التحقق من التحديثات", "Vérifier les mises à jour", "আপডেট খুঁজুন", "Verificar atualizações", "Periksa pembaruan", "اپ ڈیٹس چیک کریں"), Ic.REFRESH, tag = "check-updates") { sheets.show { UpdateSheet(c) } }
                    Divider()
                    ListRow(tr("About Lock Wallet", "关于 Lock Wallet", "Lock Wallet के बारे में", "Sobre Lock Wallet", "حول Lock Wallet", "À propos de Lock Wallet", "Lock Wallet সম্পর্কে", "Sobre a Lock Wallet", "Tentang Lock Wallet", "Lock Wallet کے بارے میں"), Ic.INFO, tag = "about") { sheets.show { HelpBody(Help.ABOUT) } }
                }
            }
            SettingsSection.LIGHTNING -> {}
        }
    }
}

@Composable
private fun SegmentHeader(text: String, help: HelpTopic) =
    Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        HelpIcon(help, 16.dp)
    }

/** Language selector sheet: Automatic (device preferred LocaleList) + all 10 native language names (§15.2, §15.4). */
@Composable
fun ColumnScope.LanguageSheet(c: AppController) {
    val sheets = LocalSheets.current
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Title(S.LANGUAGE)
        Spacer(Modifier.weight(1f))
        HelpIcon(Help.LANGUAGE, 18.dp)
    }
    Group(null) {
        val autoSelected = c.languageTag == null
        Row(
            Modifier.fillMaxWidth()
                .pressable(haptic = Haptic.TICK) { c.setLanguagePref(null, ctx); sheets.dismiss() }
                .testTag("lang-auto")
                .heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(38.dp).then(if (autoSelected) Modifier.clip(CircleShape).background(C.text) else Modifier.surface(CircleShape, hi = true)), contentAlignment = Alignment.Center) {
                Icon(Ic.GLOBE, if (autoSelected) C.bg else C.text, 19.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(S.LANGUAGE_AUTO, color = C.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(I18n.systemLanguage.nativeName, color = C.dim, fontSize = 13.sp)
            }
            if (autoSelected) Icon(Ic.CHECK, size = 20.dp)
        }
        AppLanguage.entries.forEach { lang ->
            Divider()
            val selected = c.languageTag == lang.tag
            Row(
                Modifier.fillMaxWidth()
                    .pressable(haptic = Haptic.TICK) { c.setLanguagePref(lang.tag, ctx); sheets.dismiss() }
                    .testTag("lang-${lang.tag}")
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(38.dp).then(if (selected) Modifier.clip(CircleShape).background(C.text) else Modifier.surface(CircleShape, hi = true)), contentAlignment = Alignment.Center) {
                    Text(lang.tag.take(2).uppercase(), color = if (selected) C.bg else C.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(lang.nativeName, color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(lang.tag + if (lang.isRtl) " · RTL" else "", color = C.dim, fontSize = 12.sp)
                }
                if (selected) Icon(Ic.CHECK, size = 20.dp)
            }
        }
    }
}

fun fiatSymbol(f: Fiat): String = when (f) {
    Fiat.USD -> "$"; Fiat.EUR -> "€"; Fiat.JPY -> "¥"; Fiat.GBP -> "£"; Fiat.CNY -> "元"
    Fiat.BRL -> "R$"; Fiat.CAD -> "C$"; Fiat.AUD -> "A$"; Fiat.CHF -> "Fr"; Fiat.INR -> "₹"
}

@Composable
private fun CurrencyBadge(f: Fiat, selected: Boolean) {
    val sym = fiatSymbol(f)
    Box(Modifier.size(40.dp).then(if (selected) Modifier.clip(CircleShape).background(C.text) else Modifier.surface(CircleShape, hi = true)), contentAlignment = Alignment.Center) {
        Text(sym, color = if (selected) C.bg else C.text, fontSize = if (sym.length > 1) 14.sp else 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

fun fiatName(f: Fiat): String = when (f) {
    Fiat.USD -> tr("US Dollar", "美元", "अमेरिकी डॉलर", "Dólar estadounidense", "دولار أمريكي", "Dollar américain", "মার্কিন ডলার", "Dólar americano", "Dolar AS", "امریکی ڈالر")
    Fiat.EUR -> tr("Euro", "欧元", "यूरो", "Euro", "يورو", "Euro", "ইউরো", "Euro", "Euro", "یورو")
    Fiat.JPY -> tr("Japanese Yen", "日元", "येन", "Yen japonés", "ين ياباني", "Yen japonais", "জাপানি ইয়েন", "Iene", "Yen Jepang", "جاپانی ین")
    Fiat.GBP -> tr("British Pound", "英镑", "ब्रिटिश पाउंड", "Libra esterlina", "جنيه إسترليني", "Livre sterling", "ব্রিটিশ পাউন্ড", "Libra esterlina", "Pound Inggris", "برطانوی پاؤنڈ")
    Fiat.CNY -> tr("Chinese Yuan", "人民币", "युआन", "Yuan chino", "يوان صيني", "Yuan chinois", "চীনা ইউয়ান", "Yuan", "Yuan Tiongkok", "چینی یوآن")
    Fiat.BRL -> tr("Brazilian Real", "巴西雷亚尔", "ब्राज़ीलियाई रियाल", "Real brasileño", "ريال برازيلي", "Réal brésilien", "ব্রাজিলিয়ান রিয়াল", "Real", "Real Brasil", "برازیلی ریال")
    Fiat.CAD -> tr("Canadian Dollar", "加元", "कनाडाई डॉलर", "Dólar canadiense", "دولار كندي", "Dollar canadien", "কানাডিয়ান ডলার", "Dólar canadense", "Dolar Kanada", "کینیڈین ڈالر")
    Fiat.AUD -> tr("Australian Dollar", "澳元", "ऑस्ट्रेलियाई डॉलर", "Dólar australiano", "دولار أسترالي", "Dollar australien", "অস্ট্রেলিয়ান ডলার", "Dólar australiano", "Dolar Australia", "آسٹریلوی ڈالر")
    Fiat.CHF -> tr("Swiss Franc", "瑞士法郎", "स्विस फ़्रैंक", "Franco suizo", "فرنك سويسري", "Franc suisse", "সুইস ফ্রাঁ", "Franco suíço", "Franc Swiss", "سوئس فرانک")
    Fiat.INR -> tr("Indian Rupee", "印度卢比", "भारतीय रुपया", "Rupia india", "روبية هندية", "Roupie indienne", "ভারতীয় রুপি", "Rupia indiana", "Rupee India", "بھارتی روپیہ")
}

@Composable
fun ColumnScope.CurrencySheet(c: AppController) {
    val sheets = LocalSheets.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Title(tr("Currency", "货币", "मुद्रा", "Moneda", "العملة", "Devise", "মুদ্রা", "Moeda", "Mata uang", "کرنسی"))
        Spacer(Modifier.weight(1f))
        HelpIcon(Help.CURRENCY, 18.dp)
    }
    Group(null) {
        Fiat.entries.forEachIndexed { i, f ->
            if (i > 0) Divider()
            val selected = f == c.fiat
            Row(Modifier.fillMaxWidth().pressable(haptic = Haptic.TICK) { c.setFiatPref(f); sheets.dismiss() }.testTag("fiat-${f.name}")
                .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CurrencyBadge(f, selected)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(fiatName(f), color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(f.name, color = C.dim, fontSize = 13.sp)
                }
                if (selected) Icon(Ic.CHECK, size = 20.dp)
            }
        }
    }
}

// ======================================================================= network (fixes BF-8 imeAware = true)

@Composable
fun NetworkScreen(c: AppController) {
    val cfg = c.chain.config
    val d = com.lockwallet.data.rpc.NetworkConfig.MAINNET_DEFAULT
    val current = if (cfg.primaryUrl == d.primaryUrl) "" else cfg.primaryUrl
    var primary by remember(cfg) { mutableStateOf(current) }
    Screen(
        tr("Network server", "网络服务器", "नेटवर्क सर्वर", "Servidor de red", "خادم الشبكة", "Serveur réseau", "নেটওয়ার্ক সার্ভার", "Servidor da rede", "Server jaringan", "نیٹ ورک سرور"),
        onBack = { c.chain.notice = null; c.home(); c.tab = Tab.SETTINGS },
        help = Help.RPC,
        imeAware = true,
        bottom = {
            c.chain.notice?.let { Notice(it, Ic.INFO) }
            ErrorText(c.error)
            if (c.busy) Busy(tr("Checking server…", "正在验证节点…", "सर्वर की जाँच हो रही है…", "Comprobando servidor…", "جارٍ فحص الخادم…", "Vérification du serveur…", "সার্ভার যাচাই হচ্ছে…", "Conferindo o servidor…", "Memeriksa server…", "سرور چیک ہو رہا ہے…")) else {
                // Dark until there is something to save: the white CTA never sits lit over an unchanged form.
                Primary(enabled = primary.trim() != current, text = tr("Test and save", "测试并保存", "जांचें और सहेजें", "Probar y guardar", "اختبار وحفظ", "Tester et enregistrer", "পরীক্ষা ও সংরক্ষণ", "Testar e salvar", "Uji dan simpan", "ٹیسٹ اور محفوظ کریں"), tag = "rpc-save") { c.chain.saveEndpoints(primary) }
                if (c.prefs.customRpc) Secondary(tr("Restore default", "恢复默认", "डिफ़ॉल्ट पर लौटें", "Volver al predeterminado", "العودة للافتراضي", "Revenir par défaut", "ডিফল্টে ফিরুন", "Voltar ao padrão", "Kembali ke bawaan", "ڈیفالٹ پر واپس جائیں")) { c.chain.resetEndpoints() }
            }
        },
    ) {
        Group(tr("In use", "使用中", "उपयोग में", "En uso", "قيد الاستخدام", "En service", "ব্যবহৃত", "Em uso", "Digunakan", "زیر استعمال")) {
            ListRow(tr("Network", "网络", "नेटवर्क", "Red", "الشبكة", "Réseau", "নেটওয়ার্ক", "Rede", "Jaringan", "نیٹ ورک"), Ic.GLOBE, value = "Solana", help = Help.GENESIS, chevron = false)
            Divider()
            ListRow(tr("Primary", "主节点", "प्राथमिक", "Principal", "الرئيسي", "Principal", "প্রধান", "Principal", "Utama", "بنیادی"), Ic.LINK, hostLabel(cfg.primaryUrl),
                value = if (current.isEmpty()) tr("Default", "默认", "डिफ़ॉल्ट", "Predeterminado", "افتراضي", "Par défaut", "ডিফল্ট", "Padrão", "Bawaan", "ڈیفالٹ")
                    else tr("Custom", "自定义", "कस्टम", "Propio", "مخصص", "Personnalisé", "কাস্টম", "Próprio", "Kustom", "کسٹم"), chevron = false)
            Divider()
            ListRow(tr("Fallback", "备用校验节点", "बैकअप", "Reserva", "الاحتياطي", "Secours", "ব্যাকআপ", "Reserva", "Cadangan", "بیک اپ"), Ic.SHIELD, hostLabel(cfg.secondaryUrl),
                value = tr("Fixed", "固定", "स्थिर", "Fijo", "ثابت", "Fixe", "স্থির", "Fixo", "Tetap", "مستقل"), chevron = false)
        }
        // V-16 NTPR: the fallback is only useful as a second, independent opinion. When the custom primary
        // lives on the same registrable domain it is silently ignored — say so, never leave the wallet
        // believing it still has double verification.
        if (c.chain.net.secondarySuppressedByPrimary) Notice(
            tr(
                "Fallback disabled: it is not independent of your custom primary (same domain). There is no double verification for expiry and unknown records.",
                "备用校验节点已停用：它与自定义主节点不独立（同一域名）。过期与未知记录将没有双重验证。",
                "बैकअप सर्वर अक्षम है: यह आपके कस्टम प्राथमिक सर्वर से स्वतंत्र नहीं है (एक ही डोमेन)। समाप्ति और अज्ञात रिकॉर्ड की दोहरी जांच नहीं होगी।",
                "Reserva desactivada: no es independiente de tu principal personalizado (mismo dominio). Sin doble verificación de expiración ni registros desconocidos.",
                "تم تعطيل الخادم الاحتياطي: غير مستقل عن الرئيسي المخصص (نفس النطاق). لا تحقق مزدوج لانتهاء الصلاحية أو السجلات غير المعروفة.",
                "Secours désactivé : il n’est pas indépendant de votre serveur principal personnalisé (même domaine). Pas de double vérification de l’expiration ni des enregistrements inconnus.",
                "ব্যাকআপ নিষ্ক্রিয়: এটি আপনার কাস্টম প্রাইমারি থেকে স্বাধীন নয় (একই ডোমেইন)। মেয়াদ ও অজানা রেকর্ডের দ্বৈত যাচাই নেই।",
                "Reserva desativada: ela não é independente do principal personalizado (mesmo domínio). Sem ela, não há dupla verificação para expirar registros ou resolver transações desconhecidas.",
                "Cadangan dinonaktifkan: tidak independen dari server utama kustom (domain sama). Tidak ada verifikasi ganda untuk kedaluwarsa dan catatan yang tidak diketahui.",
                "بیک اپ غیر فعال ہے: یہ آپ کی كسٹم پرائمری سے آزاد نہیں (ایک ہی ڈومین)۔ میعاد ختم ہونے اور نامعلوم ریکارڈز کی دہری تصدیق نہیں ہوتی۔",
            ),
            Ic.WARN,
            strong = true,
        )
        SectionCaption(tr("Custom primary (optional)", "自定义主节点（可选）", "कस्टम सर्वर (वैकल्पिक)", "Servidor propio (opcional)", "خادم مخصص (اختياري)", "Serveur personnalisé (optionnel)", "কাস্টম সার্ভার (ঐচ্ছিক)", "Servidor próprio (opcional)", "Server kustom (opsional)", "کسٹم سرور (اختیاری)"), modifier = Modifier.padding(top = 8.dp))
        Field(primary, { primary = it.trim().take(512) }, tr("Server URL (blank = default)", "主节点 — 留空使用默认", "प्राथमिक — खाली = डिफ़ॉल्ट", "Principal — vacío = predeterminado", "الرئيسي — فارغ = افتراضي", "Principal — vide = défaut", "প্রধান — খালি = ডিফল্ট", "URL do servidor (vazio = padrão)", "Utama — kosong = bawaan", "بنیادی — خالی = ڈیفالٹ"), keyboard = KeyboardType.Uri, mono = true)
        Text(color = C.dim, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp), text = tr(
            "The independent fallback server is pinned by the app and cannot be replaced by a custom URL.",
            "备用独立校验节点由应用固定，不可被自定义 URL 替换。",
            "स्वतंत्र बैकअप सर्वर ऐप द्वारा स्थिर है और बदला नहीं जा सकता।",
            "El servidor de reserva es fijo e independiente; no puede sustituirse.",
            "الخادم الاحتياطي ثابت ومستقل ولا يمكن استبداله برابط مخصص.",
            "Le serveur de secours est fixe et indépendant.",
            "বিকল্প সার্ভারটি নির্দিষ্ট ও স্বতন্ত্র; কাস্টম URL দিয়ে বদলানো যায় না।",
            "Servidor de reserva fixo e independente; não pode ser substituído por uma URL personalizada.",
            "Server cadangan bersifat tetap dan independen.",
            "بیک اپ سرور مستقل اور آزاد ہے؛ اسے تبدیل نہیں کیا جا سکتا۔",
        ))
    }
}

private fun hostLabel(url: String?, max: Int = 48): String =
    url?.removePrefix("https://")?.let { if (it.length > max) it.take(max - 1) + "…" else it }
        ?: tr("none", "无", "कोई नहीं", "ninguno", "لا يوجد", "aucun", "নেই", "nenhuma", "tidak ada", "کوئی نہیں")

// ======================================================================= security center

@Composable
fun SecurityCenter(c: AppController) {
    val checks = remember {
        c.capabilities.checks().map {
            if (it.id == com.lockwallet.custody.local.CheckId.SCREEN_PROTECTION && !c.overlaysHidden) it.copy(status = CheckStatus.WARN, value = "overlay") else it
        }
    }
    val legacyKek = checks.any {
        it.id == com.lockwallet.custody.local.CheckId.VAULT_AUTH_MODE && it.value == "PIN_ONLY"
    }
    val risks = checks.count { it.status == CheckStatus.RISK } +
        if (c.vaultPresent && c.legacyKdfWalletCount != 0 && checks.none { it.status == CheckStatus.RISK }) 1 else 0
    val warns = checks.count { it.status == CheckStatus.WARN }
    val summaryText = when {
        risks > 0 -> tr("$risks risk item(s)", "$risks 项风险", "$risks जोखिम बिंदु", "$risks punto(s) de risco", "$risks نقطة خطر", "$risks point(s) de risque", "${risks}টি ঝুঁকির বিষয়", "$risks ponto(s) de risco", "$risks poin risiko", "$risks خطرے کے نکات")
        warns > 0 -> tr("$warns attention item(s)", "$warns 项注意", "$warns ध्यान बिंदु", "$warns punto(s) de atención", "$warns نقطة انتباه", "$warns point(s) d’attention", "${warns}টি লক্ষণীয় বিষয়", "$warns ponto(s) de atenção", "$warns poin perhatian", "$warns توجہ طلب نکات")
        else -> tr("All clear", "一切正常", "सब सुरक्षित", "Todo en orden", "كل شيء سليم", "Tout est conforme", "সব ঠিক আছে", "Tudo certo", "Semua aman", "سب درست ہے")
    }
    Screen(S.SC_TITLE, onBack = { c.go(if (c.locked) Screen.Lock else Screen.Home) }, help = Help.SECURITY_CENTER) {
        Column(Modifier.fillMaxWidth().surface().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(if (risks > 0) Ic.WARN else Ic.SHIELD, size = 40.dp)
            Text(summaryText, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        if (c.vaultPresent && c.legacyKdfWalletCount > 0) {
            val n = c.legacyKdfWalletCount
            Notice(
                tr(
                    "$n wallet(s) use legacy PIN KDF protection; upgraded automatically after PIN unlock.",
                    "有 $n 个钱包使用旧版 PIN 保护，将在 PIN 解锁后自动升级。",
                    "$n वॉलेट में पुराना PIN संरक्षण है; PIN अनलॉक के बाद अपग्रेड होगा।",
                    "Hay $n billetera(s) con protección PIN anterior; se actualizará tras desbloquear con PIN.",
                    "توجد $n محفظة بحماية PIN سابقة؛ ستُرقى بعد الفتح برمز PIN.",
                    "$n portefeuille(s) utilisent l’ancienne protection PIN.",
                    "${n}টি ওয়ালেটে পুরনো PIN সুরক্ষা রয়েছে।",
                    "Há $n carteira(s) com a proteção de PIN de uma versão anterior. A atualização acontece após o desbloqueio por PIN; se for interrompida, a proteção anterior continua valendo.",
                    "Ada $n dompet dengan proteksi PIN lama.",
                    "$n والیٹس میں پرانا PIN تحفظ ہے۔",
                ),
                Ic.WARN, strong = true,
            )
        }
        if (c.vaultPresent && c.legacyKdfWalletCount < 0) {
            Notice(tr("Could not verify PIN protection right now. Try again after next unlock.", "当前无法核验 PIN 保护状态，请在下次解锁后重试。", "अभी PIN सुरक्षा जाँची नहीं जा सकी।", "No se pudo verificar la protección PIN ahora.", "تعذر التحقق من حماية PIN الآن.", "Impossible de vérifier la protection PIN.", "এখন PIN সুরক্ষা যাচাই করা যায়নি।", "Não foi possível verificar a proteção de PIN das carteiras. Tente de novo depois do próximo desbloqueio.", "Gagal memeriksa proteksi PIN saat ini.", "اس وقت PIN تحفظ چیک نہیں ہو سکا۔"), Ic.WARN, strong = true)
        }
        c.migrationWarning?.let { Notice(it, Ic.WARN, strong = true) }
        if (legacyKek) {
            Notice(
                tr(
                    "Legacy vault mode: master key does not enforce per-use strong biometrics. Back up, reinstall, and restore to enable hardware biometric gating.",
                    "旧版保险库：主密钥未强制每次强生物识别。请确认备份后重装恢复以启用完整硬件保护。",
                    "पुराना वॉल्ट मोड: पूर्ण सुरक्षा हेतु बैकअप लेकर पुनः इंस्टॉल करें।",
                    "Bóveda heredada: respalda, reinstala y restaura para activar biometría fuerte por uso.",
                    "خزنة قديمة: انسخ احتياطياً وأعد التثبيت لتفعيل البصمة القوية لكل استخدام.",
                    "Coffre hérité : sauvegardez et réinstallez pour la biométrie forte par usage.",
                    "পুরনো ভল্ট মোড: পূর্ণ সুরক্ষায় ব্যাকআপ নিয়ে পুনরায় ইনস্টল করুন।",
                    "Este cofre foi criado por uma versão anterior: a chave principal não exige biometria forte a cada uso e continua protegida pelo PIN. Essa chave não é migrada automaticamente. Para a proteção atual, confirme a frase ou um backup restaurável, reinstale o app e restaure as carteiras.",
                    "Brankas lama: cadangkan, instal ulang, dan pulihkan.",
                    "پرانا والٹ موڈ: بیک اپ لے کر دوبارہ انسٹال کریں۔",
                ),
                Ic.WARN, strong = true,
            )
        }
        Column(Modifier.fillMaxWidth().surface()) {
            checks.forEachIndexed { i, ch ->
                if (i > 0) Divider()
                ListRow(S.checkTitle(ch.id), statusIcon(ch.status), S.checkDetail(ch.id, ch.status, ch.value), chevron = false)
            }
        }
    }
}

// ======================================================================= wallet detail (Perfil)

@Composable
fun Detail(c: AppController, p: Platform, id: String) {
    val w = c.wallets.firstOrNull { it.id == id } ?: return
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(w.name) }
    val photoPath = c.profilePhotoPath(w.id)
    val pendingPhotoBytes = c.pendingProfilePhoto?.takeIf { it.first == w.id }?.second
    val photoPreview = rememberProfilePicture(null, pendingPhotoBytes, 0, 88.dp)
    val addPhotoTxt = tr("Add photo", "添加头像", "फ़ोटो जोड़ें", "Añadir foto", "إضافة صورة", "Ajouter une photo", "ছবি যোগ করুন", "Adicionar fotografia", "Tambah foto", "تصویر شامل کریں")
    val chgPhotoTxt = tr("Change photo", "更换头像", "फ़ोटो बदलें", "Cambiar foto", "تغيير الصورة", "Changer la photo", "ছবি পরিবর্তন করুন", "Alterar fotografia", "Ubah foto", "تصویر تبدیل کریں")
    val delWord = tr("DELETE", "DELETE", "DELETE", "ELIMINAR", "حذف", "SUPPRIMER", "DELETE", "EXCLUIR", "HAPUS", "DELETE")

    val isSelected = c.chain.wallet()?.id == w.id
    val v = if (isSelected) valuation(c) else null
    val originTxt = if (w.isMnemonic) {
        val idx = w.accountIndex + 1
        tr("Account $idx of recovery phrase", "助记词第 $idx 个派生账户", "रिकवरी वाक्यांश का खाता $idx", "Cuenta $idx de la frase de recuperación", "الحساب $idx من عبارة الاسترداد", "Compte $idx de la phrase de récupération", "রিকভারি ফ্রেজের অ্যাকাউন্ট $idx", "Conta $idx da frase de recuperação", "Akun $idx dari frasa pemulihan", "ریکوری فریز کا اکاؤنٹ $idx")
    } else tr("Imported key (no phrase)", "导入私钥（无助记词）", "आयातित कुंजी (बिना वाक्यांश)", "Clave importada (sin frase)", "مفتاح مستورد (بلا عبارة)", "Clé importée (sans phrase)", "ইমপোর্ট করা কী (ফ্রেজ ছাড়া)", "Chave importada (sem frase)", "Kunci impor (tanpa frasa)", "درآمد شدہ کلید (فریز کے بغیر)")

    ProfileScaffold(w.name, "@" + shortAddress(w.address.toBase58()), onBack = { c.home() }, photoPath = photoPath, photoRevision = c.profilePhotoRevision,
        avatar = {
            Box(Modifier.clip(CircleShape).pressable(haptic = Haptic.TICK) { p.pickProfilePhoto(w.id) { bytes -> if (bytes != null) c.prepareProfilePhoto(w.id, bytes) } }
                .semantics { contentDescription = if (photoPath == null) addPhotoTxt else chgPhotoTxt }.testTag("profile-photo-pick")) {
                Avatar(w.name, 72.dp, Modifier, photoPath, c.profilePhotoRevision)
            }
        },
        actions = {
            CircleButton(Ic.COPY, S.COPY_ADDRESS, size = 40.dp, tag = "profile-copy") { p.copyAddress(w.address.toBase58()) }
            c.chain.config.cluster.explorerAddress(w.address.toBase58())?.let { url ->
                CircleButton(Ic.LINK, tr("View on explorer", "在区块浏览器查看", "एक्सप्लोरर में देखें", "Ver en el explorador", "عرض في المستكشف", "Voir sur l’explorateur", "এক্সপ্লোরারে দেখুন", "Ver no explorador", "Lihat di explorer", "ایکسپلورر میں دیکھیں"),
                    size = 40.dp, tag = "profile-explorer") { p.openUrl(url) }
            }
        },
    ) {
            // Origin line + inline stats (X profile), first in the list under the header (never behind the collapsed bar).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.KEY, C.dim, 15.dp); Spacer(Modifier.width(6.dp))
                Text(originTxt, color = C.dim, fontSize = 14.sp, lineHeight = 19.sp)
            }
            if (v != null && !c.hideBalance) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    @Composable fun stat(value: String, label: String) = Row(verticalAlignment = Alignment.Bottom) {
                        NumberText(value, C.text, 15.sp, FontWeight.Bold, Modifier.widthIn(max = 220.dp), align = TextAlign.Start)
                        Spacer(Modifier.width(5.dp)); Text(label, color = C.dim, fontSize = 15.sp, maxLines = 1)
                    }
                    (v.total ?: v.lamports)?.let { stat(Compact.sol(it, Compact.enabled), tr("total", "总计", "कुल", "total", "إجمالي", "total", "মোট", "no total", "total", "کل")) }
                    val nTok = (c.chain.tokens as? com.lockwallet.app.Loadable.Ready)?.value?.size
                    if (nTok != null) stat(nTok.toString(), if (nTok == 1) "token" else "tokens")
                }
            }

        if (photoPreview != null) {
            Card(padding = 14.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val prevDesc = tr("Profile photo preview", "头像预览", "प्रोफ़ाइल फ़ोटो पूर्वावलोकन", "Vista previa de foto", "معاينة الصورة", "Aperçu de la photo", "ছবির প্রিভিউ", "Prévia da fotografia de perfil", "Pratinjau foto profil", "پروفائل تصویر کا پیش منظر")
                    Box(Modifier.size(88.dp).clip(CircleShape).semantics { contentDescription = prevDesc }) { ProfilePictureView(photoPreview) }
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Use this photo?", "使用这张头像？", "क्या यह फ़ोटो उपयोग करें?", "¿Usar esta foto?", "استخدام هذه الصورة؟", "Utiliser cette photo ?", "এই ছবিটি ব্যবহার করবেন?", "Usar esta fotografia?", "Gunakan foto ini?", "کیا یہ تصویر استعمال کریں؟"), color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Primary(tr("Save photo", "保存头像", "फ़ोटो सहेजें", "Guardar foto", "حفظ الصورة", "Enregistrer la photo", "ছবি সংরক্ষণ করুন", "Salvar foto", "Simpan foto", "تصویر محفوظ کریں"), icon = Ic.CHECK) { c.savePendingProfilePhoto(w.id) }
                        Secondary(tr("Discard", "放弃", "छोड़ें", "Descartar", "تجاهل", "Ignorer", "বাতিল", "Descartar", "Buang", "رد کریں")) { c.discardPendingProfilePhoto() }
                    }
                }
            }
        }
        if (w.state == WalletState.QUARANTINED) Notice(S.QUARANTINED, Ic.WARN, Help.QUARANTINE, strong = true)

        Group(tr("Profile", "个人资料", "प्रोफ़ाइल", "Perfil", "الملف الشخصي", "Profil", "প্রোফাইল", "Perfil", "Profil", "پروفائل")) {
            if (renaming) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field(name, { if (it.length <= 32) name = it }, S.NAME_HINT)
                    Primary(tr("Save name", "保存名称", "नाम सहेजें", "Guardar nombre", "حفظ الاسم", "Enregistrer le nom", "নাম সংরক্ষণ করুন", "Salvar nome", "Simpan nama", "نام محفوظ کریں"), enabled = name.isNotBlank()) { c.rename(w.id, name); renaming = false }
                    Secondary(S.CANCEL) { name = w.name; renaming = false }
                }
            } else ListRow(S.RENAME, Ic.PERSON) { renaming = true } // the name is already the profile title
            Divider()
            ListRow(if (photoPath == null) addPhotoTxt else chgPhotoTxt, Ic.IMAGE, tag = "profile-photo") {
                p.pickProfilePhoto(w.id) { bytes -> if (bytes != null) c.prepareProfilePhoto(w.id, bytes) }
            }
            if (photoPath != null) {
                Divider()
                ListRow(tr("Remove photo", "移除头像", "फ़ोटो हटाएँ", "Eliminar foto", "إزالة الصورة", "Supprimer la photo", "ছবি সরান", "Remover fotografia", "Hapus foto", "تصویر ہٹائیں"), Ic.TRASH, tag = "profile-photo-remove") { c.removeProfilePhoto(w.id) }
            }
        }

        Group(tr("Address", "公开地址", "पता", "Dirección", "العنوان", "Adresse", "ঠিকানা", "Endereço", "Alamat", "ایڈریس"), Help.ADDRESS) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Mono(groupedAddress(w.address.toBase58()), C.text, 15) // origin is stated once, under the header
            }
            Divider()
            ListRow(S.COPY_ADDRESS, Ic.COPY, tag = "copy-address") { p.copyAddress(w.address.toBase58()) }
            c.chain.config.cluster.explorerAddress(w.address.toBase58())?.let { url ->
                Divider()
                ListRow(tr("View on explorer", "在区块浏览器查看", "एक्सप्लोरर में देखें", "Ver en el explorador", "عرض في المستكشف", "Voir sur l’explorateur", "এক্সপ্লোরারে দেখুন", "Ver no explorador", "Lihat di penjelajah", "ایکسپلورر پر دیکھیں"), Ic.GLOBE, help = Help.EXPLORER) { p.openUrl(url) }
            }
        }

        ErrorText(c.error)
        if (w.state == WalletState.ACTIVE && w.isMnemonic) Group(tr("Accounts", "账户", "खाते", "Cuentas", "الحسابات", "Comptes", "অ্যাকাউন্ট", "Contas", "Akun", "اکاؤنٹس")) {
            ListRow(S.ADD_ACCOUNT, Ic.PLUS, help = Help.ACCOUNT, tag = "add-account") { c.go(Screen.Authorize(AuthPurpose.AddAccount(w.id))) }
        }

        val delTitle = tr("Delete wallet", "删除钱包", "वॉलेट हटाएँ", "Eliminar billetera", "حذف المحفظة", "Supprimer le portefeuille", "ওয়ালেট মুছুন", "Excluir carteira", "Hapus dompet", "والیٹ حذف کریں")
        Group {
            if (w.state == WalletState.ACTIVE) ListRow(delTitle, Ic.TRASH, help = Help.DELETE_WALLET, tag = "delete-wallet") { confirmDelete = true }
            else ListRow(S.REMOVE_QUARANTINED, Ic.TRASH, help = Help.QUARANTINE) { c.removeQuarantined(w.id) }
            if (confirmDelete) Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Notice(
                    tr(
                        "Delete “${w.name}” from this device? On-chain funds remain untouched; restore only via phrase or Recovery Package.",
                        "确定从此设备删除“${w.name}”？链上资金仍在，之后仅能凭助记词或恢复包恢复。",
                        "क्या इस डिवाइस से “${w.name}” हटाएँ? फंड ब्लॉकचेन पर सुरक्षित रहते हैं।",
                        "¿Eliminar “${w.name}” de este dispositivo? Los fondos siguen en la cadena.",
                        "حذف «${w.name}» من هذا الجهاز؟ تظل الأموال على البلوكشين.",
                        "Supprimer « ${w.name} » de cet appareil ? Les fonds restent sur la chaîne.",
                        "এই ডিভাইস থেকে “${w.name}” মুছবেন? ফান্ড ব্লকচেইনে থাকবে।",
                        "Excluir “${w.name}” deste aparelho? Os fundos continuam na blockchain; ela só volta pela frase ou pelo Recovery Package.",
                        "Hapus “${w.name}” dari perangkat ini? Dana tetap di blockchain.",
                        "اس ڈیوائس سے “${w.name}” حذف کریں؟ فنڈز بلاک چین پر موجود رہیں گے۔",
                    ),
                    Ic.WARN, Help.DELETE_WALLET, strong = true,
                )
                Field(typed, { if (it.length <= 16) typed = it }, tr("Type $delWord", "输入 $delWord", "$delWord टाइप करें", "Escribe $delWord", "اكتب $delWord", "Tapez $delWord", "$delWord লিখুন", "Digite EXCLUIR", "Ketik $delWord", "$delWord لکھیں"))
                val matchesDelete = typed.trim().equals(delWord, ignoreCase = true) || typed.trim().equals("EXCLUIR", ignoreCase = true)
                if (matchesDelete) Primary(delTitle, icon = Ic.TRASH) { confirmDelete = false; typed = ""; c.go(Screen.Authorize(AuthPurpose.DeleteWallet(w.id))) }
                Secondary(S.CANCEL) { confirmDelete = false; typed = "" }
            }
        }
    }
}

@Composable
fun Reveal(c: AppController) {
    val s = c.opened?.session ?: return
    val words = remember(s) { s.words() }
    DisposableEffect(words) { onDispose { words.forEach { it.fill('\u0000') } } }
    Screen(S.PHRASE_TITLE, onBack = { c.home() }, help = Help.PHRASE, bottom = { Primary(S.HIDE, icon = Ic.EYE_OFF) { c.home() } }) {
        Notice(S.REVEAL_NOTE, Ic.EYE_OFF, strong = true)
        WordGrid(words)
    }
}

@Composable
fun Export(c: AppController, p: Platform) {
    val s = c.opened?.session ?: return
    var generated by remember { mutableStateOf<CharArray?>(null) }
    var own by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { generated?.fill('\u0000'); pw = ""; pw2 = "" } }
    Screen(S.EXPORT_TITLE, onBack = { c.home() }, help = Help.LWRP, imeAware = true) {
        val result = c.exportResult
        if (result != null) {
            Notice(result, if (result == S.EXPORT_VERIFIED) Ic.CHECK else Ic.X_CIRCLE, strong = result != S.EXPORT_VERIFIED)
            Primary(S.DONE) { c.home() }
            return@Screen
        }
        if (!own) {
            val g = generated
            if (g == null) {
                ChoiceCard(S.EXPORT_GENERATE, tr("8 random English words — strong and easy to write down", "8 个随机单词——高强度且易于手抄", "8 यादृच्छिक शब्द — मजबूत और लिखने में आसान", "8 palabras aleatorias — fuerte y fácil de anotar", "8 كلمات عشوائية — قوية وسهلة التدوين", "8 mots aléatoires — robuste et simple à noter", "৮টি এলোমেলো শব্দ — শক্তিশালী ও সহজে লেখার মতো", "8 palavras aleatórias — forte e fácil de anotar", "8 kata acak — kuat dan mudah dicatat", "8 بے ترتیب الفاظ — مضبوط اور لکھنے میں آسان"), Ic.SPARK) { generated = RecoveryPasswords.generate() }
                ChoiceCard(S.EXPORT_OWN, tr("Minimum 20 UTF-8 bytes", "至少 20 个 UTF-8 字节", "न्यूनतम 20 UTF-8 बाइट्स", "Mínimo de 20 bytes en UTF-8", "20 بايت UTF-8 على الأقل", "Minimum de 20 octets UTF-8", "ন্যূনতম ২০ UTF-8 বাইট", "Mínimo de 20 bytes em UTF-8", "Minimal 20 byte UTF-8", "کم از کم 20 UTF-8 بائٹس"), Ic.KEY) { own = true }
            } else {
                val gw = remember(g) { secretWords(g) }
                DisposableEffect(gw) { onDispose { gw.forEach { it.fill('\u0000') } } }
                Notice(S.EXPORT_PW_NOTE, Ic.WARN, strong = true)
                WordGrid(gw, tag = "export-password")
                ErrorText(c.error)
                if (c.busy) Busy() else Primary(S.EXPORT_SAVE, icon = Ic.FILE) { val copy = g.copyOf(); c.prepareExport(copy) { name -> p.createDocument(name) } }
            }
        } else {
            val passwordBytes = remember(pw) { utf8NfcByteLength(pw) }
            Field(pw, { pw = it.take(256) }, tr("Password", "密码", "पासवर्ड", "Contraseña", "كلمة المرور", "Mot de passe", "পাসওয়ার্ড", "Senha", "Kata sandi", "پاس ورڈ"), secret = true)
            Field(pw2, { pw2 = it.take(256) }, S.EXPORT_CONFIRM, secret = true)
            when {
                pw.isNotEmpty() && passwordBytes < 0 -> ErrorText(S.EXPORT_PW_INVALID_UNICODE)
                pw.isNotEmpty() && passwordBytes < RecoveryPasswords.MIN_BYTES -> ErrorText(S.EXPORT_PW_TOO_SHORT)
                pw.isNotEmpty() && passwordBytes > RecoveryPasswords.MAX_BYTES -> ErrorText(S.EXPORT_PW_TOO_LONG)
            }
            if (pw2.isNotEmpty() && pw != pw2) ErrorText(S.EXPORT_MISMATCH)
            ErrorText(c.error)
            val passwordLengthValid = passwordBytes in RecoveryPasswords.MIN_BYTES..RecoveryPasswords.MAX_BYTES
            if (c.busy) Busy() else Primary(S.EXPORT_SAVE, enabled = passwordLengthValid && pw == pw2, icon = Ic.FILE) {
                val chars = pw.toCharArray(); pw = ""; pw2 = ""
                c.prepareExport(chars) { name -> p.createDocument(name) }
            }
        }
        Text(shortAddress(s.info.address.toBase58()), color = C.dim, fontSize = 13.sp)
    }
}

private fun formatMegabytes(bytes: Long): String {
    if (bytes <= 0L) return "0,0 MB"
    val tenths = (bytes * 10L) / (1024L * 1024L)
    val whole = tenths / 10L
    val frac = tenths % 10L
    val sep = if (I18n.lang.usesCommaDecimal) "," else "."
    return "$whole$sep$frac MB"
}

@Composable
private fun UpdateProgressBar(fraction: Float, active: Boolean) {
    val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), Motion.smooth(), label = "upd-bar")
    val barShape = RoundedCornerShape(8.dp)
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(barShape).background(C.faint),
    ) {
        Box(
            Modifier.fillMaxWidth(animated.coerceAtLeast(if (active) 0.05f else 0f))
                .height(8.dp)
                .clip(barShape)
                .background(C.text),
        )
    }
}

@Composable
private fun BackgroundUpdateBanner(phase: AppUpdater.Phase, onOpen: () -> Unit) {
    val frac = phase.progressFraction
    val subtitle = when (phase) {
        is AppUpdater.Phase.Checking -> tr("Checking official GitHub Release…", "正在检查官方更新…", "आधिकारिक अपडेट की जाँच हो रही है…", "Consultando Release oficial…", "جارٍ التحقق من التحديث الرسمي…", "Vérification de la mise à jour…", "অফিশিয়াল আপডেট দেখা হচ্ছে…", "Verificando atualização oficial em segundo plano…", "Memeriksa pembaruan resmi…", "آفیشل اپ ڈیٹ چیک ہو رہی ہے…")
        is AppUpdater.Phase.Downloading -> {
            val pct = if (phase.totalBytes > 0L) ((phase.bytesRead * 100L) / phase.totalBytes).coerceIn(0L, 100L) else 0L
            if (phase.totalBytes > 0L) {
                "${formatMegabytes(phase.bytesRead)} / ${formatMegabytes(phase.totalBytes)} ($pct%)"
            } else {
                formatMegabytes(phase.bytesRead)
            }
        }
        is AppUpdater.Phase.Verifying -> tr("Verifying SHA-256 & RSA-4096 certificate…", "正在验证 SHA-256 与签名证书…", "SHA-256 और प्रमाणपत्र सत्यापित हो रहा है…", "Verificando SHA-256 y certificado…", "جارٍ التحقق من SHA-256 والشهادة…", "Vérification SHA-256 et certificat…", "SHA-256 ও সার্টিফিকেট যাচাই হচ্ছে…", "Conferindo SHA-256 e certificado RSA-4096…", "Memverifikasi SHA-256 & sertifikat…", "SHA-256 اور سرٹیفکیٹ کی تصدیق جاری…")
        is AppUpdater.Phase.Installing -> tr("Applying update in background…", "正在后台应用更新…", "पृष्ठभूमि में अपडेट लागू हो रहा है…", "Aplicando actualización en segundo plano…", "جارٍ تطبيق التحديث في الخلفية…", "Application de la mise à jour…", "পটভূমিতে আপডেট ইনস্টল হচ্ছে…", "Aplicando atualização em segundo plano…", "Memasang pembaruan di latar belakang…", "پس منظر میں اپ ڈیٹ انسٹال ہو رہی ہے…")
        is AppUpdater.Phase.AwaitingConfirmation -> tr("Tap to confirm installation", "点此确认完成安装", "इंस्टॉल की पुष्टि करने के लिए टैप करें", "Toca para confirmar la instalación", "اضغط لتأكيد التثبيت", "Appuyez pour confirmer l’installation", "ইনস্টল নিশ্চিত করতে ট্যাপ করুন", "Toque para confirmar a instalação final", "Ketuk untuk konfirmasi pemasangan", "انسٹالیشن کی تصدیق کے لیے ٹیپ کریں")
        is AppUpdater.Phase.PermissionRequired -> tr("Tap to allow updates from Lock Wallet", "点此允许安装更新", "अपडेट की अनुमति देने के लिए टैप करें", "Toca para autorizar actualizaciones", "اضغط للسماح بالتحديثات", "Appuyez pour autoriser les mises à jour", "আপডেটের অনুমতি দিতে ট্যাপ করুন", "Toque para autorizar atualizações desta fonte", "Ketuk untuk izinkan pembaruan", "اپ ڈیٹ کی اجازت دینے کے لیے ٹیپ کریں")
        is AppUpdater.Phase.Available -> tr("Update ready (${phase.release.tagName})", "发现可用更新 (${phase.release.tagName})", "अपडेट उपलब्ध (${phase.release.tagName})", "Actualización disponible (${phase.release.tagName})", "تحديث متاح (${phase.release.tagName})", "Mise à jour disponible (${phase.release.tagName})", "আপডেট উপলব্ধ (${phase.release.tagName})", "Atualização disponível (${phase.release.tagName})", "Pembaruan tersedia (${phase.release.tagName})", "اپ ڈیٹ دستیاب (${phase.release.tagName})")
        is AppUpdater.Phase.UpToDate -> tr("App is up to date", "已是最新版本", "ऐप अप-टू-डेट है", "Aplicación actualizada", "التطبيق محدّث", "Application à jour", "অ্যাপ আপ-টু-ডেট আছে", "Aplicativo atualizado", "Aplikasi sudah terbaru", "ایپ اپ ٹو ڈیٹ ہے")
        is AppUpdater.Phase.Installed -> tr("Update installed", "更新已完成", "अपडेट इंस्टॉल हो गया", "Actualización instalada", "اكتمل التحديث", "Mise à jour installée", "আপডেট সম্পন্ন", "Atualização concluída", "Pembaruan selesai", "اپ ڈیٹ مکمل")
        is AppUpdater.Phase.Failed -> phase.message
        AppUpdater.Phase.Idle -> ""
    }
    Card(Modifier.pressable { onOpen() }, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                if (phase is AppUpdater.Phase.Installed || phase is AppUpdater.Phase.UpToDate) Ic.CHECK
                else if (phase is AppUpdater.Phase.Failed) Ic.WARN
                else Ic.REFRESH,
                C.text,
                20.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    tr("App update", "应用更新", "ऐप अपडेट", "Actualización de la app", "تحديث التطبيق", "Mise à jour", "অ্যাপ আপডেট", "Atualização do aplicativo", "Pembaruan aplikasi", "ایپ اپ ڈیٹ"),
                    color = C.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(subtitle, color = C.dim, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (frac != null) {
            SpacerH(8.dp)
            UpdateProgressBar(frac, phase.isRunningInBackground)
        }
    }
}

/**
 * Play Store-style background self-update sheet (HTTPS + SHA-256 + RSA-4096 cert pin + private receiver, R1/R7).
 * Closing this sheet never cancels an active background download or session commit.
 */
@Composable
private fun ColumnScope.UpdateSheet(c: AppController) {
    val ctx = LocalContext.current
    val sheets = LocalSheets.current
    val installed = remember { AppUpdater.installedArchiveInfo(ctx) }
    val phase = AppUpdater.phase

    // Automatically check on open when idle so the user doesn't have to click twice.
    LaunchedEffect(Unit) {
        if (AppUpdater.phase is AppUpdater.Phase.Idle) {
            AppUpdater.checkInBackground(ctx)
        }
    }

    val inf = rememberInfiniteTransition(label = "upd-spin")
    val spinDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1350, easing = LinearEasing), RepeatMode.Restart),
        label = "deg",
    )

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(46.dp).surface(CircleShape).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
            val spinning = phase.isRunningInBackground && Motion.enabled
            Icon(
                when (phase) {
                    is AppUpdater.Phase.Installed, is AppUpdater.Phase.UpToDate -> Ic.CHECK
                    is AppUpdater.Phase.Failed -> Ic.WARN
                    is AppUpdater.Phase.Verifying, is AppUpdater.Phase.Installing -> Ic.SHIELD
                    else -> Ic.REFRESH
                },
                C.text,
                22.dp,
                if (spinning) Modifier.graphicsLayer { rotationZ = spinDeg } else Modifier,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                tr("Verified updates", "签名验证更新", "सत्यापित अपडेट", "Actualizaciones verificadas", "تحديثات موثقة", "Mises à jour vérifiées", "যাচাইকৃত আপডেট", "Atualizações automáticas", "Pembaruan terverifikasi", "تصدیق شدہ اپ ڈیٹس"),
                color = C.text,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                tr(
                    "Downloads in the background, verifies SHA-256 + RSA-4096 certificate, and updates in place.",
                    "后台下载，校验 SHA-256 与 RSA-4096 签名证书后原位更新。",
                    "पृष्ठभूमि में डाउनलोड करता है, SHA-256 व प्रमाणपत्र जाँचकर अपडेट करता है।",
                    "Descarga en segundo plano, verifica SHA-256 y certificado RSA-4096 y actualiza en el lugar.",
                    "ينزّل في الخلفية ويتحقق من SHA-256 وشهادة RSA-4096 ويحدّث مباشرة.",
                    "Télécharge en arrière-plan, vérifie SHA-256 et certificat RSA-4096 puis met à jour.",
                    "পটভূমিতে ডাউনলোড করে, SHA-256 ও RSA-4096 সার্টিফিকেট যাচাই করে আপডেট করে।",
                    "Baixa em segundo plano, confere o SHA-256 e o certificado RSA-4096 e atualiza sem perder seus dados.",
                    "Mengunduh di latar belakang, memverifikasi SHA-256 & sertifikat RSA-4096 lalu memperbarui.",
                    "پس منظر میں ڈاؤن لوڈ کر کے SHA-256 اور سرٹیفکیٹ کی تصدیق کے بعد اپ ڈیٹ کرتا ہے۔",
                ),
                color = C.dim,
                fontSize = 13.sp,
            )
        }
    }

    val activeRelease = when (phase) {
        is AppUpdater.Phase.Available -> phase.release
        is AppUpdater.Phase.Downloading -> phase.release
        is AppUpdater.Phase.Verifying -> phase.release
        is AppUpdater.Phase.Installing -> phase.release
        is AppUpdater.Phase.AwaitingConfirmation -> phase.release
        is AppUpdater.Phase.PermissionRequired -> phase.release
        is AppUpdater.Phase.Failed -> phase.release
        else -> null
    }

    Card(padding = 14.dp) {
        installed?.let { info ->
            DetailLine(
                tr("Installed build code", "当前构建代码", "इंस्टॉल कोड", "Código instalado", "رمز البناء المثبت", "Code installé", "ইনস্টল কোড", "Código instalado", "Kode terpasang", "انسٹال کوڈ"),
                info.longVersionCode.toString(),
            )
        }
        activeRelease?.takeIf { it.tagName.isNotEmpty() }?.let { rel ->
            DetailLine(
                tr("Official GitHub Release", "GitHub 官方发布", "आधिकारिक रिलीज़", "Release oficial", "الإصدار الرسمي", "Release officielle", "অফিশিয়াল রিলিজ", "Release oficial no GitHub", "Rilis resmi GitHub", "آفیشل ریلیز"),
                rel.tagName,
            )
            rel.expectedSha256Hex?.let { sha ->
                Label(tr("Official APK SHA-256", "官方 APK SHA-256", "आधिकारिक APK SHA-256", "APK SHA-256 oficial", "SHA-256 الرسمي", "SHA-256 officiel", "অফিশিয়াল APK SHA-256", "APK SHA-256 oficial", "SHA-256 APK resmi", "آفیشل APK SHA-256"))
                Mono(sha.chunked(16).joinToString(" "), C.dim, 11)
            }
        }
        installed?.let { info ->
            Label(tr("Pinned signing certificate (SHA-256)", "固定签名证书 (SHA-256)", "पिन किया गया प्रमाणपत्र (SHA-256)", "Certificado fijado (SHA-256)", "شهادة التوقيع المثبتة (SHA-256)", "Certificat épinglé (SHA-256)", "পিন করা সাইনিং সার্টিফিকেট", "Certificado fixado (SHA-256)", "Sertifikat tersemat (SHA-256)", "پن شدہ سرٹیفکیٹ (SHA-256)"))
            Mono(info.signingCertSha256Hex.chunked(16).joinToString(" "), C.dim, 11)
        }
    }

    when (phase) {
        AppUpdater.Phase.Idle, AppUpdater.Phase.Checking -> {
            Card(padding = 14.dp) {
                Text(
                    tr("Checking official repository…", "正在查询官方仓库…", "आधिकारिक रिपॉजिटरी की जाँच हो रही है…", "Consultando repositorio oficial…", "جارٍ فحص المستودع الرسمي…", "Vérification du dépôt officiel…", "অফিশিয়াল রিপোজিটরি দেখা হচ্ছে…", "Consultando repositório oficial…", "Memeriksa repositori resmi…", "آفیشل ریپوزٹری چیک ہو رہی ہے…"),
                    color = C.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                SpacerH(8.dp)
                UpdateProgressBar(0.12f, active = true)
            }
        }
        is AppUpdater.Phase.Downloading -> {
            val pct = if (phase.totalBytes > 0L) ((phase.bytesRead * 100L) / phase.totalBytes).coerceIn(0L, 100L) else 0L
            Card(padding = 14.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        tr("Downloading update…", "正在后台下载…", "अपडेट डाउनलोड हो रहा है…", "Descargando actualización…", "جارٍ تنزيل التحديث…", "Téléchargement en cours…", "আপডেট ডাউনলোড হচ্ছে…", "Baixando atualização…", "Mengunduh pembaruan…", "اپ ڈیٹ ڈاؤن لوڈ ہو رہی ہے…"),
                        color = C.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (phase.totalBytes > 0L) {
                        Mono("$pct%", C.text, 13)
                    }
                }
                SpacerH(8.dp)
                UpdateProgressBar(phase.progressFraction, active = true)
                SpacerH(6.dp)
                Text(
                    if (phase.totalBytes > 0L) {
                        "${formatMegabytes(phase.bytesRead)} / ${formatMegabytes(phase.totalBytes)} · " +
                            tr("continues if you close this panel", "关闭此面板后仍会在后台继续", "पैनल बंद करने पर भी जारी रहेगा", "continúa en segundo plano si cierras este panel", "يستمر في الخلفية عند الإغلاق", "continue en arrière-plan si fermé", "প্যানেল বন্ধ করলেও চলবে", "continua em segundo plano se você fechar esta aba", "tetap berjalan di latar belakang", "بند کرنے پر بھی پس منظر میں جاری رہے گا")
                    } else formatMegabytes(phase.bytesRead),
                    color = C.dim,
                    fontSize = 12.sp,
                )
            }
            Secondary(tr("Hide (continues in background)", "隐藏（后台继续）", "छिपाएँ (पृष्ठभूमि में जारी)", "Ocultar (sigue en segundo plano)", "إخفاء (يستمر في الخلفية)", "Masquer (continue en arrière-plan)", "লুকান (পটভূমিতে চলবে)", "Minimizar (continua de fundo)", "Sembunyikan (lanjut di latar)", "چھپائیں (پس منظر میں جاری)")) { sheets.dismiss() }
        }
        is AppUpdater.Phase.Verifying, is AppUpdater.Phase.Installing -> {
            val label = if (phase is AppUpdater.Phase.Verifying) {
                tr("Verifying SHA-256 integrity and RSA-4096 certificate…", "正在验证 SHA-256 完整性与 RSA-4096 证书…", "SHA-256 और RSA-4096 प्रमाणपत्र सत्यापित हो रहा है…", "Verificando integridad SHA-256 y certificado RSA-4096…", "جارٍ التحقق من SHA-256 وشهادة RSA-4096…", "Vérification SHA-256 et certificat RSA-4096…", "SHA-256 ও RSA-4096 সার্টিফিকেট যাচাই হচ্ছে…", "Verificando integridade SHA-256 e certificado RSA-4096…", "Memverifikasi SHA-256 dan sertifikat RSA-4096…", "SHA-256 اور RSA-4096 سرٹیفکیٹ کی تصدیق جاری…")
            } else {
                tr("Installing update via Android PackageInstaller…", "正在通过系统安装器应用更新…", "Android इंस्टॉलर के माध्यम से अपडेट लागू हो रहा है…", "Instalando actualización en Android…", "جارٍ تثبيت التحديث عبر نظام Android…", "Installation via Android PackageInstaller…", "Android ইনস্টলারের মাধ্যমে আপডেট হচ্ছে…", "Instalando atualização no sistema…", "Memasang pembaruan melalui sistem…", "سسٹم انسٹالر کے ذریعے اپ ڈیٹ جاری…")
            }
            Card(padding = 14.dp) {
                Text(label, color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                SpacerH(8.dp)
                UpdateProgressBar(phase.progressFraction ?: 0.94f, active = true)
            }
        }
        is AppUpdater.Phase.PermissionRequired -> {
            Notice(
                tr(
                    "Allow Lock Wallet once in Android settings so verified updates can install seamlessly.",
                    "请在系统设置中授权 Lock Wallet 安装应用（仅需一次），随后将自动继续更新。",
                    "सत्यापित अपडेट स्वतः इंस्टॉल करने के लिए सेटिंग्स में एक बार अनुमति दें।",
                    "Autoriza a Lock Wallet una sola vez en Ajustes de Android; la actualización continuará sola.",
                    "اسمح لـ Lock Wallet مرة واحدة من إعدادات Android ليبدأ التحديث تلقائياً.",
                    "Autorisez Lock Wallet une seule fois dans les paramètres Android ; la mise à jour reprendra automatiquement.",
                    "Android সেটিংসে একবার অনুমতি দিন; ফিরে এলে আপডেট স্বয়ংক্রিয়ভাবে শুরু হবে।",
                    "Autorize a Lock Wallet uma única vez nas configurações do Android; ao voltar, a atualização começa sozinha.",
                    "Izinkan Lock Wallet sekali di pengaturan Android; pembaruan akan lanjut otomatis.",
                    "Android سیٹنگز میں ایک بار اجازت دیں؛ واپسی پر اپ ڈیٹ خودکار شروع ہو جائے گی۔",
                ),
                Ic.SHIELD,
                strong = true,
            )
            Primary(
                tr("Allow updates from Lock Wallet", "前往授权安装更新", "अपडेट की अनुमति दें", "Autorizar actualizaciones", "السماح بالتحديثات", "Autoriser les mises à jour", "আপডেটের অনুমতি দিন", "Permitir atualização automática", "Izinkan pembaruan", "اپ ڈیٹ کی اجازت دیں"),
                icon = Ic.SHIELD,
                tag = "update-grant-perm-btn",
            ) {
                val permIntent = Intent(
                    AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.externalPicker = true
                runCatching { ctx.startActivity(permIntent) }.onFailure { c.externalPicker = false }
            }
        }
        is AppUpdater.Phase.AwaitingConfirmation -> {
            Notice(
                tr(
                    "APK verified! Confirm the one-time Android prompt to finish updating.",
                    "APK 校验通过！请在系统弹窗中确认完成更新。",
                    "APK सत्यापित! अपडेट पूरा करने के लिए सिस्टम प्रॉम्प्ट की पुष्टि करें।",
                    "¡APK verificado! Confirma el aviso del sistema para concluir.",
                    "تم التحقق من APK! أكّد نافذة النظام لإتمام التحديث.",
                    "APK vérifié ! Confirmez l’invite système pour terminer.",
                    "APK যাচাইকৃত! আপডেট শেষ করতে সিস্টেম প্রম্পট নিশ্চিত করুন।",
                    "APK verificado! Confirme na janela do Android para concluir a atualização.",
                    "APK terverifikasi! Konfirmasi jendela sistem untuk menyelesaikan.",
                    "APK تصدیق شدہ! اپ ڈیٹ مکمل کرنے کے لیے سسٹم ونڈو کی تصدیق کریں۔",
                ),
                Ic.CHECK,
                strong = true,
            )
            Primary(
                tr("Complete installation", "完成安装", "इंस्टॉलेशन पूरा करें", "Concluir instalación", "إتمام التثبيت", "Terminer l’installation", "ইনস্টলেশন সম্পন্ন করুন", "Concluir instalação", "Selesaikan pemasangan", "انسٹالیشن مکمل کریں"),
                icon = Ic.CHECK,
                tag = "update-confirm-btn",
            ) {
                c.externalPicker = true
                runCatching { ctx.startActivity(phase.confirmIntent) }.onFailure { c.externalPicker = false }
            }
        }
        is AppUpdater.Phase.UpToDate -> {
            Notice(
                tr(
                    "Lock Wallet is already up to date (${phase.releaseTag}).",
                    "当前已是最新发布版本 (${phase.releaseTag})。",
                    "Lock Wallet पहले से नवीनतम संस्करण (${phase.releaseTag}) पर है।",
                    "Lock Wallet ya está en la última publicación (${phase.releaseTag}).",
                    "محفظة Lock Wallet محدّثة بالفعل (${phase.releaseTag}).",
                    "Lock Wallet est déjà à jour (${phase.releaseTag}).",
                    "Lock Wallet ইতিমধ্যেই সর্বশেষ সংস্করণে (${phase.releaseTag}) আছে।",
                    "A Lock Wallet já está na publicação oficial mais recente (${phase.releaseTag}).",
                    "Lock Wallet sudah pada rilis terbaru (${phase.releaseTag}).",
                    "Lock Wallet پہلے ہی تازہ ترین ریلیز (${phase.releaseTag}) پر ہے۔",
                ),
                Ic.CHECK,
                strong = true,
            )
            Secondary(
                tr("Check again", "重新检查", "फिर से जांचें", "Comprobar de nuevo", "التحقق مجدداً", "Vérifier à nouveau", "আবার দেখুন", "Verificar novamente", "Periksa lagi", "دوبارہ چیک کریں"),
                icon = Ic.REFRESH,
                tag = "update-check-btn",
            ) { AppUpdater.checkInBackground(ctx) }
        }
        is AppUpdater.Phase.Available -> {
            Notice(
                tr(
                    "Official release ${phase.release.tagName} available. Ready for verified background update.",
                    "发现官方版本 ${phase.release.tagName}，可一键后台验证更新。",
                    "आधिकारिक रिलीज़ ${phase.release.tagName} उपलब्ध है।",
                    "Publicación oficial ${phase.release.tagName} disponible para actualizar en segundo plano.",
                    "الإصدار الرسمي ${phase.release.tagName} متاح للتحديث الموثق في الخلفية.",
                    "Publication officielle ${phase.release.tagName} prête pour la mise à jour.",
                    "অফিশিয়াল রিলিজ ${phase.release.tagName} পটভূমিতে আপডেটের জন্য প্রস্তুত।",
                    "Nova publicação oficial (${phase.release.tagName}) pronta para atualização verificada em segundo plano.",
                    "Rilis resmi ${phase.release.tagName} siap diperbarui di latar belakang.",
                    "آفیشل ریلیز ${phase.release.tagName} پس منظر میں اپ ڈیٹ کے لیے تیار ہے۔",
                ),
                Ic.INFO,
                strong = true,
            )
            Primary(
                tr("Update now", "立即更新", "अभी अपडेट करें", "Actualizar ahora", "تحديث الآن", "Mettre à jour maintenant", "এখনই আপডেট করুন", "Atualizar agora", "Perbarui sekarang", "ابھی اپ ڈیٹ کریں"),
                icon = Ic.SHIELD,
                tag = "update-install-btn",
            ) { AppUpdater.startBackgroundUpdate(ctx, phase.release) }
            Secondary(
                tr("Refresh status", "刷新状态", "स्थिति रीफ़्रेश करें", "Actualizar estado", "تحديث الحالة", "Actualiser", "পুনরায় দেখুন", "Consultar GitHub novamente", "Segarkan status", "دوبارہ چیک کریں"),
                icon = Ic.GLOBE,
                tag = "update-check-btn",
            ) { AppUpdater.checkInBackground(ctx) }
        }
        is AppUpdater.Phase.Installed -> {
            Notice(
                AppUpdater.latestInstallStatus ?: tr("Update installed successfully.", "更新已成功安装。", "अपडेट सफलतापूर्वक इंस्टॉल हो गया।", "Actualización instalada correctamente.", "تم تثبيت التحديث بنجاح.", "Mise à jour installée avec succès.", "আপডেট সফলভাবে ইনস্টল হয়েছে।", "Atualização concluída com sucesso.", "Pembaruan berhasil dipasang.", "اپ ڈیٹ کامیابی سے انسٹال ہو گئی۔"),
                Ic.CHECK,
                strong = true,
            )
            Primary(S.DONE) { sheets.dismiss() }
        }
        is AppUpdater.Phase.Failed -> {
            Notice(phase.message, Ic.WARN, strong = true)
            if (phase.release != null) {
                Primary(
                    tr("Try update again", "重试更新", "पुनः अपडेट करें", "Reintentar actualización", "إعادة محاولة التحديث", "Réessayer la mise à jour", "আবার চেষ্টা করুন", "Tentar atualizar novamente", "Coba perbarui lagi", "دوبارہ اپ ڈیٹ کریں"),
                    icon = Ic.SHIELD,
                    tag = "update-install-btn",
                ) { AppUpdater.startBackgroundUpdate(ctx, phase.release) }
            }
            Secondary(
                tr("Check GitHub", "查询 GitHub 更新", "GitHub जांचें", "Consultar GitHub", "التحقق من GitHub", "Consulter GitHub", "GitHub দেখুন", "Consultar GitHub", "Periksa GitHub", "GitHub چیک کریں"),
                icon = Ic.GLOBE,
                tag = "update-check-btn",
            ) { AppUpdater.checkInBackground(ctx) }
        }
    }
}

private fun utf8NfcByteLength(value: String): Int {
    val normalized = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC)
    val encoder = Charsets.UTF_8.newEncoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    val encoded = try {
        encoder.encode(java.nio.CharBuffer.wrap(normalized))
    } catch (_: java.nio.charset.CharacterCodingException) {
        return -1
    }
    val length = encoded.remaining()
    if (encoded.hasArray()) encoded.array().fill(0)
    return length
}
