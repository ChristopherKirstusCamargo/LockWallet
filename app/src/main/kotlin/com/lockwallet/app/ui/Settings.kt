package com.lockwallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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
        Row(Modifier.fillMaxWidth().glass().pressable { c.go(Screen.Detail(w.id)) }.padding(16.dp).testTag("profile-card"),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(w.name, 56.dp, Modifier.shared("avatar-${w.id}"), photoPath = c.profilePhotoPath(w.id), photoRevision = c.profilePhotoRevision)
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
            SettingsSection.ABOUT -> Group {
                ListRow(tr("Help", "帮助指南", "सहायता", "Ayuda", "مساعدة", "Aide", "সহায়তা", "Ajuda", "Bantuan", "مدد"), Ic.HELP, tag = "help-index") { sheets.show { HelpIndex() } }
                Divider()
                ListRow(tr("Check for updates", "检查更新", "अपडेट जांचें", "Verificar actualizaciones", "التحقق من التحديثات", "Vérifier les mises à jour", "আপডেট খুঁজুন", "Verificar atualizações", "Periksa pembaruan", "اپ ڈیٹس چیک کریں"), Ic.REFRESH, tag = "check-updates") { sheets.show { UpdateSheet() } }
                Divider()
                ListRow(tr("About Lock Wallet", "关于 Lock Wallet", "Lock Wallet के बारे में", "Sobre Lock Wallet", "حول Lock Wallet", "À propos de Lock Wallet", "Lock Wallet সম্পর্কে", "Sobre a Lock Wallet", "Tentang Lock Wallet", "Lock Wallet کے بارے میں"), Ic.INFO, tag = "about") { sheets.show { HelpBody(Help.ABOUT) } }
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
            Box(Modifier.size(38.dp).then(if (autoSelected) Modifier.clip(CircleShape).background(C.text) else Modifier.glass(CircleShape)), contentAlignment = Alignment.Center) {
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
                Box(Modifier.size(38.dp).then(if (selected) Modifier.clip(CircleShape).background(C.text) else Modifier.glass(CircleShape)), contentAlignment = Alignment.Center) {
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
    Box(Modifier.size(40.dp).then(if (selected) Modifier.clip(CircleShape).background(C.text) else Modifier.glass(CircleShape)), contentAlignment = Alignment.Center) {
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
    var primary by remember(cfg) { mutableStateOf(if (cfg.primaryUrl == d.primaryUrl) "" else cfg.primaryUrl) }
    Screen(
        tr("Network server", "网络服务器", "नेटवर्क सर्वर", "Servidor de red", "خادم الشبكة", "Serveur réseau", "নেটওয়ার্ক সার্ভার", "Servidor da rede", "Server jaringan", "نیٹ ورک سرور"),
        onBack = { c.chain.notice = null; c.home(); c.tab = Tab.SETTINGS },
        help = Help.RPC,
        imeAware = true,
        bottom = {
            c.chain.notice?.let { Notice(it, Ic.INFO) }
            ErrorText(c.error)
            if (c.busy) Busy(tr("Checking server…", "正在验证节点…", "सर्वर की जाँच हो रही है…", "Comprobando servidor…", "جارٍ فحص الخادم…", "Vérification du serveur…", "সার্ভার যাচাই হচ্ছে…", "Conferindo o servidor…", "Memeriksa server…", "سرور چیک ہو رہا ہے…")) else {
                Primary(tr("Test and save", "测试并保存", "जांचें और सहेजें", "Probar y guardar", "اختبار وحفظ", "Tester et enregistrer", "পরীক্ষা ও সংরক্ষণ", "Testar e salvar", "Uji dan simpan", "ٹیسٹ اور محفوظ کریں"), tag = "rpc-save") { c.chain.saveEndpoints(primary) }
                if (c.prefs.customRpc) Secondary(tr("Restore default", "恢复默认", "डिफ़ॉल्ट पर लौटें", "Volver al predeterminado", "العودة للافتراضي", "Revenir par défaut", "ডিফল্টে ফিরুন", "Voltar ao padrão", "Kembali ke bawaan", "ڈیفالٹ پر واپس جائیں")) { c.chain.resetEndpoints() }
            }
        },
    ) {
        Group {
            ListRow(tr("Network", "网络", "नेटवर्क", "Red", "الشبكة", "Réseau", "নেটওয়ার্ক", "Rede", "Jaringan", "نیٹ ورک"), Ic.GLOBE, value = "Solana", help = Help.GENESIS, chevron = false)
            Divider()
            ListRow(tr("Primary", "主节点", "प्राथमिक", "Principal", "الرئيسي", "Principal", "প্রধান", "Principal", "Utama", "بنیادی"), Ic.LINK, hostLabel(cfg.primaryUrl), chevron = false)
            Divider()
            ListRow(tr("Fallback", "备用校验节点", "बैकअप", "Reserva", "الاحتياطي", "Secours", "ব্যাকআপ", "Reserva", "Cadangan", "بیک اپ"), Ic.LINK, hostLabel(cfg.secondaryUrl), chevron = false)
        }
        Label(tr("Custom primary (optional)", "自定义主节点（可选）", "कस्टम सर्वर (वैकल्पिक)", "Servidor propio (opcional)", "خادم مخصص (اختياري)", "Serveur personnalisé (optionnel)", "কাস্টম সার্ভার (ঐচ্ছিক)", "Servidor próprio (opcional)", "Server kustom (opsional)", "کسٹم سرور (اختیاری)"))
        Field(primary, { primary = it.trim().take(512) }, tr("Primary — blank = default", "主节点 — 留空使用默认", "प्राथमिक — खाली = डिफ़ॉल्ट", "Principal — vacío = predeterminado", "الرئيسي — فارغ = افتراضي", "Principal — vide = défaut", "প্রধান — খালি = ডিফল্ট", "Principal — vazio = padrão", "Utama — kosong = bawaan", "بنیادی — خالی = ڈیفالٹ"), keyboard = KeyboardType.Uri, mono = true)
        Body(tr(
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
        Column(Modifier.fillMaxWidth().glass().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
        Column(Modifier.fillMaxWidth().glass()) {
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

    Screen("", onBack = { c.home() }, imeAware = true) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.clip(CircleShape).pressable(haptic = Haptic.TICK) { p.pickProfilePhoto(w.id) { bytes -> if (bytes != null) c.prepareProfilePhoto(w.id, bytes) } }
                .semantics { contentDescription = if (photoPath == null) addPhotoTxt else chgPhotoTxt }.testTag("profile-photo-pick")) {
                Avatar(w.name, 96.dp, Modifier.shared("avatar-${w.id}"), photoPath, c.profilePhotoRevision)
            }
            FitText(w.name, C.text, 28.sp, FontWeight.Black, Modifier.fillMaxWidth())
            Chip(shortAddress(w.address.toBase58()), icon = Ic.COPY) { p.copyAddress(w.address.toBase58()) }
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
            } else ListRow(S.RENAME, Ic.PERSON, value = w.name) { renaming = true }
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
                Mono(groupedAddress(w.address.toBase58()), C.text, 15)
                val originTxt = if (w.isMnemonic) {
                    val idx = w.accountIndex + 1
                    tr("Account $idx of recovery phrase", "助记词第 $idx 个派生账户", "रिकवरी वाक्यांश का खाता $idx", "Cuenta $idx de la frase de recuperación", "الحساب $idx من عبارة الاسترداد", "Compte $idx de la phrase de récupération", "রিকভারি ফ্রেজের অ্যাকাউন্ট $idx", "Conta $idx da frase de recuperação", "Akun $idx dari frasa pemulihan", "ریکوری فریز کا اکاؤنٹ $idx")
                } else tr("Imported key (no phrase)", "导入私钥（无助记词）", "आयातित कुंजी (बिना वाक्यांश)", "Clave importada (sin frase)", "مفتاح مستورد (بلا عبارة)", "Clé importée (sans phrase)", "ইমপোর্ট করা কী (ফ্রেজ ছাড়া)", "Chave importada (sem frase)", "Kunci impor (tanpa frasa)", "درآمد شدہ کلید (بغیر فریز)")
                Text(originTxt, color = C.dim, fontSize = 13.sp)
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

/** Self-update verification sheet against the official GitHub repository (HTTPS + SHA-256 + signing cert pin, §17.2). */
@Composable
private fun ColumnScope.UpdateSheet() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed = remember { AppUpdater.installedArchiveInfo(ctx) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var release by remember { mutableStateOf<AppUpdater.ReleaseInfo?>(null) }
    val installerStatus = AppUpdater.latestInstallStatus

    Text(tr("Verified updates", "签名验证更新", "सत्यापित अपडेट", "Actualizaciones verificadas", "تحديثات موثقة", "Mises à jour vérifiées", "যাচাইকৃত আপডেট", "Atualizações verificadas", "Pembaruan terverifikasi", "تصدیق شدہ اپ ڈیٹس"), color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Body(tr(
        "Checks the official GitHub Release over HTTPS, verifies the APK SHA-256, and requires the exact same signing certificate before handing off to Android.",
        "通过 HTTPS 查询官方 GitHub Release，校验 APK SHA-256 并要求与当前安装完全相同的数字签名证书。",
        "आधिकारिक GitHub रिलीज़ की जाँच करता है, SHA-256 और समान हस्ताक्षर प्रमाणपत्र सत्यापित करता है।",
        "Consulta el Release oficial en GitHub, verifica SHA-256 y exige el mismo certificado de firma.",
        "يتحقق من الإصدار الرسمي على GitHub وبصمة SHA-256 ونفس شهادة التوقيع قبل التثبيت.",
        "Vérifie la Release GitHub officielle, le SHA-256 et le certificat de signature identique.",
        "অফিশিয়াল GitHub রিলিজ, SHA-256 এবং একই সাইনিং সার্টিফিকেট যাচাই করে ইনস্টল করে।",
        "Consulta a Release oficial no GitHub, confere o SHA-256 e exige o mesmo certificado digital desta instalação antes de instalar.",
        "Memeriksa Release resmi GitHub, SHA-256, dan sertifikat tanda tangan yang sama sebelum memasang.",
        "آفیشل GitHub ریلیز، SHA-256 اور یکساں دستخطی سرٹیفکیٹ کی تصدیق کے بعد انسٹال کرتا ہے۔",
    ))
    installed?.let { info ->
        Card(padding = 14.dp) {
            DetailLine(tr("Installed build code", "当前构建代码", "इंस्टॉल कोड", "Código instalado", "رمز البناء المثبت", "Code installé", "ইনস্টল কোড", "Código instalado", "Kode terpasang", "انسٹال کوڈ"), info.longVersionCode.toString())
            Label(tr("Signing certificate (SHA-256)", "签名证书 (SHA-256)", "हस्ताक्षर प्रमाणपत्र (SHA-256)", "Certificado de firma (SHA-256)", "شهادة التوقيع (SHA-256)", "Certificat de signature (SHA-256)", "সাইনিং সার্টিফিকেট (SHA-256)", "Certificado de assinatura (SHA-256)", "Sertifikat tanda tangan (SHA-256)", "سائننگ سرٹیفکیٹ (SHA-256)"))
            Mono(info.signingCertSha256Hex.chunked(16).joinToString(" "), C.dim, 11)
        }
    }
    release?.let { rel ->
        Card(padding = 14.dp) {
            DetailLine(tr("GitHub Release", "GitHub 发布标签", "GitHub रिलीज़", "Publicación GitHub", "إصدار GitHub", "Publication GitHub", "GitHub রিলিজ", "Publicação GitHub", "Rilis GitHub", "GitHub ریلیز"), rel.tagName)
            rel.expectedSha256Hex?.let { sha ->
                Label(tr("Official APK SHA-256", "官方 APK SHA-256", "आधिकारिक APK SHA-256", "APK SHA-256 oficial", "SHA-256 الرسمي", "SHA-256 officiel de l’APK", "অফিশিয়াল APK SHA-256", "APK SHA-256 oficial", "SHA-256 APK resmi", "آفیشل APK SHA-256"))
                Mono(sha.chunked(16).joinToString(" "), C.dim, 11)
            }
        }
    }
    status?.let { Notice(it, Ic.INFO, strong = true) }
    installerStatus?.let { Notice(it, Ic.CHECK, strong = true) }
    if (busy) {
        Busy(tr("Verifying integrity and signature…", "正在校验完整性与数字签名…", "अखंडता और हस्ताक्षर सत्यापित हो रहे हैं…", "Verificando integridad y firma…", "جارٍ التحقق من السلامة والتوقيع…", "Vérification de l’intégrité et de la signature…", "অখণ্ডতা ও স্বাক্ষর যাচাই হচ্ছে…", "Verificando integridade e assinatura…", "Memverifikasi integritas dan tanda tangan…", "سالمیت اور دستخط کی تصدیق جاری…"))
    } else {
        Primary(tr("Check GitHub", "查询 GitHub 更新", "GitHub जांचें", "Consultar GitHub", "التحقق من GitHub", "Consulter GitHub", "GitHub দেখুন", "Consultar GitHub", "Periksa GitHub", "GitHub چیک کریں"), icon = Ic.GLOBE, tag = "update-check-btn") {
            busy = true; status = null; AppUpdater.latestInstallStatus = null
            scope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { AppUpdater.fetchLatestRelease() } }
                res.onSuccess { rel ->
                    release = rel
                    status = tr(
                        "Release found (${rel.tagName}). Ready for cryptographic verification and installation.",
                        "发现发布版本 (${rel.tagName})，可进行密码学校验与安装。",
                        "रिलीज़ मिली (${rel.tagName})। सत्यापन और इंस्टॉलेशन के लिए तैयार।",
                        "Release encontrada (${rel.tagName}). Lista para verificación e instalación.",
                        "تم العثور على الإصدار (${rel.tagName}). جاهز للتحقق والتثبيت.",
                        "Publication trouvée (${rel.tagName}). Prête pour vérification et installation.",
                        "রিলিজ পাওয়া গেছে (${rel.tagName})। যাচাই ও ইনস্টলের জন্য প্রস্তুত।",
                        "Release encontrada (${rel.tagName}). Pronta para conferência criptográfica e instalação.",
                        "Rilis ditemukan (${rel.tagName}). Siap diverifikasi dan dipasang.",
                        "ریلیز مل گئی (${rel.tagName})۔ تصدیق اور انسٹال کے لیے تیار۔",
                    )
                }.onFailure { err ->
                    status = err.message ?: tr("Could not check updates right now.", "当前无法查询更新。", "अभी अपडेट की जाँच नहीं हो सकी।", "No se pudo consultar actualizaciones ahora.", "تعذر التحقق من التحديثات الآن.", "Impossible de vérifier les mises à jour.", "এখন আপডেট দেখা যায়নি।", "Não foi possível consultar atualizações agora.", "Gagal memeriksa pembaruan saat ini.", "اس وقت اپ ڈیٹس چیک نہیں ہو سکیں۔")
                }
                busy = false
            }
        }
        release?.let { rel ->
            Secondary(tr("Download, verify, and install", "下载、校验并安装", "डाउनलोड, सत्यापित और इंस्टॉल करें", "Descargar, verificar e instalar", "تنزيل وتحقق وتثبيت", "Télécharger, vérifier et installer", "ডাউনলোড, যাচাই ও ইনস্টল করুন", "Baixar, verificar e instalar", "Unduh, verifikasi, dan pasang", "ڈاؤن لوڈ، تصدیق اور انسٹال کریں"), icon = Ic.SHIELD, tag = "update-install-btn") {
                busy = true; status = null; AppUpdater.latestInstallStatus = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching { AppUpdater.downloadVerifyAndInstall(ctx, rel) }
                    }
                    res.onSuccess { vr ->
                        status = when (vr) {
                            is AppUpdater.VerifyResult.Verified -> tr(
                                "Verified APK (code ${vr.archiveInfo.longVersionCode}). Confirm installation in the Android prompt.",
                                "APK 已验证通过（代码 ${vr.archiveInfo.longVersionCode}），请在系统弹窗中确认安装。",
                                "APK सत्यापित (कोड ${vr.archiveInfo.longVersionCode})। Android इंस्टॉलर खुला है।",
                                "APK verificado (código ${vr.archiveInfo.longVersionCode}). Instalador de Android abierto.",
                                "تم التحقق من APK (الرمز ${vr.archiveInfo.longVersionCode}). فُتح مثبت Android.",
                                "APK vérifié (code ${vr.archiveInfo.longVersionCode}). Installateur Android ouvert.",
                                "APK যাচাইকৃত (কোড ${vr.archiveInfo.longVersionCode})। Android ইনস্টলার খোলা হয়েছে।",
                                "APK verificado (código ${vr.archiveInfo.longVersionCode}). Instalador do Android aberto.",
                                "APK terverifikasi (kode ${vr.archiveInfo.longVersionCode}). Penginstal Android dibuka.",
                                "APK تصدیق شدہ (کوڈ ${vr.archiveInfo.longVersionCode})۔ Android انسٹالر کھل گیا ہے۔",
                            )
                            is AppUpdater.VerifyResult.Rejected -> tr(
                                "Blocked for security: ${vr.reason}",
                                "已安全拦截：${vr.reason}",
                                "सुरक्षा हेतु रोका गया: ${vr.reason}",
                                "Bloqueado por seguridad: ${vr.reason}",
                                "تم الحظر للأمان: ${vr.reason}",
                                "Bloqué par sécurité : ${vr.reason}",
                                "নিরাপত্তার জন্য ব্লক: ${vr.reason}",
                                "Bloqueado por segurança: ${vr.reason}",
                                "Diblokir demi keamanan: ${vr.reason}",
                                "حفاظت کے لیے بلاک: ${vr.reason}",
                            )
                        }
                    }.onFailure { err ->
                        status = err.message ?: tr("Failed to download or verify update.", "下载或验证更新失败。", "अपडेट डाउनलोड या सत्यापित करने में विफल।", "Error al descargar o verificar actualización.", "فشل تنزيل أو فحص التحديث.", "Échec du téléchargement ou de la vérification.", "ডাউনলোড বা যাচাই ব্যর্থ হয়েছে।", "Falha ao baixar ou verificar atualização.", "Gagal mengunduh atau memverifikasi pembaruan.", "اپ ڈیٹ ڈاؤن لوڈ یا تصدیق میں ناکامی۔")
                    }
                    busy = false
                }
            }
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
