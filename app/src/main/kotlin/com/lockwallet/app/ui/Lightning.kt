package com.lockwallet.app.ui

import androidx.compose.animation.animateContentSize
import com.lockwallet.app.ui.foundation.appear
import com.lockwallet.app.ui.foundation.rememberAppear
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.Loadable
import com.lockwallet.app.Screen
import com.lockwallet.app.SettingsSection
import com.lockwallet.app.Tab
import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.tx.FeeMath
import com.lockwallet.data.rpc.ComputeBudget
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.math.BigDecimal
import java.math.RoundingMode

// ======================================================================= Shared Fee Breakdown (§3.4)

@Composable
private fun LightningFeeSelectorAndBreakdown(
    selectedMultiplier: LightningMultiplier,
    allBudgets: Map<LightningMultiplier, ComputeBudget>,
    quotesLive: Boolean,
    feeError: String?,
    valuation: Valuation,
    enabled: Boolean = true,
    selectorTagPrefix: String,
    groupTag: String? = null,
    amountLamports: Long? = null,
    onSelect: (LightningMultiplier) -> Unit,
) {
    val activeBudget = allBudgets[selectedMultiplier]
    val base2xBudget = allBudgets[LightningMultiplier.X2]

    // One segmented control for the whole app: the Lightning multiplier now uses the canonical
    // Segmented (Home.kt) instead of a third, hand-built copy with its own radius (14 dp vs
    // circle), height (44 dp vs 42 dp), type size (15 sp vs 14 sp) and spring. Same function —
    // 2x/3x/4x/5x, same test tags, same disabled behaviour — one visual and one motion.
    Segmented(
        options = LightningMultiplier.entries.map { it.label },
        selected = LightningMultiplier.entries.indexOf(selectedMultiplier).coerceAtLeast(0),
        modifier = Modifier.then(if (groupTag != null) Modifier.testTag(groupTag) else Modifier),
        segTags = LightningMultiplier.entries.map { "$selectorTagPrefix${it.label}" },
        enabled = enabled,
        tagPrefix = "",
        onSelect = { i -> val m = LightningMultiplier.entries[i]; if (m != selectedMultiplier) onSelect(m) },
    )

    if (activeBudget != null) {
        val baseLamports = FeeMath.LAMPORTS_PER_SIGNATURE
        val prioLamports = activeBudget.priorityLamports
        val totalFee = activeBudget.totalFeeLamports
        val totalFeeFiat = valuation.price?.let { pr ->
            valuation.fiat?.let { fi -> formatFiat(Amounts.toDecimal(totalFee, 9).multiply(pr), fi) }
        }
        val base2xFee = base2xBudget?.totalFeeLamports ?: totalFee
        val deltaVs2x = (totalFee - base2xFee).coerceAtLeast(0L)
        val pctVs2x = if (base2xFee > 0L && deltaVs2x > 0L) {
            BigDecimal.valueOf(deltaVs2x).multiply(BigDecimal(100))
                .divide(BigDecimal.valueOf(base2xFee), 1, RoundingMode.HALF_UP)
                .toPlainString()
                .let { if (I18n.lang.usesCommaDecimal) it.replace('.', ',') else it }
        } else null
        val deltaFiat = if (deltaVs2x > 0L) {
            valuation.price?.let { pr ->
                valuation.fiat?.let { fi -> formatFiat(Amounts.toDecimal(deltaVs2x, 9).multiply(pr), fi) }
            }
        } else null

        Column(
            Modifier.fillMaxWidth().animateContentSize(Motion.content()).padding(top = 4.dp).testTag("lightning-fee-breakdown"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StackedLine(
                tr("Estimated fee (${selectedMultiplier.label})", "预估网络费 (${selectedMultiplier.label})", "अनुमानित शुल्क (${selectedMultiplier.label})", "Comisión estimada (${selectedMultiplier.label})", "الرسوم المقدرة (${selectedMultiplier.label})", "Frais estimés (${selectedMultiplier.label})", "আনুমানিক ফি (${selectedMultiplier.label})", "Taxa estimada (${selectedMultiplier.label})", "Perkiraan biaya (${selectedMultiplier.label})", "متوقع فیس (${selectedMultiplier.label})"),
                "${Fmt.sol(totalFee)} SOL" + (totalFeeFiat?.let { " · $it" } ?: ""),
            )
            StackedLine(
                tr("Base signature fee", "基础签名费", "आधार हस्ताक्षर शुल्क", "Comisión base de firma", "رسوم التوقيع الأساسية", "Frais de base", "বেস স্বাক্ষর ফি", "Taxa base da assinatura", "Biaya dasar tanda tangan", "بنیادی دستخطی فیس"),
                "${Fmt.sol(baseLamports)} SOL",
            )
            StackedLine(
                tr("Priority (${selectedMultiplier.label})", "优先费 (${selectedMultiplier.label})", "प्राथमिकता (${selectedMultiplier.label})", "Prioridad (${selectedMultiplier.label})", "الأولوية (${selectedMultiplier.label})", "Priorité (${selectedMultiplier.label})", "অগ্রাধিকার (${selectedMultiplier.label})", "Prioridade (${selectedMultiplier.label})", "Prioritas (${selectedMultiplier.label})", "ترجیح (${selectedMultiplier.label})"),
                "${Fmt.sol(prioLamports)} SOL",
            )
            StackedLine(
                tr("Impact vs 2x", "相比 2x 差额", "2x से अंतर", "Impacto frente a 2x", "الفرق مقابل 2x", "Écart vs 2x", "2x-এর তুলনায় পার্থক্য", "Impacto vs 2x", "Selisih vs 2x", "2x سے فرق"),
                if (selectedMultiplier == LightningMultiplier.X2 || deltaVs2x == 0L) {
                    tr("Baseline (2x)", "基准档 (2x)", "आधार स्तर (2x)", "Base Relámpago (2x)", "المستوى الأساسي (2x)", "Référence (2x)", "ভিত্তি (2x)", "Base Relâmpago (2x)", "Dasar (2x)", "بنیادی سطح (2x)")
                } else {
                    "+${Fmt.sol(deltaVs2x)} SOL" + (pctVs2x?.let { " (+$it%)" } ?: "") + (deltaFiat?.let { " · +$it" } ?: "")
                },
            )
            if (amountLamports != null && amountLamports > 0L) {
                val grandTotal = amountLamports + totalFee
                val grandFiat = valuation.price?.let { pr ->
                    valuation.fiat?.let { fi -> formatFiat(Amounts.toDecimal(grandTotal, 9).multiply(pr), fi) }
                }
                StackedLine(
                    tr("Estimated total", "预计总支出", "कुल अनुमानित लागत", "Total estimado", "الإجمالي المقدر", "Total estimé", "মোট আনুমানিক খরচ", "Total estimado", "Perkiraan total", "متوقع کل"),
                    "${Fmt.sol(grandTotal)} SOL" + (grandFiat?.let { " · $it" } ?: ""),
                )
            }
            val sourceNote = when {
                quotesLive -> tr("Live Solana Mainnet prioritization quote.", "实时 Solana 主网优先费报价。", "लाइव Solana मेननेट प्राथमिकता दर।", "Cotización prioritaria en vivo de Solana Mainnet.", "تسعير أولوية مباشر من شبكة Solana.", "Tarif de priorité Mainnet en direct.", "লাইভ Solana মেইননেট অগ্রাধিকার হার।", "Cotação de prioridade ao vivo da rede Solana.", "Kuotasi prioritas langsung Mainnet Solana.", "لائیو Solana مین نیٹ ترجیحی شرح۔")
                feeError != null -> tr("Offline: showing minimum protocol floor (sending requires live quote).", "当前离线：显示最低基准估算（实际发送需联网实时报价）。", "ऑफ़लाइन: न्यूनतम आधार शुल्क दिख रहा है।", "Sin conexión: mostrando piso mínimo (enviar exige cotización en vivo).", "غير متصل: يُعرض الحد الأدنى المرجعي.", "Hors ligne : affichage du plancher minimal.", "অফলাইন: ন্যূনতম ভিত্তি হার দেখানো হচ্ছে।", "Sem conexão: exibindo piso mínimo de referência (o envio exige cotação ao vivo).", "Offline: menampilkan batas minimum referensi.", "آف لائن: کم از کم حوالہ جاتی فیس دکھائی جا رہی ہے۔")
                else -> tr("Fetching live network priority…", "正在查询实时网络优先费…", "लाइव प्राथमिकता शुल्क लाया जा रहा है…", "Consultando prioridad de red…", "جارٍ جلب رسوم الأولوية…", "Consultation des frais réseau…", "নেটওয়ার্ক ফি আনা হচ্ছে…", "Consultando prioridade da rede…", "Mengambil prioritas jaringan…", "نیٹ ورک فیس چیک ہو رہی ہے…")
            }
            Text(sourceNote, color = C.dim, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

/** Fee breakdown row: always label over value, flush with the selector above it. */
@Composable
private fun StackedLine(k: String, v: String) = DetailLine(k, v, stacked = true, inset = false)

// ======================================================================= Envio Relâmpago — Settings

@Composable
fun LightningSettingsScreen(c: AppController) {
    if (!c.lightningSettingsAuthorized) {
        LaunchedEffect(Unit) {
            // Only re-request authorization when this screen really is the active destination. Firing while a
            // navigation to an Authorize purpose (add/rename/remove/multiplier) is in flight used to replace the
            // pending purpose with OpenLightningSettings: the PIN then re-opened settings and the address was
            // never saved — the “PIN + biometrics loop” reported on device.
            if (c.screen == Screen.Settings(SettingsSection.LIGHTNING)) c.openLightningSettings()
        }
        return
    }
    @Suppress("UNUSED_VARIABLE") val lv = c.chain.lightningVersion
    val pol = c.chain.lightningPolicy
    val tampered = pol.isTampered()
    val addresses = pol.trustedAddresses()
    val currentMultiplier = pol.multiplier()
    val v = valuation(c)
    val sheets = LocalSheets.current

    // A failed save after authentication restores what was typed instead of wiping the form.
    val savedForm = c.pendingLightningForm
    var label by remember { mutableStateOf(savedForm?.second ?: "") }
    var address by remember { mutableStateOf(savedForm?.first ?: "") }
    var cooldownMs by remember { mutableLongStateOf(c.chain.lightningRemainingCooldownMs()) }

    LaunchedEffect(lv, addresses.firstOrNull()?.address) {
        c.chain.refreshLightningAllEstimates(addresses.firstOrNull()?.address)
        c.chain.refreshLightningCooldownClock()
        cooldownMs = c.chain.lightningRemainingCooldownMs()
        while (isActive) {
            cooldownMs = c.chain.lightningRemainingCooldownMs()
            delay(1_000)
        }
    }

    val validAddr = address.trim().let { it.length >= 32 && SolanaPublicKey.fromBase58OrNull(it) != null }
    val canAdd = !tampered && cooldownMs == 0L && label.isNotBlank() && validAddr

    Screen(
        tr("Lightning Send", "闪电发送", "त्वरित भेजें", "Envío Relámpago", "الإرسال السريع", "Envoi Éclair", "লাইটনিং সেন্ড", "Envio Relâmpago", "Kirim Kilat", "لائٹننگ سینڈ"),
        onBack = { c.error = null; c.tab = Tab.SETTINGS; c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
    ) {
        if (tampered) {
            Notice(
                tr(
                    "Protected Lightning Send storage failed integrity verification. Fast transfers are locked for safety.",
                    "闪电发送受保护数据未通过完整性校验，出于安全已锁定快速发送。",
                    "त्वरित भेजने के डेटा की अखंडता जाँच विफल रही। सुरक्षा हेतु लॉक किया गया।",
                    "Los datos protegidos de Envío Relámpago fallaron la verificación de integridad.",
                    "فشل فحص سلامة بيانات الإرسال السريع؛ تم القفل للأمان.",
                    "Échec de vérification d’intégrité des données Envoi Éclair.",
                    "লাইটনিং সেন্ড ডেটার অখণ্ডতা যাচাই ব্যর্থ হয়েছে।",
                    "Os dados protegidos do Envio Relâmpago falharam na verificação de integridade. Por segurança, os envios rápidos estão bloqueados.",
                    "Data Kirim Kilat gagal verifikasi integritas.",
                    "لائٹننگ سینڈ ڈیٹا کی سالمیت کی تصدیق ناکام رہی۔",
                ),
                Ic.WARN,
                strong = true,
            )
        }

        Group(
            tr("Choose your Lightning transaction fee", "选择闪电交易优先倍率", "अपना त्वरित शुल्क गुणक चुनें", "Elige tu comisión de Envío Relámpago", "اختر مضاعف رسوم الإرسال السريع", "Choisissez votre multiplicateur Éclair", "লাইটনিং ট্রানজ্যাকশন ফি বেছে নিন", "Escolha sua taxa de transação Relâmpago", "Pilih biaya transaksi Kilat Anda", "اپنی لائٹننگ ٹرانزیکشن فیس منتخب کریں"),
            Help.LIGHTNING,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Body(tr(
                    "Dedicated multiplier over Solana priority fees exclusively for Lightning Send — works even before adding addresses and never affects traditional Send.",
                    "仅作用于闪电发送的独立优先费倍率——无需先添加地址即可保存，且绝不影响普通发送的经济费率。",
                    "केवल त्वरित भेजने के लिए समर्पित प्राथमिकता गुणक; सामान्य भेजने के शुल्क को नहीं बदलता।",
                    "Multiplicador exclusivo sobre la prioridad de red para Envío Relámpago; nunca altera el envío tradicional.",
                    "مضاعف حصري لرسوم أولوية الإرسال السريع؛ لا يغير رسوم الإرسال التقليدي أبداً.",
                    "Multiplicateur exclusif pour l’Envoi Éclair ; n’affecte jamais l’envoi classique.",
                    "লাইটনিং সেন্ডের নিজস্ব অগ্রাধিকার গুণক; সাধারণ প্রেরণের ফি কখনো বদলায় না।",
                    "Multiplicador exclusivo do Envio Relâmpago sobre a taxa de prioridade estimada da rede Solana. Nunca altera a taxa econômica do botão Enviar tradicional.",
                    "Pengali eksklusif Kirim Kilat di atas biaya prioritas Solana; tidak pernah mengubah kirim biasa.",
                    "صرف لائٹننگ سینڈ کے لیے مخصوص ترجیحی ملٹی پلائر؛ عام ارسال کی فیس تبدیل نہیں کرتا۔",
                ))
                LightningFeeSelectorAndBreakdown(
                    selectedMultiplier = currentMultiplier,
                    allBudgets = c.chain.lightningAllBudgets,
                    quotesLive = c.chain.lightningQuotesLive,
                    feeError = c.chain.lightningFeeError,
                    valuation = v,
                    enabled = !tampered && !c.busy,
                    selectorTagPrefix = "lightning-mult-",
                    groupTag = "lightning-multiplier-group",
                    onSelect = { m -> c.setLightningMultiplierInSettings(m) },
                )
            }
        }

        Group(
            tr("Trusted addresses", "可信收款地址", "विश्वसनीय पते", "Direcciones confiables", "العناوين الموثوقة", "Adresses de confiance", "বিশ্বস্ত ঠিকানাসমূহ", "Endereços confiáveis", "Alamat tepercaya", "قابلِ اعتماد ایڈریسز"),
            Help.LIGHTNING,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (cooldownMs > 0L) {
                    val remStr = LightningPolicy.formatRemaining(cooldownMs)
                    Notice(
                        tr(
                            "1-hour security cooldown active. Next trusted address available in $remStr.",
                            "1 小时安全冷却生效中，距离下次可添加还剩 $remStr。",
                            "1 घंटे का सुरक्षा अंतराल सक्रिय। अगला पंजीकरण $remStr में उपलब्ध।",
                            "Intervalo de seguridad de 1 hora activo. Nuevo registro en $remStr.",
                            "مهلة الأمان (ساعة واحدة) نشطة. الإضافة التالية خلال $remStr.",
                            "Délai de sécurité d’1 heure actif. Prochain ajout dans $remStr.",
                            "১ ঘণ্টার নিরাপত্তা বিরতি সক্রিয়। পরবর্তী যোগ $remStr পরে।",
                            "Intervalo de segurança de 1 hora ativo. Novo cadastro liberado em $remStr.",
                            "Jeda keamanan 1 jam aktif. Pendaftaran berikutnya dalam $remStr.",
                            "1 گھنٹے کا حفاظتی وقفہ فعال ہے۔ نیا اندراج $remStr میں ممکن ہوگا۔",
                        ),
                        Ic.CLOCK,
                        strong = true,
                    )
                } else {
                    Body(tr(
                        "Register only addresses you fully trust. Adding each address requires PIN + biometrics and a mandatory 1-hour dual-clock interval.",
                        "请仅添加您完全信任的地址。每次新增均需验证 PIN + 生物识别，并强制间隔 1 小时。",
                        "केवल अपने भरोसेमंद पते जोड़ें। प्रत्येक नए पते के लिए PIN + बायोमेट्रिक और 1 घंटे का अंतराल आवश्यक है।",
                        "Registra solo direcciones de tu confianza. Cada alta exige PIN + biometría e intervalo mínimo de 1 hora.",
                        "سجّل فقط العناوين الموثوقة. كل إضافة تتطلب PIN + بصمة وفاصل ساعة واحدة.",
                        "N’enregistrez que des adresses sûres. Chaque ajout exige PIN + biométrie et 1 h d’intervalle.",
                        "শুধু সম্পূর্ণ বিশ্বস্ত ঠিকানা যুক্ত করুন। প্রতিটিতে PIN + বায়োমেট্রিক ও ১ ঘণ্টা বিরতি আবশ্যক।",
                        "Cadastre apenas endereços de sua confiança. Cada novo cadastro exige PIN + biometria e intervalo mínimo de 1 hora.",
                        "Daftarkan hanya alamat tepercaya. Setiap pendaftaran memerlukan PIN + biometrik dan jeda 1 jam.",
                        "صرف قابلِ اعتماد ایڈریس درج کریں۔ ہر نئے اندراج کے لیے PIN + بائیومیٹرک اور 1 گھنٹہ وقفہ لازم ہے۔",
                    ))
                }
                Field(
                    label,
                    { label = it.take(LightningPolicy.MAX_LABEL) },
                    tr("Label (e.g. My cold wallet)", "标识名称（如：个人冷钱包）", "पहचान नाम (उदा.: मेरा वॉलेट)", "Identificación (ej.: Mi billetera)", "التسمية (مثال: محفظتي)", "Libellé (ex. Mon portefeuille)", "পরিচয় (যেমন: আমার ওয়ালেট)", "Identificação (ex.: Minha carteira pessoal)", "Label (mis.: Dompet pribadi)", "شناخت (مثلاً میرا ذاتی والیٹ)"),
                    tag = "lightning-label-input",
                )
                Field(
                    address,
                    { address = it.filterNot(Char::isWhitespace).take(64) },
                    tr("Solana address field", "输入 Solana 地址", "Solana पता दर्ज करें", "Campo para dirección Solana", "حقل عنوان Solana", "Adresse Solana", "Solana ঠিকানা লিখুন", "Campo para inserir endereço Solana", "Kolom alamat Solana", "Solana ایڈریس درج کریں"),
                    tag = "lightning-address-input",
                    mono = address.isNotEmpty(),
                    keyboard = KeyboardType.Ascii,
                )
                if (address.isNotBlank() && !validAddr) {
                    Text(tr("Invalid or incomplete Solana address.", "Solana 地址无效或不完整。", "अमान्य या अधूरा Solana पता।", "Dirección Solana inválida o incompleta.", "عنوان Solana غير صالح أو ناقص.", "Adresse Solana invalide ou incomplète.", "অবৈধ বা অসম্পূর্ণ Solana ঠিকানা।", "Endereço Solana inválido ou incompleto.", "Alamat Solana tidak valid atau belum lengkap.", "غلط یا نامکمل Solana ایڈریس۔"), color = C.down, fontSize = 12.sp)
                }
                ErrorText(c.error)
                if (c.busy) {
                    Busy(tr("Checking network and saving…", "正在检查网络并保存…", "नेटवर्क जाँच और सहेजना जारी…", "Verificando red y guardando…", "جارٍ فحص الشبكة والحفظ…", "Vérification et enregistrement…", "নেটওয়ার্ক যাচাই ও সংরক্ষণ হচ্ছে…", "Verificando rede e preparando autorização…", "Memeriksa jaringan dan menyimpan…", "نیٹ ورک چیک اور محفوظ کیا جا رہا ہے…"))
                } else {
                    Primary(
                        tr("+ Add address", "+ 添加地址", "+ पता जोड़ें", "+ Añadir dirección", "+ إضافة عنوان", "+ Ajouter une adresse", "+ ঠিকানা যোগ করুন", "+ Adicionar endereço", "+ Tambah alamat", "+ ایڈریس شامل کریں"),
                        enabled = canAdd,
                        icon = Ic.PLUS,
                        tag = "lightning-add-btn",
                    ) {
                        c.requestAddLightningAddress(address, label)
                    }
                }
            }
        }

        if (addresses.isNotEmpty()) {
            val countHdr = tr("Authorized recipients (${addresses.size})", "已授权收款方 (${addresses.size})", "अधिकृत प्राप्तकर्ता (${addresses.size})", "Destinatarios autorizados (${addresses.size})", "المستلمون المعتمدون (${addresses.size})", "Destinataires autorisés (${addresses.size})", "অনুমোদিত প্রাপক (${addresses.size})", "Destinatários autorizados (${addresses.size})", "Penerima resmi (${addresses.size})", "منظور شدہ وصول کنندگان (${addresses.size})")
            Group(countHdr) {
                addresses.forEachIndexed { idx, entry ->
                    if (idx > 0) Divider()
                    ListRow(
                        entry.label,
                        Ic.BOLT,
                        subtitle = shortAddress(entry.address),
                        tag = "lightning-trusted-${entry.address}",
                    ) {
                        sheets.show { TrustedAddressManageSheet(c, entry) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustedAddressManageSheet(c: AppController, entry: LightningPolicy.TrustedAddress) {
    val sheets = LocalSheets.current
    var label by remember(entry.address) { mutableStateOf(entry.label) }
    Text(entry.label, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Card(padding = 14.dp) {
        Label(tr("Solana address", "Solana 地址", "Solana पता", "Dirección Solana", "عنوان Solana", "Adresse Solana", "Solana ঠিকানা", "Endereço Solana", "Alamat Solana", "Solana ایڈریس"))
        Mono(groupedAddress(entry.address), C.text, 13, Modifier.fillMaxWidth())
    }
    Field(label, { label = it.take(LightningPolicy.MAX_LABEL) }, tr("New label", "新标识名称", "नया नाम", "Nueva identificación", "تسمية جديدة", "Nouveau libellé", "নতুন নাম", "Nova identificação", "Label baru", "نئی شناخت"), tag = "lightning-rename-input")
    Primary(
        tr("Save label", "保存名称", "नाम सहेजें", "Guardar identificación", "حفظ التسمية", "Enregistrer le libellé", "নাম সংরক্ষণ করুন", "Salvar identificação", "Simpan label", "شناخت محفوظ کریں"),
        enabled = label.trim().isNotEmpty() && label.trim() != entry.label,
        tag = "lightning-rename-save",
    ) {
        sheets.dismiss()
        c.requestRenameLightningAddress(entry.address, label)
    }
    Secondary(tr("Remove address", "移除地址", "पता हटाएँ", "Eliminar dirección", "إزالة العنوان", "Supprimer l’adresse", "ঠিকানা সরান", "Remover endereço", "Hapus alamat", "ایڈریس ہٹائیں"), icon = Ic.TRASH, tag = "lightning-remove-btn") {
        sheets.dismiss()
        c.requestRemoveLightningAddress(entry.address)
    }
}

// ======================================================================= Envio Relâmpago — Fast Transfer

@Composable
fun LightningSendScreen(c: AppController) {
    @Suppress("UNUSED_VARIABLE") val lv = c.chain.lightningVersion
    val pol = c.chain.lightningPolicy
    val tampered = pol.isTampered()
    val addresses = pol.trustedAddresses()
    val w = c.chain.wallet()
    val v = valuation(c)
    val avail = v.lamports
    val bioReady = c.lightningBiometricReady

    var selectedAddress by remember(addresses) {
        mutableStateOf(addresses.firstOrNull()?.address)
    }
    var amount by remember { mutableStateOf("") }
    var multiplier by remember(lv) { mutableStateOf(pol.multiplier()) }

    LaunchedEffect(selectedAddress, multiplier) {
        val dest = selectedAddress
        if (dest != null) {
            c.chain.refreshLightningEstimate(dest, multiplier)
        } else {
            c.chain.refreshLightningAllEstimates(null)
        }
    }

    val parsedLamports = com.lockwallet.app.UserAmount.solOrNull(amount)
    val pinOnlyLimit = LightningPolicy.PIN_ONLY_MAX_LAMPORTS
    val exceedsPinCap = !bioReady && parsedLamports != null && parsedLamports > pinOnlyLimit
    val decEx = if (I18n.lang.usesCommaDecimal) "0,25" else "0.25"
    val amountWarning = when {
        amount.isBlank() -> null
        com.lockwallet.app.UserAmount.ambiguous(amount) -> S.AMBIGUOUS_AMOUNT
        parsedLamports == null -> tr("Invalid amount (e.g. $decEx).", "金额无效（如 $decEx）。", "अमान्य राशि (उदा. $decEx)।", "Monto inválido (ej.: $decEx).", "مبلغ غير صالح (مثال: $decEx).", "Montant invalide (ex. $decEx).", "অবৈধ পরিমাণ (যেমন $decEx)।", "Valor inválido (ex.: $decEx).", "Jumlah tidak valid (mis. $decEx).", "غلط رقم (مثلاً $decEx)۔")
        exceedsPinCap -> tr("Without biometrics, limit per transfer is 0.5 SOL.", "未启用生物识别时单笔上限为 0.5 SOL。", "बिना बायोमेट्रिक सीमा 0.5 SOL है।", "Sin biometría, el límite por envío es 0,5 SOL.", "بدون بصمة الحد الأقصى 0.5 SOL لكل إرسال.", "Sans biométrie, limite de 0,5 SOL par envoi.", "বায়োমেট্রিক ছাড়া প্রতি প্রেরণের সীমা 0.5 SOL।", "Sem biometria, o limite por envio é 0,5 SOL.", "Tanpa biometrik, batas per kirim adalah 0,5 SOL.", "بائیومیٹرک کے بغیر فی منتقلی حد 0.5 SOL ہے۔")
        avail != null && parsedLamports > avail -> tr("Exceeds available balance.", "超过可用余额。", "उपलब्ध शेष से अधिक।", "Supera el saldo disponible.", "يتجاوز الرصيد المتاح.", "Dépasse le solde disponible.", "উপলব্ধ ব্যালেন্সের বেশি।", "Acima do saldo disponível.", "Melebihi saldo tersedia.", "دستیاب بیلنس سے زیادہ ہے۔")
        else -> null
    }
    val fiatHint = parsedLamports?.let { lam ->
        v.price?.let { pr -> formatFiat(Amounts.toDecimal(lam, 9).multiply(pr), v.fiat!!) }
    }
    val activeBudget = c.chain.lightningEstimatedBudget ?: c.chain.lightningAllBudgets[multiplier]?.takeIf { c.chain.lightningQuotesLive }
    val feeLamports = activeBudget?.totalFeeLamports

    val quickFractions: List<Pair<String, () -> Unit>> = if (avail != null && avail > 10_000L && !c.hideBalance) {
        val cap = if (bioReady) avail else minOf(avail, pinOnlyLimit)
        listOf(100_000_000L, 250_000_000L, 500_000_000L)
            .filter { it <= cap }
            .map { lam ->
                val txt = Fmt.sol(lam)
                "$txt SOL" to { amount = txt }
            }
    } else emptyList()

    val selectedEntry = addresses.firstOrNull { it.address == selectedAddress }
    val canConfirm = !tampered &&
        selectedEntry != null &&
        parsedLamports != null &&
        parsedLamports > 0L &&
        !exceedsPinCap &&
        feeLamports != null &&
        !c.busy

    Screen(
        tr("Lightning Send", "闪电发送", "त्वरित भेजें", "Envío Relámpago", "الإرسال السريع", "Envoi Éclair", "লাইটনিং সেন্ড", "Envio Relâmpago", "Kirim Kilat", "لائٹننگ سینڈ"),
        onBack = { c.chain.cancelLightning(); c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
        bottom = {
            if (addresses.isNotEmpty()) ErrorText(c.error ?: c.chain.lightningFeeError)
            else ErrorText(c.error)
            if (c.busy) {
                Busy(tr("Preparing and validating transfer…", "正在准备并验证转账…", "ट्रांसफ़र तैयार और सत्यापित हो रहा है…", "Preparando y validando transferencia…", "جارٍ تحضير المعاملة والتحقق منها…", "Préparation et validation du transfert…", "ট্রান্সফার প্রস্তুত ও যাচাই হচ্ছে…", "Preparando e validando transferência…", "Menyiapkan dan memvalidasi transfer…", "منتقلی تیار اور تصدیق ہو رہی ہے…"))
            } else if (addresses.isEmpty()) {
                Primary(
                    tr("Set up addresses", "设置地址", "पते सेट करें", "Configurar destinos", "إعداد العناوين", "Configurer les adresses", "ঠিকানা সেট করুন", "Configurar destinos", "Atur alamat", "ایڈریس ترتیب دیں"),
                    icon = Ic.SETTINGS,
                    tag = "lightning-go-settings",
                ) {
                    c.openLightningSettings()
                }
            } else {
                val confirmTxt = if (bioReady) {
                    tr("Confirm with biometrics", "通过生物识别确认发送", "बायोमेट्रिक से पुष्टि करें", "Confirmar con biometría", "تأكيد بالبصمة الحيوية", "Confirmer par biométrie", "বায়োমেট্রিকে নিশ্চিত করুন", "Confirmar com biometria", "Konfirmasi dengan biometrik", "بائیومیٹرک سے تصدیق کریں")
                } else {
                    tr("Confirm with PIN", "使用 PIN 确认", "PIN से पुष्टि करें", "Confirmar con PIN", "تأكيد برمز PIN", "Confirmer avec PIN", "PIN দিয়ে নিশ্চিত করুন", "Confirmar com PIN", "Konfirmasi dengan PIN", "PIN سے تصدیق کریں")
                }
                if (!bioReady) {
                    Text(
                        tr("Without biometrics: up to 0.5 SOL per transfer.", "未启用生物识别：每笔最多 0.5 SOL。", "बायोमेट्रिक के बिना: प्रति ट्रांसफ़र अधिकतम 0.5 SOL।", "Sin biometría: hasta 0,5 SOL por envío.", "بدون القياسات الحيوية: حتى 0.5 SOL لكل تحويل.", "Sans biométrie : jusqu’à 0,5 SOL par envoi.", "বায়োমেট্রিক ছাড়া: প্রতি ট্রান্সফারে সর্বোচ্চ 0.5 SOL।", "Sem biometria: até 0,5 SOL por envio.", "Tanpa biometrik: maks 0,5 SOL per transfer.", "بایومیٹرک کے بغیر: فی ٹرانسفر زیادہ سے زیادہ 0.5 SOL۔"),
                        color = C.dim,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("lightning-pin-limit"),
                    )
                }
                Primary(
                    confirmTxt,
                    enabled = canConfirm,
                    icon = if (bioReady) Ic.FINGER else Ic.LOCK,
                    tag = "lightning-send-confirm",
                ) {
                    selectedEntry?.let { entry ->
                        c.chain.sendLightningSol(entry.address, amount, multiplier)
                    }
                }
            }
        },
    ) {
        val availLine = when {
            c.hideBalance -> tr("•••• available", "•••• 可用", "•••• उपलब्ध", "•••• disponibles", "•••• متاح", "•••• disponibles", "•••• উপলব্ধ", "•••• disponíveis", "•••• tersedia", "•••• دستیاب")
            avail != null -> Compact.sol(avail, Compact.enabled) + " " + tr("available", "可用", "उपलब्ध", "disponibles", "متاح", "disponibles", "উপলব্ধ", "disponíveis", "tersedia", "دستیاب")
            c.chain.balance is Loadable.Failed -> tr("Balance unavailable (offline)", "余额不可用（离线）", "शेष अनुपलब्ध (ऑफ़लाइन)", "Saldo no disponible (sin conexión)", "الرصيد غير متاح (غير متصل)", "Solde indisponible (hors ligne)", "ব্যালেন্স অনুপলব্ধ (অফলাইন)", "Saldo indisponível (sem conexão)", "Saldo tidak tersedia (offline)", "بیلنس دستیاب نہیں (آف لائن)")
            else -> tr("Loading balance…", "正在加载余额…", "शेष लोड हो रहा है…", "Cargando saldo…", "جارٍ تحميل الرصيد…", "Chargement du solde…", "ব্যালেন্স লোড হচ্ছে…", "Carregando saldo…", "Memuat saldo…", "بیلنس لوڈ ہو رہا ہے…")
        }
        w?.let {
            FromCard(
                it.name,
                it.id,
                tr("Solana · Fast Lane", "Solana · 极速通道", "Solana · फ़ास्ट लेन", "Solana · Carga Rápida", "Solana · المسار الفوري", "Solana · Voie rapide", "Solana · দ্রুত প্রেরণ", "Solana · Carga Rápida", "Solana · Jalur Cepat", "Solana · تیز منتقلی"),
                availLine,
                subtitle = if (!c.hideBalance && v.liquidValue != null && v.fiat != null) formatFiat(v.liquidValue, v.fiat) else null,
            ) {
                Box(Modifier.size(42.dp).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Ic.BOLT, C.text, 22.dp)
                }
            }
        }

        if (tampered) {
            Notice(
                tr(
                    "Trusted addresses failed integrity verification. Reconfigure in Settings → Lightning Send.",
                    "可信地址未通过完整性验证，请前往“设置 → 闪电发送”重新配置。",
                    "विश्वसनीय पतों का सत्यापन विफल रहा। सेटिंग्स → त्वरित भेजें में जाएं।",
                    "Las direcciones confiables fallaron la verificación de integridad.",
                    "فشل التحقق من سلامة العناوين الموثوقة.",
                    "Échec de vérification des adresses de confiance.",
                    "বিশ্বস্ত ঠিকানার অখণ্ডতা যাচাই ব্যর্থ হয়েছে।",
                    "Os endereços confiáveis falharam na verificação de integridade. Reconfigure em Ajustes → Envio Relâmpago.",
                    "Alamat tepercaya gagal verifikasi integritas.",
                    "قابلِ اعتماد ایڈریسز کی تصدیق ناکام رہی۔",
                ),
                Ic.WARN,
                strong = true,
            )
            return@Screen
        }

        if (addresses.isEmpty()) {
            val emptyIn = rememberAppear()
            Card(Modifier.appear(emptyIn), padding = 20.dp) {
                Column(
                    Modifier.fillMaxWidth().testTag("lightning-empty"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(64.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) {
                        Icon(Ic.BOLT, size = 28.dp)
                    }
                    Text(tr("No trusted addresses yet", "尚未添加可信地址", "कोई विश्वसनीय पता नहीं", "Ninguna dirección confiable", "لا توجد عناوين موثوقة", "Aucune adresse de confiance", "কোনো বিশ্বস্ত ঠিকানা নেই", "Nenhum endereço confiável", "Belum ada alamat tepercaya", "کوئی قابلِ اعتماد ایڈریس نہیں"), color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Body(
                        tr(
                            "Lightning Send transfers SOL exclusively to recipients pre-authorized with PIN + biometrics. You can preview live priority tiers below before adding your first address.",
                            "闪电发送仅向预先通过 PIN + 生物识别授权的地址转账。您可在下方预览各档实时优先费。",
                            "त्वरित भेजें केवल पूर्व-स्वीकृत पतों पर SOL भेजता है। नीचे लाइव शुल्क स्तर देखे जा सकते हैं।",
                            "Envío Relámpago envía SOL exclusivamente a destinatarios preautorizados con PIN y biometría.",
                            "يرسل الإرسال السريع عملة SOL حصرياً للمستلمين المعتمدين مسبقاً برمز PIN والبصمة.",
                            "L’Envoi Éclair transfère exclusivement vers des destinataires pré-autorisés.",
                            "লাইটনিং সেন্ড কেবল পূর্ব-অনুমোদিত ঠিকানায় SOL পাঠায়।",
                            "O Envio Relâmpago envia SOL exclusivamente para destinatários previamente cadastrados e autorizados com PIN e biometria.",
                            "Kirim Kilat mengirim SOL khusus ke penerima yang telah diotorisasi dengan PIN dan biometrik.",
                            "لائٹننگ سینڈ صرف پہلے سے منظور شدہ ایڈریسز پر SOL بھیجتا ہے۔",
                        ),
                        align = TextAlign.Center,
                    )
                }
            }
            Group(tr("Lightning priority preview", "闪电优先费预览", "त्वरित प्राथमिकता पूर्वावलोकन", "Vista previa de prioridad", "معاينة رسوم الأولوية", "Aperçu priorité Éclair", "অগ্রাধিকার ফি প্রিভিউ", "Prioridade Relâmpago", "Pratinjau prioritas Kilat", "ترجیحی فیس پیش منظر")) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LightningFeeSelectorAndBreakdown(
                        selectedMultiplier = multiplier,
                        allBudgets = c.chain.lightningAllBudgets,
                        quotesLive = c.chain.lightningQuotesLive,
                        feeError = c.chain.lightningFeeError,
                        valuation = v,
                        selectorTagPrefix = "lightning-send-mult-",
                        onSelect = { m -> multiplier = m; c.error = null },
                    )
                }
            }
            return@Screen
        }

        if (!bioReady) {
            Notice(
                tr(
                    "No-biometrics mode: every transfer requires PIN confirmation and is capped at 0.5 SOL.",
                    "无生物识别模式：每笔转账均需输入 PIN 确认，且单笔上限为 0.5 SOL。",
                    "बिना बायोमेट्रिक मोड: प्रत्येक ट्रांसफ़र पर PIN आवश्यक है और सीमा 0.5 SOL है।",
                    "Modo sin biometría: cada transferencia exige PIN y tiene límite máximo de 0,5 SOL.",
                    "وضع بدون بصمة: كل تحويل يتطلب رمز PIN بحد أقصى 0.5 SOL.",
                    "Mode sans biométrie : chaque envoi demande le PIN et est plafonné à 0,5 SOL.",
                    "বায়োমেট্রিক-বিহীন মোড: প্রতি ট্রান্সফারে PIN আবশ্যক এবং সীমা 0.5 SOL।",
                    "Modo sem biometria: cada transferência exige confirmação do PIN e tem limite máximo de 0,5 SOL.",
                    "Mode tanpa biometrik: setiap transfer meminta PIN dan dibatasi maks 0,5 SOL.",
                    "بغیر بائیومیٹرک موڈ: ہر منتقلی پر PIN لازم ہے اور حد 0.5 SOL ہے۔",
                ),
                Ic.LOCK,
                strong = true,
            )
        }

        Group(tr("Trusted recipient", "可信收款方", "विश्वसनीय प्राप्तकर्ता", "Destinatario confiable", "المستلم الموثوق", "Destinataire de confiance", "বিশ্বস্ত প্রাপক", "Destinatário confiável", "Penerima tepercaya", "قابلِ اعتماد وصول کنندہ")) {
            addresses.forEachIndexed { idx, entry ->
                if (idx > 0) Divider()
                val sel = entry.address == selectedAddress
                val rowBg by animateColorAsState(if (sel) C.glassStrong else Color.Transparent, Motion.fadeIn(Motion.SHORT), label = "dest-bg")
                val bubble by animateColorAsState(if (sel) C.text else C.glass, Motion.fadeIn(Motion.SHORT), label = "dest-bubble")
                val appear = rememberAppear(Unit, Motion.stagger(idx))
                Row(
                    Modifier.fillMaxWidth()
                        .appear(appear, rise = 6.dp)
                        .background(rowBg)
                        .pressable(haptic = Haptic.TICK, pressScale = 0.985f) { selectedAddress = entry.address; c.error = null }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("lightning-dest-${entry.address}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(bubble),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Glyph swap pops in place; one icon node at rest.
                        val pop = rememberAppear(sel)
                        Box(Modifier.appear(pop, rise = 0.dp, scaleFrom = 0.6f)) { Icon(if (sel) Ic.CHECK else Ic.PERSON, if (sel) C.bg else C.text, 18.dp) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.label, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Mono(shortAddress(entry.address), C.dim, 12)
                    }
                }
            }
        }

        // Full 44-character destination verification card prior to biometric prompt (LW-RT-01 / §4.2).
        selectedEntry?.let { entry ->
            val shown = rememberAppear(entry.address)
            Card(Modifier.appear(shown, rise = 8.dp).testTag("lightning-verify-card"), padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Ic.SHIELD, C.text, 18.dp)
                    Label(tr("Verified destination · ${entry.label}", "核验目标地址 · ${entry.label}", "सत्यापित पता · ${entry.label}", "Destino verificado · ${entry.label}", "الوجهة الموثقة · ${entry.label}", "Destination vérifiée · ${entry.label}", "যাচাইকৃত গন্তব্য · ${entry.label}", "Destino verificado · ${entry.label}", "Tujuan terverifikasi · ${entry.label}", "تصدیق شدہ منزل · ${entry.label}"))
                }
                GroupedAddressLines(entry.address)
            }
        }

        AmountEntry(
            value = amount,
            onChange = { amount = it; if (c.error != null) c.error = null },
            unit = "SOL",
            tag = "lightning-amount",
            fiatHint = fiatHint,
            warning = amountWarning,
            quickActions = quickFractions,
            onMax = null,
        )

        Group(tr("Lightning priority", "闪电优先倍率", "त्वरित प्राथमिकता", "Prioridad Relámpago", "أولوية الإرسال السريع", "Priorité Éclair", "লাইটনিং অগ্রাধিকার", "Prioridade Relâmpago", "Prioritas Kilat", "لائٹننگ ترجیح")) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LightningFeeSelectorAndBreakdown(
                    selectedMultiplier = multiplier,
                    allBudgets = c.chain.lightningAllBudgets,
                    quotesLive = c.chain.lightningQuotesLive,
                    feeError = c.chain.lightningFeeError,
                    valuation = v,
                    selectorTagPrefix = "lightning-send-mult-",
                    amountLamports = parsedLamports,
                    onSelect = { m -> multiplier = m; c.error = null },
                )
                DetailLine(
                    tr("Authentication", "身份验证", "प्रमाणीकरण", "Autenticación", "المصادقة", "Authentification", "প্রমাণীকরণ", "Autenticação", "Autentikasi", "تصدیق"),
                    if (bioReady) tr("Biometrics", "生物识别", "बायोमेट्रिक्स", "Biometría", "البصمة الحيوية", "Biométrie", "বায়োমেট্রিক", "Biometria", "Biometrik", "بائیومیٹرک")
                    else tr("PIN (max 0.5 SOL)", "PIN（上限 0.5 SOL）", "PIN (अधिकतम 0.5 SOL)", "PIN (máx. 0,5 SOL)", "رمز PIN (الحد 0.5 SOL)", "PIN (max 0,5 SOL)", "PIN (সর্বোচ্চ 0.5 SOL)", "PIN (máx. 0,5 SOL)", "PIN (maks 0,5 SOL)", "PIN (حد 0.5 SOL)"),
                )
                Text(
                    tr(
                        "Higher priority increases the Compute Budget unit price without guaranteeing instant inclusion.",
                        "更高倍率会提高每计算单元出价（Compute Budget），但不保证瞬间确认。",
                        "उच्च प्राथमिकता कम्प्यूट बजट दर बढ़ाती है, पर तत्काल पुष्टि की गारंटी नहीं देती।",
                        "Mayor prioridad aumenta el precio por unidad computacional sin garantizar confirmación instantánea.",
                        "الأولوية الأعلى ترفع سعر وحدة الحوسبة دون ضمان تأكيد فوري.",
                        "Une priorité supérieure augmente le prix par unité de calcul sans garantir une inclusion instantanée.",
                        "উচ্চ অগ্রাধিকার কমপিউট বাজেট হার বাড়ায়, তবে তাৎক্ষণিক নিশ্চিতকরণের গ্যারান্টি দেয় না।",
                        "Prioridade maior aumenta o preço por unidade computacional (Compute Budget), sem garantir confirmação instantânea.",
                        "Prioritas lebih tinggi menaikkan harga unit komputasi tanpa menjamin konfirmasi instan.",
                        "زیادہ ترجیح کمپیوٹ بجٹ یونٹ قیمت بڑھاتی ہے، فوری تصدیق کی ضمانت نہیں دیتی۔",
                    ),
                    color = C.dim,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}
