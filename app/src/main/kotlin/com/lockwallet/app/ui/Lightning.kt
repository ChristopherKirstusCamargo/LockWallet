package com.lockwallet.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import com.lockwallet.app.ui.foundation.appear
import com.lockwallet.app.ui.foundation.rememberAppear
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

// ======================================================================= Shared speed + fee card

/**
 * Fee line under the speed selector: one value, shown only from a live quote. Offline shows a dash (sending
 * still requires a live quote and reports it at the bottom of the screen); while loading, an ellipsis.
 */
internal fun lightningFeeText(feeLamports: Long?, quotesLive: Boolean, offline: Boolean, fiat: String?): String = when {
    feeLamports != null && quotesLive -> "${Fmt.sol(feeLamports)} SOL" + (fiat?.let { " · $it" } ?: "")
    offline -> "—"
    else -> "…"
}

/** One compact card: Speed (2x–5x) and the single network-fee line for the chosen speed. */
@Composable
private fun LightningSpeedCard(
    selected: LightningMultiplier,
    feeLamports: Long?,
    quotesLive: Boolean,
    offline: Boolean,
    valuation: Valuation,
    enabled: Boolean,
    selectorTagPrefix: String,
    groupTag: String? = null,
    onSelect: (LightningMultiplier) -> Unit,
) {
    val fiat = feeLamports?.let { fee ->
        valuation.price?.let { pr -> valuation.fiat?.let { fi -> formatFiat(Amounts.toDecimal(fee, 9).multiply(pr), fi) } }
    }
    Column(
        Modifier.fillMaxWidth().surface(LwShape.lg).animateContentSize(Motion.smooth()).padding(16.dp).testTag("lightning-fee-breakdown"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label(LN.SPEED)
        Segmented(
            options = LightningMultiplier.entries.map { it.label },
            selected = LightningMultiplier.entries.indexOf(selected).coerceAtLeast(0),
            modifier = Modifier.then(if (groupTag != null) Modifier.testTag(groupTag) else Modifier),
            segTags = LightningMultiplier.entries.map { "$selectorTagPrefix${it.label}" },
            enabled = enabled,
            tagPrefix = "",
            onSelect = { i -> val m = LightningMultiplier.entries[i]; if (m != selected) onSelect(m) },
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(SS.NETWORK_FEE, color = C.dim, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            NumberText(lightningFeeText(feeLamports, quotesLive, offline, fiat), C.text, 14.sp, FontWeight.SemiBold,
                Modifier.testTag("lightning-fee-value"), align = TextAlign.End)
        }
    }
}

// ======================================================================= Lightning Send — Settings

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
    val openScanner = rememberQrScanSheet(c) { address = it.filterNot(Char::isWhitespace).take(64); if (c.error != null) c.error = null }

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
        LN.TITLE,
        onBack = { c.error = null; c.tab = Tab.SETTINGS; c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
    ) {
        if (tampered) Notice(LN.TAMPERED, Ic.WARN, strong = true)

        LightningSpeedCard(
            selected = currentMultiplier,
            feeLamports = c.chain.lightningAllBudgets[currentMultiplier]?.totalFeeLamports,
            quotesLive = c.chain.lightningQuotesLive,
            offline = c.chain.lightningFeeError != null,
            valuation = v,
            enabled = !tampered && !c.busy,
            selectorTagPrefix = "lightning-mult-",
            groupTag = "lightning-multiplier-group",
            onSelect = { m -> c.setLightningMultiplierInSettings(m) },
        )

        if (addresses.isNotEmpty()) {
            Group(LN.TRUSTED) {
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

        Group(if (addresses.isEmpty()) LN.TRUSTED else LN.NEW_ADDRESS) {
            Column(Modifier.padding(16.dp).animateContentSize(Motion.smooth()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(
                    label,
                    { label = it.take(LightningPolicy.MAX_LABEL) },
                    LN.LABEL_HINT,
                    tag = "lightning-label-input",
                )
                Field(
                    address,
                    { address = it.filterNot(Char::isWhitespace).take(64) },
                    OS.SOLANA_ADDRESS,
                    tag = "lightning-address-input",
                    mono = address.isNotEmpty(),
                    keyboard = KeyboardType.Ascii,
                    trailing = {
                        Row(Modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (address.isNotEmpty()) {
                                Box(Modifier.size(30.dp).surface(CircleShape, hi = true).pressable(haptic = Haptic.TICK) { address = "" }, contentAlignment = Alignment.Center) {
                                    Icon(Ic.CLOSE, C.dim, 14.dp)
                                }
                            }
                            Box(Modifier.size(34.dp).surface(CircleShape, hi = true).pressable { c.requestCamera(openScanner) }.testTag("lightning-scan-qr"), contentAlignment = Alignment.Center) {
                                Icon(Ic.SCAN, size = 18.dp)
                            }
                        }
                    },
                )
                if (address.isNotBlank() && !validAddr) {
                    Text(LN.BAD_ADDRESS, color = C.down, fontSize = 12.sp)
                }
                if (cooldownMs > 0L) {
                    LightningCue(Ic.CLOCK, LN.nextIn(LightningPolicy.formatRemaining(cooldownMs)), "lightning-cooldown")
                } else {
                    LightningCue(Ic.SHIELD, LN.ADD_RULE, "lightning-add-rule")
                }
                ErrorText(c.error)
                if (c.busy) {
                    Busy(LN.SAVING)
                } else {
                    Primary(LN.ADD, enabled = canAdd, icon = Ic.PLUS, tag = "lightning-add-btn") {
                        c.requestAddLightningAddress(address, label)
                    }
                }
            }
        }
    }
}

/** Small glass cue: one icon and one short line. */
@Composable
private fun LightningCue(icon: Ic, text: String, tag: String) =
    Row(
        Modifier.clip(CircleShape).background(C.glass).border(1.dp, C.glassBorder, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, C.dim, 14.dp)
        Text(text, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }

@Composable
private fun TrustedAddressManageSheet(c: AppController, entry: LightningPolicy.TrustedAddress) {
    val sheets = LocalSheets.current
    var label by remember(entry.address) { mutableStateOf(entry.label) }
    Text(entry.label, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Card(padding = 14.dp) {
        Label(OS.SOLANA_ADDRESS)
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

// ======================================================================= Lightning Send — Fast Transfer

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
        avail != null && parsedLamports > avail -> SS.OVER_BALANCE
        else -> null
    }
    val fiatHint = parsedLamports?.let { lam ->
        v.price?.let { pr -> v.fiat?.let { fi -> formatFiat(Amounts.toDecimal(lam, 9).multiply(pr), fi) } }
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
        LN.TITLE,
        onBack = { c.chain.cancelLightning(); c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
        bottom = {
            if (addresses.isNotEmpty()) ErrorText(c.error ?: c.chain.lightningFeeError)
            else ErrorText(c.error)
            if (c.busy) {
                Busy(SS.PREPARING)
            } else if (addresses.isEmpty() || tampered) {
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
        if (tampered) {
            Notice(LN.TAMPERED, Ic.WARN, strong = true)
            return@Screen
        }

        if (addresses.isEmpty()) {
            val emptyIn = rememberAppear()
            Column(
                Modifier.fillMaxWidth().appear(emptyIn).padding(top = 48.dp, bottom = 12.dp).testTag("lightning-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(64.dp).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Ic.BOLT, size = 28.dp)
                }
                Text(LN.EMPTY_TITLE, color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Body(LN.EMPTY_HINT, align = TextAlign.Center)
            }
            return@Screen
        }

        val availLine = when {
            c.hideBalance -> SS.HIDDEN_AVAILABLE
            avail != null -> SS.available(Compact.sol(avail, Compact.enabled))
            c.chain.balance is Loadable.Failed -> SS.BALANCE_OFFLINE
            else -> SS.LOADING_BALANCE
        }
        w?.let {
            FromCard(
                it.name,
                it.id,
                "Solana",
                availLine,
                subtitle = if (!c.hideBalance && v.liquidValue != null && v.fiat != null) formatFiat(v.liquidValue, v.fiat) else null,
                photoPath = c.profilePhotoPath(it.id),
                photoRevision = c.profilePhotoRevision,
            ) {
                Box(Modifier.size(42.dp).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Ic.BOLT, C.text, 22.dp)
                }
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

        // Recipient: trusted chips (only when there is a choice) and the full 44-character address of the selected
        // one, always visible before the biometric prompt (LW-RT-01 / §4.2).
        selectedEntry?.let { entry ->
            Column(
                Modifier.fillMaxWidth().surface(LwShape.lg).animateContentSize(Motion.smooth()).padding(16.dp).testTag("lightning-verify-card"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Label(SS.TO, modifier = Modifier.weight(1f))
                    Icon(Ic.SHIELD, C.dim, 14.dp)
                }
                if (addresses.size > 1) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("lightning-dest-chips"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        addresses.forEach { t ->
                            Chip(
                                contactChipLabel(t.label, t.address),
                                Modifier.testTag("lightning-dest-${t.address}"),
                                icon = if (t.address == entry.address) Ic.CHECK else Ic.PERSON,
                                inverted = t.address == entry.address,
                            ) { selectedAddress = t.address; c.error = null }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) {
                        Icon(Ic.PERSON, C.text, 18.dp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(entry.label, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                val shown = rememberAppear(entry.address)
                Column(Modifier.fillMaxWidth().appear(shown, rise = 4.dp).surface(LwShape.md).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    GroupedAddressLines(entry.address, C.text, 12)
                }
            }
        }

        LightningSpeedCard(
            selected = multiplier,
            feeLamports = feeLamports,
            quotesLive = feeLamports != null,
            offline = c.chain.lightningFeeError != null,
            valuation = v,
            enabled = !c.busy,
            selectorTagPrefix = "lightning-send-mult-",
            onSelect = { m -> multiplier = m; c.error = null },
        )
    }
}
