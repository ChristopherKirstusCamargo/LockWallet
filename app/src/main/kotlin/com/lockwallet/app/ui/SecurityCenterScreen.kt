package com.lockwallet.app.ui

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
import com.lockwallet.app.AuthPurpose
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
            // H-01: explicit, consent-gated migration to a per-use biometric KEK. Offered only when the
            // vault can migrate right now (all envelopes v2, no upgrade pending) and this device has
            // enrolled strong biometrics; otherwise the backup/reinstall path above is the only option.
            if (c.kekMigrationAvailable && c.bioCapable) {
                Primary(S.KEK_MIGRATE_CTA) { c.go(Screen.Authorize(AuthPurpose.MigrateKek)) }
            }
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
    val intro = remember { Animatable(if (Motion.enabled) 0f else 1f) }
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
            statuses.sortedBy { when (it) { CheckStatus.RISK -> 0; CheckStatus.WARN -> 1; CheckStatus.OK -> 2; else -> 3 } }.forEach { s ->
                val color = when (s) {
                    CheckStatus.OK -> C.text
                    CheckStatus.WARN -> C.dim
                    CheckStatus.RISK -> C.down
                    else -> C.surfaceHi
                }
                Box(Modifier.weight(1f).height(4.dp).graphicsLayer { alpha = intro.value }.clip(CircleShape).background(color))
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
                CheckRow(S.checkTitle(ch.id), S.checkDetail(ch.id, ch.status, ch.value), ch.status)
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
            WordSafeText(title, TextStyle(color = C.text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp))
            Text(detail, color = C.dim, fontSize = 13.5.sp, lineHeight = 18.sp)
        }
    }
}
