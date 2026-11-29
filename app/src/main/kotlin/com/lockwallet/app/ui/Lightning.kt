package com.lockwallet.app.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.lockwallet.app.Tab
import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

// ======================================================================= Envio Relâmpago (Carga Rápida) — Configurações

/**
 * Exclusive settings screen for Envio Relâmpago (Carga Rápida).
 * Requires explicit PIN + biometric authorization before rendering any controls;
 * every administrative action (add, rename, remove, multiplier) also requires PIN + biometric.
 */
@Composable
fun LightningSettingsScreen(c: AppController) {
    if (!c.lightningSettingsAuthorized) {
        LaunchedEffect(Unit) { c.openLightningSettings() }
        return
    }
    @Suppress("UNUSED_VARIABLE") val lv = c.chain.lightningVersion
    val pol = c.chain.lightningPolicy
    val tampered = pol.isTampered()
    val addresses = pol.trustedAddresses()
    val currentMultiplier = pol.multiplier()
    val sheets = LocalSheets.current

    var label by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var cooldownMs by remember { mutableLongStateOf(c.chain.lightningRemainingCooldownMs()) }

    LaunchedEffect(lv) {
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
        "Envio Relâmpago",
        onBack = { c.error = null; c.tab = Tab.SETTINGS; c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
    ) {
        if (tampered) {
            Notice(
                "Os dados protegidos do Envio Relâmpago falharam na verificação de integridade. Por segurança, os envios rápidos estão bloqueados.",
                Ic.WARN,
                strong = true,
            )
        }

        Group("Escolha sua taxa de transação Relâmpago", Help.LIGHTNING) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body(
                    "Multiplicador exclusivo do Envio Relâmpago sobre a taxa de prioridade estimada da rede Solana. Nunca altera a taxa econômica do botão Enviar tradicional.",
                )
                Row(
                    Modifier.fillMaxWidth().testTag("lightning-multiplier-group"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LightningMultiplier.entries.forEach { m ->
                        val selected = m == currentMultiplier
                        val bg by animateColorAsState(if (selected) C.text else C.glass, Motion.soft(), label = "lmbg")
                        val fg by animateColorAsState(if (selected) C.bg else C.text, Motion.soft(), label = "lmfg")
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(bg)
                                .border(1.dp, if (selected) C.text else C.glassBorder, RoundedCornerShape(16.dp))
                                .pressable(enabled = !tampered) {
                                    if (m != currentMultiplier) c.requestSetLightningMultiplier(m)
                                }
                                .padding(vertical = 12.dp)
                                .testTag("lightning-mult-${m.label}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(m.label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        Group("Endereços confiáveis", Help.LIGHTNING) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (cooldownMs > 0L) {
                    Notice(
                        "Intervalo de segurança de 1 hora ativo. Novo cadastro liberado em ${LightningPolicy.formatRemaining(cooldownMs)}.",
                        Ic.CLOCK,
                        strong = true,
                    )
                } else {
                    Body("Cadastre apenas endereços de sua confiança. Cada novo cadastro exige PIN + biometria e intervalo mínimo de 1 hora.")
                }
                Field(
                    label,
                    { label = it.take(LightningPolicy.MAX_LABEL) },
                    "Identificação (ex.: Minha carteira pessoal)",
                    tag = "lightning-label-input",
                )
                Field(
                    address,
                    { address = it.filterNot(Char::isWhitespace).take(64) },
                    "Campo para inserir endereço Solana",
                    tag = "lightning-address-input",
                    mono = address.isNotEmpty(),
                    keyboard = KeyboardType.Ascii,
                )
                if (address.isNotBlank() && !validAddr) {
                    Text("Endereço Solana inválido ou incompleto.", color = C.down, fontSize = 12.sp)
                }
                ErrorText(c.error)
                if (c.busy) {
                    Busy("Verificando rede e preparando autorização…")
                } else {
                    Primary(
                        "+ Adicionar endereço",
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
            Group("Destinatários autorizados (${addresses.size})") {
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
        Label("Endereço Solana")
        Mono(groupedAddress(entry.address), C.text, 13, Modifier.fillMaxWidth())
    }
    Field(label, { label = it.take(LightningPolicy.MAX_LABEL) }, "Nova identificação", tag = "lightning-rename-input")
    Primary(
        "Salvar identificação",
        enabled = label.trim().isNotEmpty() && label.trim() != entry.label,
        tag = "lightning-rename-save",
    ) {
        sheets.dismiss()
        c.requestRenameLightningAddress(entry.address, label)
    }
    Secondary("Remover endereço", icon = Ic.TRASH, tag = "lightning-remove-btn") {
        sheets.dismiss()
        c.requestRemoveLightningAddress(entry.address)
    }
}

// ======================================================================= Envio Relâmpago (Carga Rápida) — Envio Rápido

/**
 * Fast SOL transfer screen for **Envio Relâmpago (Carga Rápida)**.
 *
 * Strictly restricted to previously authorized trusted addresses (no free-text address field).
 * Uses hardware-backed biometric confirmation per transfer when available (without asking PIN again),
 * or PIN confirmation per transfer with a hard 0.5 SOL limit when biometrics are unavailable.
 */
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
        val dest = selectedAddress ?: return@LaunchedEffect
        c.chain.refreshLightningEstimate(dest, multiplier)
    }

    val parsedLamports = com.lockwallet.app.UserAmount.solOrNull(amount)
    val pinOnlyLimit = LightningPolicy.PIN_ONLY_MAX_LAMPORTS
    val exceedsPinCap = !bioReady && parsedLamports != null && parsedLamports > pinOnlyLimit
    val amountWarning = when {
        amount.isBlank() -> null
        com.lockwallet.app.UserAmount.ambiguous(amount) -> "Use vírgula para decimais (ex.: 0,25)."
        parsedLamports == null -> null
        exceedsPinCap -> "Sem biometria, o limite por envio é 0,5 SOL."
        avail != null && parsedLamports > avail -> "Acima do saldo disponível."
        else -> null
    }
    val fiatHint = parsedLamports?.let { lam ->
        v.price?.let { pr -> formatFiat(Amounts.toDecimal(lam, 9).multiply(pr), v.fiat!!) }
    }
    val estimatedBudget = c.chain.lightningEstimatedBudget
    val feeLamports = estimatedBudget?.totalFeeLamports
    val feeFiat = feeLamports?.let { f ->
        v.price?.let { pr -> formatFiat(Amounts.toDecimal(f, 9).multiply(pr), v.fiat!!) }
    }
    val totalLamports = if (parsedLamports != null && feeLamports != null) parsedLamports + feeLamports else null
    val totalFiat = totalLamports?.let { tot ->
        v.price?.let { pr -> formatFiat(Amounts.toDecimal(tot, 9).multiply(pr), v.fiat!!) }
    }

    val quickFractions: List<Pair<String, () -> Unit>> = if (avail != null && avail > 10_000L && !c.hideBalance) {
        val cap = if (bioReady) avail else minOf(avail, pinOnlyLimit)
        listOf(
            "0,1 SOL" to { amount = "0,1" },
            "0,25 SOL" to { amount = "0,25" },
            "0,5 SOL" to { amount = "0,5" },
        ).filter { com.lockwallet.app.UserAmount.solOrNull(it.first.removeSuffix(" SOL"))?.let { lam -> lam <= cap } == true }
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
        "Envio Relâmpago",
        onBack = { c.chain.cancelLightning(); c.home() },
        help = Help.LIGHTNING,
        imeAware = true,
        bottom = {
            ErrorText(c.error ?: c.chain.lightningFeeError)
            if (c.busy) {
                Busy("Preparando e validando transferência…")
            } else if (addresses.isEmpty()) {
                Primary("Configurar endereços confiáveis", icon = Ic.SETTINGS, tag = "lightning-go-settings") {
                    c.openLightningSettings()
                }
            } else {
                Primary(
                    if (bioReady) "Confirmar com biometria" else "Confirmar com PIN (máx. 0,5 SOL)",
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
        w?.let {
            FromCard(
                it.name,
                it.id,
                "Solana · Carga Rápida",
                if (c.hideBalance) "•••• disponíveis" else avail?.let { b -> Compact.sol(b, Compact.enabled) + " disponíveis" },
                subtitle = if (!c.hideBalance && v.liquidValue != null && v.fiat != null) formatFiat(v.liquidValue, v.fiat) else null,
            ) {
                Box(Modifier.size(42.dp).clip(CircleShape).background(C.text), contentAlignment = Alignment.Center) {
                    Icon(Ic.BOLT, C.bg, 22.dp)
                }
            }
        }

        if (tampered) {
            Notice(
                "Os endereços confiáveis falharam na verificação de integridade. Reconfigure em Ajustes → Envio Relâmpago.",
                Ic.WARN,
                strong = true,
            )
            return@Screen
        }

        if (addresses.isEmpty()) {
            Card(padding = 20.dp) {
                Column(
                    Modifier.fillMaxWidth().testTag("lightning-empty"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(64.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Ic.BOLT, size = 28.dp)
                    }
                    Text("Nenhum endereço confiável", color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Body(
                        "O Envio Relâmpago envia SOL exclusivamente para destinatários previamente cadastrados e autorizados com PIN e biometria.",
                        align = TextAlign.Center,
                    )
                }
            }
            return@Screen
        }

        if (!bioReady) {
            Notice(
                "Modo sem biometria: cada transferência exige confirmação do PIN e tem limite máximo de 0,5 SOL.",
                Ic.LOCK,
                strong = true,
            )
        }

        Group("Destinatário confiável") {
            addresses.forEachIndexed { idx, entry ->
                if (idx > 0) Divider()
                val sel = entry.address == selectedAddress
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (sel) C.glassStrong else Color.Transparent)
                        .pressable(haptic = Haptic.TICK) { selectedAddress = entry.address; c.error = null }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("lightning-dest-${entry.address}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(if (sel) C.text else C.glass),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(if (sel) Ic.CHECK else Ic.PERSON, if (sel) C.bg else C.text, 18.dp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.label, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Mono(shortAddress(entry.address), C.dim, 12)
                    }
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

        Group("Prioridade Relâmpago") {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LightningMultiplier.entries.forEach { m ->
                        val sel = m == multiplier
                        val bg by animateColorAsState(if (sel) C.text else C.glass, Motion.soft(), label = "lsel")
                        val fg by animateColorAsState(if (sel) C.bg else C.text, Motion.soft(), label = "lfg")
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(bg)
                                .border(1.dp, if (sel) C.text else C.glassBorder, RoundedCornerShape(14.dp))
                                .pressable { multiplier = m; c.error = null }
                                .padding(vertical = 10.dp)
                                .testTag("lightning-send-mult-${m.label}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(m.label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                DetailLine(
                    "Taxa estimada (${multiplier.label})",
                    when {
                        feeLamports != null -> Fmt.sol(feeLamports) + " SOL" + (feeFiat?.let { " · $it" } ?: "")
                        c.chain.lightningFeeError != null -> "indisponível"
                        else -> "consultando…"
                    },
                )
                if (totalLamports != null) {
                    DetailLine(
                        "Total estimado",
                        Fmt.sol(totalLamports) + " SOL" + (totalFiat?.let { " · $it" } ?: ""),
                    )
                }
                DetailLine(
                    "Autenticação",
                    if (bioReady) "Biometria" else "PIN (máx. 0,5 SOL)",
                )
                Text(
                    "Prioridade maior aumenta o preço por unidade computacional (Compute Budget), sem garantir confirmação instantânea.",
                    color = C.dim,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}
