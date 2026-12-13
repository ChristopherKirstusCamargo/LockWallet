package com.lockwallet.app.ui

import com.lockwallet.app.ui.foundation.appear
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.Screen
import com.lockwallet.app.ui.foundation.FlatGroup
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.app.ui.foundation.RowHairline
import com.lockwallet.custody.local.CheckStatus

// ======================================================================= security center (R4 redesign)

/**
 * Security Center: a status hero (verdict, counts, one segment per check), the vault notices, then the checks split
 * into "needs attention" / "in order" / "information" groups. Severity is carried by the glyph and the words; the
 * only colour is the risk segment. Same checks and the same counting as before (legacy-KDF wallets count as a risk).
 */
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
    val oks = checks.count { it.status == CheckStatus.OK }
    val summaryText = when {
        risks > 0 -> scRiskCount(risks)
        warns > 0 -> scWarnCount(warns)
        else -> tr("All clear", "一切正常", "सब सुरक्षित", "Todo en orden", "كل شيء سليم", "Tout est conforme", "সব ঠিক আছে", "Tudo certo", "Semua aman", "سب درست ہے")
    }
    val lead = tr(
        "$oks of ${checks.size} checks in order",
        "${checks.size} 项检查中 $oks 项正常",
        "${checks.size} में से $oks जाँच ठीक",
        "$oks de ${checks.size} comprobaciones en orden",
        "$oks من ${checks.size} فحوصات سليمة",
        "$oks contrôles sur ${checks.size} conformes",
        "${checks.size}টির মধ্যে ${oks}টি যাচাই ঠিক",
        "$oks de ${checks.size} verificações em ordem",
        "$oks dari ${checks.size} pemeriksaan aman",
        "${checks.size} میں سے $oks جانچ درست",
    )
    Screen(S.SC_TITLE, onBack = { c.go(if (c.locked) Screen.Lock else Screen.Home) }, help = Help.SECURITY_CENTER) {
        StatusHero(risks > 0, warns > 0, summaryText, lead, checks.map { it.status })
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
            Notice(tr("Could not verify PIN protection right now. Try again after your next unlock.", "目前无法核验 PIN 保护，请在下次解锁后重试。", "अभी PIN सुरक्षा की जाँच नहीं हो सकी। अगली बार अनलॉक करने के बाद फिर कोशिश करें।", "No se pudo verificar la protección del PIN. Inténtalo de nuevo después del próximo desbloqueo.", "تعذر التحقق من حماية رمز PIN الآن. حاول مرة أخرى بعد إلغاء القفل في المرة المقبلة.", "Impossible de vérifier la protection par code PIN pour le moment. Réessayez après le prochain déverrouillage.", "এখন PIN সুরক্ষা যাচাই করা যায়নি। পরের বার আনলক করার পর আবার চেষ্টা করুন।", "Não foi possível verificar a proteção por PIN agora. Tente novamente após o próximo desbloqueio.", "Proteksi PIN belum dapat diperiksa. Coba lagi setelah membuka kunci berikutnya.", "ابھی PIN کے تحفظ کی تصدیق نہیں ہو سکی۔ اگلی بار ان لاک کرنے کے بعد دوبارہ کوشش کریں۔"), Ic.WARN, strong = true)
        }
        c.migrationWarning?.let { Notice(it, Ic.WARN, strong = true) }
        if (legacyKek) {
            Notice(
                tr(
                    "This vault uses an older master key that does not require strong biometrics for each use. Before reinstalling, make sure you have your recovery phrase or a restorable Recovery Package. Then reinstall and restore to enable current protection.",
                    "此保险库使用旧版主密钥，每次使用时不强制验证强生物识别。重新安装前，请确认你拥有恢复助记词或可用的恢复包。然后重新安装应用并恢复钱包以启用当前保护。",
                    "इस पुराने वॉल्ट की मुख्य कुंजी के हर उपयोग पर मज़बूत बायोमेट्रिक सत्यापन अनिवार्य नहीं है। ऐप दोबारा इंस्टॉल करने से पहले अपना रिकवरी वाक्यांश या उपयोग योग्य रिकवरी पैकेज सुनिश्चित करें। फिर वर्तमान सुरक्षा के लिए ऐप इंस्टॉल करके वॉलेट बहाल करें।",
                    "Esta bóveda usa una clave maestra anterior que no exige biometría fuerte en cada uso. Antes de reinstalar, asegúrate de tener tu frase o un paquete de recuperación utilizable. Reinstala la app y restaura la billetera para activar la protección actual.",
                    "تستخدم هذه الخزنة مفتاحًا رئيسيًا قديمًا لا يفرض مصادقة بيومترية قوية عند كل استخدام. قبل إعادة التثبيت، تأكد من وجود عبارة الاسترداد أو حزمة استرداد صالحة. ثم أعد التثبيت واستعد المحفظة لتفعيل الحماية الحالية.",
                    "Ce coffre utilise une ancienne clé principale qui n’exige pas de biométrie forte à chaque utilisation. Avant de réinstaller l’application, vérifiez que vous disposez de votre phrase ou d’un paquet de récupération utilisable. Réinstallez l’application et restaurez le portefeuille pour activer la protection actuelle.",
                    "এই ভল্টের পুরোনো মূল চাবি প্রতিবার ব্যবহারে শক্তিশালী বায়োমেট্রিক যাচাই চায় না। অ্যাপ আবার ইনস্টল করার আগে নিশ্চিত করুন যে আপনার কাছে পুনরুদ্ধার বাক্যাংশ বা ব্যবহারযোগ্য পুনরুদ্ধার প্যাকেজ আছে। তারপর অ্যাপ ইনস্টল করে ওয়ালেট পুনরুদ্ধার করুন।",
                    "Este cofre usa uma chave principal antiga que não exige biometria forte a cada uso. Antes de reinstalar, confirme que você tem a frase de recuperação ou um pacote de recuperação restaurável. Depois, reinstale o app e restaure a carteira para ativar a proteção atual.",
                    "Brankas ini menggunakan kunci utama lama yang tidak mewajibkan biometrik kuat setiap kali digunakan. Sebelum memasang ulang, pastikan Anda memiliki frasa pemulihan atau paket pemulihan yang dapat digunakan. Kemudian pasang ulang aplikasi dan pulihkan dompet untuk mengaktifkan perlindungan saat ini.",
                    "اس والٹ کی پرانی مرکزی کلید ہر استعمال پر مضبوط بائیومیٹرک تصدیق لازم نہیں کرتی۔ ایپ دوبارہ انسٹال کرنے سے پہلے یقینی بنائیں کہ آپ کے پاس بازیابی کے الفاظ یا قابل استعمال بازیابی پیکیج موجود ہے۔ موجودہ تحفظ کے لیے ایپ دوبارہ انسٹال کریں اور والٹ بحال کریں۔",
                ),
                Ic.WARN, strong = true,
            )
        }
        val attention = checks.filter { it.status == CheckStatus.RISK || it.status == CheckStatus.WARN }
            .sortedBy { if (it.status == CheckStatus.RISK) 0 else 1 }
        val ok = checks.filter { it.status == CheckStatus.OK }
        val info = checks.filter { it.status == CheckStatus.INFO || it.status == CheckStatus.UNAVAILABLE }
        CheckGroup(tr("Needs attention", "需要注意", "ध्यान दें", "Requiere atención", "يحتاج إلى انتباه", "À surveiller", "মনোযোগ দরকার", "Precisa de atenção", "Perlu perhatian", "توجہ درکار"), attention)
        CheckGroup(tr("In order", "正常", "ठीक है", "En orden", "سليم", "Conforme", "ঠিক আছে", "Em ordem", "Aman", "درست"), ok)
        CheckGroup(tr("Information", "信息", "जानकारी", "Información", "معلومات", "Informations", "তথ্য", "Informações", "Informasi", "معلومات"), info)
    }
}

private fun scRiskCount(n: Int) = if (n == 1)
    tr("1 risk item", "1 项风险", "1 जोखिम बिंदु", "1 punto de riesgo", "نقطة خطر واحدة", "1 point de risque", "১টি ঝুঁকির বিষয়", "1 ponto de risco", "1 poin risiko", "1 خطرے کا نکتہ")
else tr("$n risk items", "$n 项风险", "$n जोखिम बिंदु", "$n puntos de riesgo", "$n نقاط خطر", "$n points de risque", "${n}টি ঝুঁকির বিষয়", "$n pontos de risco", "$n poin risiko", "$n خطرے کے نکات")

private fun scWarnCount(n: Int) = if (n == 1)
    tr("1 item needs attention", "1 项需要注意", "1 बिंदु पर ध्यान दें", "1 punto requiere atención", "نقطة واحدة تحتاج انتباهاً", "1 point à surveiller", "১টি বিষয়ে মনোযোগ দরকার", "1 ponto de atenção", "1 poin perlu perhatian", "1 نکتہ توجہ طلب")
else tr("$n items need attention", "$n 项需要注意", "$n बिंदुओं पर ध्यान दें", "$n puntos requieren atención", "$n نقاط تحتاج انتباهاً", "$n points à surveiller", "${n}টি বিষয়ে মনোযোগ দরকার", "$n pontos de atenção", "$n poin perlu perhatian", "$n نکات توجہ طلب")

/** Verdict block: glyph disc (ink when all clear), bold verdict, dim count line, and one segment per check. */
@Composable
private fun StatusHero(risk: Boolean, warn: Boolean, verdict: String, lead: String, statuses: List<CheckStatus>) {
    val intro = remember { Animatable(if (Motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) { intro.animateTo(1f, LwMotion.settle()) }
    Column(Modifier.fillMaxWidth().surface().padding(20.dp).testTag("sc-hero"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val clear = !risk && !warn
        Box(
            Modifier.size(56.dp).graphicsLayer { val s = 0.9f + 0.1f * intro.value; scaleX = s; scaleY = s }
                .clip(CircleShape).background(if (clear) C.text else C.surfaceHi)
                .then(if (clear) Modifier else Modifier.border(1.dp, C.text.copy(alpha = 0.35f), CircleShape)),
            contentAlignment = Alignment.Center,
        ) { Icon(if (risk) Ic.WARN else Ic.SHIELD, if (clear) C.bg else C.text, 28.dp) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WordSafeText(verdict, TextStyle(color = C.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 29.sp, letterSpacing = (-0.3).sp),
                Modifier.semantics { heading() })
            Text(lead, color = C.dim, fontSize = 14.sp, lineHeight = 19.sp)
        }
        if (statuses.isNotEmpty()) Row(Modifier.fillMaxWidth().height(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            statuses.sortedBy { when (it) { CheckStatus.RISK -> 0; CheckStatus.WARN -> 1; CheckStatus.OK -> 2; else -> 3 } }.forEachIndexed { i, s ->
                val color = when (s) {
                    CheckStatus.OK -> C.text
                    CheckStatus.WARN -> C.dim
                    CheckStatus.RISK -> C.down
                    else -> C.surfaceHi
                }
                // Segments light up in sequence as the hero settles (all at once under reduced motion).
                val n = statuses.size
                Box(Modifier.weight(1f).height(4.dp).graphicsLayer { alpha = (intro.value * (n + 2) - i).coerceIn(0f, 1f) }.clip(CircleShape).background(color))
            }
        }
    }
}

@Composable
private fun CheckGroup(title: String, items: List<com.lockwallet.custody.local.SecurityCheck>) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(title, modifier = Modifier.padding(start = 4.dp))
        FlatGroup {
            items.forEachIndexed { i, ch ->
                if (i > 0) RowHairline(64.dp)
                val rowIn = com.lockwallet.app.ui.foundation.rememberAppear(Unit, Motion.stagger(i, 30L))
                Box(Modifier.appear(rowIn, rise = 6.dp)) { CheckRow(S.checkTitle(ch.id), S.checkDetail(ch.id, ch.status, ch.value), ch.status) }
            }
        }
    }
}

/** One check: status glyph bubble (risk = inverted ink), title, dim detail. Never a chevron: rows are read-only. */
@Composable
private fun CheckRow(title: String, detail: String, status: CheckStatus) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.Top) {
        val ink = status == CheckStatus.RISK
        Box(Modifier.size(32.dp).clip(CircleShape).background(if (ink) C.text else C.surfaceHi), contentAlignment = Alignment.Center) {
            Icon(statusIcon(status), if (ink) C.bg else if (status == CheckStatus.OK) C.text else C.dim.takeIf { status != CheckStatus.WARN } ?: C.text, 16.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WordSafeText(title, TextStyle(color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp))
            Text(detail, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}
