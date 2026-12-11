package com.lockwallet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.core.solana.tx.FeeMath
import com.lockwallet.data.rpc.FeePreference
import com.lockwallet.data.rpc.FeeTier

internal fun feeTierLabel(t: FeeTier): String = when (t) {
    FeeTier.MINIMUM -> tr("Minimum", "最低", "न्यूनतम", "Mínima", "الأدنى", "Minimum", "সর্বনিম্ন", "Mínima", "Minimum", "کم سے کم")
    FeeTier.STANDARD -> tr("Standard", "标准", "सामान्य", "Estándar", "عادي", "Standard", "সাধারণ", "Padrão", "Standar", "معیاری")
    FeeTier.FAST -> tr("Fast", "快速", "तेज़", "Rápida", "سريع", "Rapide", "দ্রুত", "Rápida", "Cepat", "تیز")
}

/** "5.000 lamports" with locale grouping. */
internal fun feeLamports(lamports: Long): String =
    java.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag(I18n.lang.tag)).format(lamports) + " lamports"

/** "5.000 lamports · 0,000005 SOL". */
internal fun feeLamportsLine(lamports: Long): String = "${feeLamports(lamports)} · ${Fmt.sol(lamports)} SOL"

/**
 * Network fee control for traditional transactions: Minimum (protocol base fee only), Standard and Fast (live
 * prioritization fees), plus an optional ceiling on the total fee. The estimate shown is the exact fee of a SOL
 * transfer at the current quote; every transaction is refused before signing if its bytes would cost more than
 * the ceiling.
 */
@Composable
fun FeeSelector(c: AppController, to: String) {
    @Suppress("UNUSED_VARIABLE") val fv = c.chain.feeVersion
    val pref = c.chain.feePreference()
    var capText by remember(fv) { mutableStateOf(pref.maxTotalLamports?.toString() ?: "") }
    val dest = to.trim().takeIf { it.length >= 32 }
    LaunchedEffect(dest, fv) { c.chain.refreshSendFeeBudgets(dest) }
    val budgets = c.chain.sendFeeBudgets
    // Same card anatomy as the amount and recipient cards above it: label inside, 24 dp corners, 16 dp padding.
    Column(
        Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).padding(16.dp).testTag("fee-selector"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
            Label(tr("Network fee", "网络费", "नेटवर्क शुल्क", "Comisión de red", "رسوم الشبكة", "Frais réseau", "নেটওয়ার্ক ফি", "Taxa de rede", "Biaya jaringan", "نیٹ ورک فیس"))
            Segmented(
                options = FeeTier.entries.map { feeTierLabel(it) },
                selected = FeeTier.entries.indexOf(pref.tier),
                segTags = FeeTier.entries.map { "fee-tier-${it.name.lowercase()}" },
                tagPrefix = "",
                enabled = !c.busy,
                onSelect = { i -> c.chain.setFeePreference(pref.copy(tier = FeeTier.entries[i])) },
            )
            val total = budgets[pref.tier]?.totalFeeLamports
                ?: if (pref.tier == FeeTier.MINIMUM) FeeMath.LAMPORTS_PER_SIGNATURE else null
            // Stacked (label, lamports, SOL) so the exact figure never shares a row with the label and is never cut.
            Column(Modifier.fillMaxWidth().testTag("fee-estimate"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Label(tr("Estimated fee", "预估网络费", "अनुमानित शुल्क", "Comisión estimada", "الرسوم المقدرة", "Frais estimés", "আনুমানিক ফি", "Taxa estimada", "Perkiraan biaya", "متوقع فیس"))
                Text(total?.let { feeLamports(it) } ?: "—", color = C.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                if (total != null) Text("${Fmt.sol(total)} SOL", color = C.dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
            Field(
                capText,
                { t ->
                    capText = t.filter { it.isDigit() }.take(9)
                    val cap = FeePreference.parseCap(capText)
                    if (capText.isEmpty()) c.chain.setFeePreference(pref.copy(maxTotalLamports = null))
                    else if (cap != null) c.chain.setFeePreference(pref.copy(maxTotalLamports = cap))
                },
                tr("Fee limit · lamports", "费用上限 · lamports", "शुल्क सीमा · lamports", "Límite · lamports", "حد الرسوم · lamports", "Plafond · lamports", "ফি সীমা · lamports", "Limite de taxa · lamports", "Batas biaya · lamports", "فیس حد · lamports"),
                tag = "fee-cap",
                keyboard = KeyboardType.Number,
            )
            if (capText.isNotEmpty() && FeePreference.parseCap(capText) == null) {
                Text(
                    tr(
                        "Between ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} and ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "范围：${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} 至 ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}。",
                        "${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} से ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)} के बीच।",
                        "Entre ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} y ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "بين ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} و${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "Entre ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} et ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} থেকে ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}।",
                        "Entre ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} e ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "Antara ${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} dan ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)}.",
                        "${feeLamports(FeePreference.MIN_TOTAL_LAMPORTS)} سے ${feeLamports(FeePreference.MAX_TOTAL_LAMPORTS)} تک۔",
                    ),
                    color = C.dim, fontSize = 12.sp, lineHeight = 17.sp,
                )
            }
    }
}
