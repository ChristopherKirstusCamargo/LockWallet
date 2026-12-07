package com.lockwallet.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.safeTokenDisplayName
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.data.rpc.PrepBlocker
import com.lockwallet.data.rpc.TxIntent
import com.lockwallet.data.rpc.TxKind
import com.lockwallet.data.rpc.reconcileIntentWithOps

// ======================================================================= send SOL

@Composable
fun SendSol(c: AppController, p: Platform) {
    var to by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (c.scanOnOpen) { c.scanOnOpen = false; c.requestCamera { scanning = true } } }
    val w = c.chain.wallet()
    val v = valuation(c)
    val avail = v.lamports
    val parsedLamports = com.lockwallet.app.UserAmount.solOrNull(amount)
    val amountWarning = when {
        amount.isBlank() -> null
        com.lockwallet.app.UserAmount.ambiguous(amount) -> S.AMBIGUOUS_AMOUNT
        parsedLamports == null -> null
        avail != null && parsedLamports > avail -> "Acima do saldo disponível."
        else -> null
    }
    val fiatHint = parsedLamports?.let { lam -> v.price?.let { pr -> formatFiat(Amounts.toDecimal(lam, 9).multiply(pr), v.fiat!!) } }
    val quickFractions: List<Pair<String, () -> Unit>> = if (avail != null && avail > 10_000L && !c.hideBalance) {
        listOf(
            "25%" to { amount = Fmt.sol(Amounts.percentFloor(avail, 25)) },
            "50%" to { amount = Fmt.sol(Amounts.percentFloor(avail, 50)) },
            "75%" to { amount = Fmt.sol(Amounts.percentFloor(avail, 75)) },
        )
    } else emptyList()
    Screen("Enviar", onBack = { c.home() }, imeAware = true, bottom = {
        ErrorText(c.error)
        if (c.busy) Busy("Preparando e testando…") else Primary("Revisar", enabled = to.isNotBlank() && amount.isNotBlank(), icon = Ic.SEND, tag = "review") { c.chain.reviewSol(to, amount, max = false) }
    }) {
        val solAvailLine = when {
            c.hideBalance -> "•••• disponíveis"
            avail != null -> Compact.sol(avail, Compact.enabled) + " disponíveis"
            c.chain.balance is com.lockwallet.app.Loadable.Failed -> "Saldo indisponível (sem conexão)"
            else -> "Carregando saldo…"
        }
        w?.let {
            FromCard(
                it.name, it.id, "Solana",
                solAvailLine,
                subtitle = if (!c.hideBalance && v.liquidValue != null && v.fiat != null) formatFiat(v.liquidValue, v.fiat) else null,
            ) {
                SolLogo(42.dp, Modifier.shared("logo-sol"))
            }
        }
        AmountEntry(
            value = amount,
            onChange = { amount = it; if (c.error != null) c.error = null },
            unit = "SOL",
            tag = "send-amount",
            fiatHint = fiatHint,
            warning = amountWarning,
            quickActions = quickFractions,
            onMax = { if (to.isNotBlank()) c.chain.reviewSol(to, "", max = true) else c.error = S.MAX_NEEDS_DEST },
        )
        AddressField(to, { to = it; if (c.error != null) c.error = null }, "send-to", c, p) { scanning = true }
        if (scanning) QrScanner(onAddress = { to = it; scanning = false }, onMessage = { c.error = it; scanning = false }, onClose = { scanning = false })
        PrivacyDisclosureCard()
    }
}

/**
 * Explicitly labels the current public route. This is informational only:
 * it must never imply that a private transfer is available before the
 * shielded-key, proof, analyzer and custody paths are fully integrated.
 */
@Composable
fun PrivacyDisclosureCard(review: Boolean = false) {
    if (!review) {
        Row(Modifier.fillMaxWidth().surface(RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.GLOBE, C.dim, 16.dp); Spacer(Modifier.width(10.dp))
            Text("Transferência pública: endereços e valor ficam visíveis na rede.", color = C.dim, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
            HelpIcon(Help.PRIVACY_RING, 16.dp)
        }
        return
    }
    Card(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) {
                Icon(Ic.GLOBE, size = 18.dp)
            }
            Spacer(Modifier.width(10.dp))
            Text("Visibilidade na rede", color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Chip("Pública")
            HelpIcon(Help.PRIVACY_RING, 16.dp)
        }
        Body(
            (if (review) "Nesta transação, os endereços, o ativo e a quantidade ficam visíveis na rede Solana."
            else "Os endereços, o ativo e a quantidade ficam visíveis na rede Solana.") +
                " Para ocultar o valor, use o saldo confidencial na aba Privado."
        )
    }
}

@Composable
fun FromCard(name: String, id: String, asset: String, balance: String?, subtitle: String? = null, logo: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().surface(RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            logo(); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                WordSafeText(asset, TextStyle(color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Avatar(name, 16.dp, Modifier)
                    Text(name, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Balance on its own full-width line: big or long amounts shrink instead of being cut ("4,20 bi SOL dis…").
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.surfaceHi).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // The fiat value leads the balance block: it never squeezes the asset title or the account name.
                if (subtitle != null) NumberText(subtitle, C.text, 15.sp, FontWeight.SemiBold, Modifier.fillMaxWidth(), align = TextAlign.Start)
                NumberText(balance ?: "Carregando saldo…", C.dim, 13.sp, FontWeight.Medium, Modifier.fillMaxWidth(), align = TextAlign.Start)
            }
        }
    }

/** V-02 CTSW: chips never show a bare contact name — the abbreviated address rides along so a swapped or
 *  lookalike book entry cannot masquerade as the trusted label alone. */
internal fun contactChipLabel(name: String, address: String): String =
    name.take(13) + " · " + shortAddress(address)

/** M-47: the address field only ever displays a valid Solana address. Clipboard content that is not a
 *  canonical Base58 32-byte address (e.g. a recovery phrase or private key pasted by mistake) is never
 *  shown in clear text. The paste itself goes through [Platform.pasteSecret], so the clipboard is wiped
 *  whether or not the content was a valid address. Returns the canonical address, or null. */
internal fun validPastedAddress(raw: String?): String? {
    val clean = raw?.filterNot(Char::isWhitespace) ?: return null
    // fromBase58OrNull is strict: exactly 32 bytes and re-encodes to the identical string.
    return com.lockwallet.core.solana.SolanaPublicKey.fromBase58OrNull(clean)?.toBase58()
}

@Composable
fun AddressField(value: String, onChange: (String) -> Unit, tag: String, c: AppController, p: Platform, label: String = "Endereço Solana", onScan: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val pv = c.chain.policyVersion
    val contacts = c.chain.policy.contacts().filter { it.kind == com.lockwallet.app.policy.SendPolicy.ContactKind.PUBLIC }
    val match = contacts.firstOrNull { it.address == value }
    val validAddr = value.length >= 32 && com.lockwallet.core.solana.SolanaPublicKey.fromBase58OrNull(value) != null
    val blockedByAllowlist = value.length >= 32 && match == null && c.chain.policy.allowlistOnly && c.wallets.none { it.address.toBase58() == value }
    Column(
        Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).animateContentSize(Motion.smooth()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label("Destinatário", modifier = Modifier.weight(1f))
            if (match != null) {
                Chip(contactChipLabel(match.name, match.address), icon = Ic.PERSON)
            } else if (validAddr) {
                Chip("Endereço válido", icon = Ic.CHECK)
            }
            HelpIcon(Help.POISONING, 16.dp)
        }
        Field(value, { onChange(it.filterNot(Char::isWhitespace).take(64)) }, label, tag = tag, mono = value.isNotEmpty(), keyboard = KeyboardType.Ascii,
            trailing = {
                Row(Modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (value.isNotEmpty()) {
                        Box(Modifier.size(30.dp).surface(CircleShape, hi = true).pressable(haptic = Haptic.TICK) { onChange("") }, contentAlignment = Alignment.Center) {
                            Icon(Ic.CLOSE, C.dim, 14.dp)
                        }
                    } else {
                        // M-47: paste via the read-and-wipe secret path and only ever display a valid
                        // address. Anything else (phrase, private key, stray text) is never shown in
                        // clear text; the clipboard is wiped either way and the user gets BAD_ADDRESS.
                        Chip("Colar", icon = Ic.PASTE) {
                            val pasted = p.pasteSecret()
                            val address = validPastedAddress(pasted)
                            if (address != null) onChange(address)
                            else if (!pasted.isNullOrBlank()) c.error = S.BAD_ADDRESS
                        }
                    }
                    Box(Modifier.size(34.dp).surface(CircleShape, hi = true).pressable { c.requestCamera(onScan) }.testTag("scan-qr"), contentAlignment = Alignment.Center) { Icon(Ic.SCAN, size = 18.dp) }
                }
            })
        AnimatedVisibility(
            visible = value.isEmpty() && contacts.isNotEmpty(),
            enter = expandVertically(Motion.smooth()) + fadeIn(Motion.fade(200)),
            exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.fade(140)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Contatos salvos", color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("contact-chips"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    contacts.sortedBy { it.name.lowercase() }.take(20).forEach { ct -> Chip(contactChipLabel(ct.name, ct.address), icon = Ic.PERSON) { onChange(ct.address) } }
                }
            }
        }
        AnimatedVisibility(
            visible = value.length >= 32,
            enter = expandVertically(Motion.smooth()) + fadeIn(Motion.fade(200)),
            exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.fade(140)),
        ) {
            Column(
                Modifier.fillMaxWidth().surface(RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (match != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.PERSON, C.text, 14.dp); Spacer(Modifier.width(6.dp))
                    Text("Contato: ${match.name}", color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                } else Text("Confira o endereço completo:", color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Mono(groupedAddress(value), C.text, 12)
            }
        }
        AnimatedVisibility(
            visible = blockedByAllowlist,
            enter = expandVertically(Motion.smooth()) + fadeIn(Motion.fade(200)),
            exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.fade(140)),
        ) {
            Notice("“Somente contatos” está ativo: este endereço não está nos contatos.", Ic.LIST_CHECK, Help.ALLOWLIST)
        }
    }
}

/** Consolidated amount entry card with fluid sizing, live animated fiat preview, quick fractions and inline validation. */
@Composable
fun AmountEntry(
    value: String,
    onChange: (String) -> Unit,
    unit: String,
    tag: String,
    fiatHint: String? = null,
    warning: String? = null,
    quickActions: List<Pair<String, () -> Unit>> = emptyList(),
    onMax: (() -> Unit)?,
) {
    val targetFont = when {
        value.length >= 16 -> 26f
        value.length >= 12 -> 32f
        value.length >= 8 -> 38f
        else -> 44f
    }
    val fontSize by animateFloatAsState(targetFont, Motion.smooth(), label = "amtSize")
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val amountW = with(density) {
        val shownSize = if (value.isEmpty()) 44f else fontSize
        (measurer.measure(value.ifEmpty { "0" }, TextStyle(fontSize = shownSize.sp, fontWeight = FontWeight.Black, fontFeatureSettings = "tnum"),
            maxLines = 1, softWrap = false).size.width.toDp() + 6.dp)
    }
    Column(
        Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).animateContentSize(Motion.smooth()).padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // The unit sits once, beside the number (no second "SOL" chip in the corner).
            Label("Valor", modifier = Modifier.weight(1f))
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.Center,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { onChange(it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' }.take(24)) },
                // Sized to its text so "0 SOL" reads as one centred group instead of a centred 0 and a stray unit.
                modifier = Modifier.weight(1f, fill = false).width(amountW).testTag(tag),
                singleLine = true,
                cursorBrush = SolidColor(C.text),
                textStyle = TextStyle(
                    color = C.text,
                    fontSize = fontSize.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center,
                    fontFeatureSettings = "tnum",
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.Center) {
                        if (value.isEmpty()) Text("0", color = C.faint, fontSize = 44.sp, fontWeight = FontWeight.Black, style = TextStyle(fontFeatureSettings = "tnum"))
                        inner()
                    }
                },
            )
            if (unit.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(unit, color = C.dim, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
            }
        }
        if (fiatHint != null) {
            AnimatedNumber(fiatHint, 15, C.dim, FontWeight.Medium)
        } else {
            Text(if (value.isEmpty()) "Digite o valor para enviar" else " ", color = C.dim, fontSize = 13.sp)
        }
        AnimatedVisibility(
            visible = warning != null,
            enter = expandVertically(Motion.smooth()) + fadeIn(Motion.fade(180)),
            exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.fade(120)),
        ) {
            Row(
                Modifier.clip(CircleShape).background(C.glassStrong).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Ic.WARN, C.text, 14.dp)
                Text(warning ?: "", color = C.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (quickActions.isNotEmpty() || onMax != null) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                quickActions.forEach { (label, action) -> Chip(label, onClick = action) }
                if (onMax != null) {
                    Chip("Máx", icon = Ic.BOLT, onClick = onMax)
                    HelpIcon(Help.SEND_MAX, 16.dp)
                }
            }
        }
    }
}

// ======================================================================= review (Transaction Security Analyzer)

/**
 * M-22: hero values derived from the decoded ops (the bytes that will be signed), used only when
 * the ops diverge from the reviewed intent. Returns (amountUnits, decimals, counterpartyBase58);
 * the counterparty is null when the ops do not identify it (token transfer without CreateAta: the
 * dest is an ATA whose owner is not encoded in the op). Null overall = not derivable for this kind.
 */
private fun opsDerivedHero(intent: TxIntent, ops: List<Op>): Triple<Long?, Int?, String?>? {
    val valueOps = ops.filterNot { it is Op.ComputeUnitLimit || it is Op.ComputeUnitPrice }
    return when (intent.kind) {
        TxKind.SEND_SOL -> {
            val t = valueOps.filterIsInstance<Op.SolTransfer>().singleOrNull() ?: return null
            Triple(t.lamports, 9, t.to.toBase58())
        }
        TxKind.SEND_TOKEN -> {
            val t = valueOps.filterIsInstance<Op.TokenTransfer>().singleOrNull() ?: return null
            val owner = valueOps.filterIsInstance<Op.CreateAta>().singleOrNull()?.owner?.toBase58()
            Triple(t.amount, t.decimals, owner)
        }
        else -> null
    }
}

@Composable
fun Review(c: AppController) {
    val pt = c.chain.prepared
    val info = c.chain.review
    if (pt == null || info == null) { Screen("Revisão", onBack = { c.home() }) { Body("Nada para revisar.") }; return }
    ReviewTx(c, pt, info, onSign = { c.chain.authorize() }, onCancel = { c.chain.cancelReview() }, onReviewAgain = { c.chain.reviewAgain() })
}

/** M-24: Envio Relâmpago review — the same evidence as [Review] (decoded ops, simulation,
 *  binding hash, analyzer warnings). Confirming here still requires biometrics/PIN afterwards. */
@Composable
fun LightningReview(c: AppController) {
    val pt = c.chain.lightningPrepared
    val info = c.chain.lightningReview
    if (pt == null || info == null) { Screen("Revisão", onBack = { c.home() }) { Body("Nada para revisar.") }; return }
    ReviewTx(c, pt, info, signLabel = "Confirmar",
        onSign = { c.chain.authorizeLightning() }, onCancel = { c.chain.cancelLightningReview() }, onReviewAgain = { c.chain.reviewLightningAgain() })
}

@Composable
private fun ReviewTx(
    c: AppController,
    pt: com.lockwallet.data.rpc.PreparedTx,
    info: com.lockwallet.app.ReviewInfo,
    signLabel: String = "Assinar",
    onSign: () -> Unit,
    onCancel: () -> Unit,
    onReviewAgain: () -> Unit,
) {
    // M-22: reconcile the reviewed intent against the decoded bytes. prepare() already refuses a
    // mismatch (non-signable), but a prepared transaction swapped in memory afterwards must still
    // never be displayed as the original intent: the hero below then shows the bytes, and signing
    // is refused again in authorize()/authorizeLightning()/signAndSubmit()/signLightningAndSubmit().
    val mismatch = remember(pt) { reconcileIntentWithOps(pt.intent, pt.analysis.ops) }
    val hero = if (mismatch.isNotEmpty()) opsDerivedHero(pt.intent, pt.analysis.ops) else null
    val heroAmountUnits = hero?.first ?: pt.intent.amountUnits
    val heroDecimals = hero?.second ?: pt.intent.decimals
    val heroCounterparty = hero?.third ?: pt.intent.counterparty
    // A typed tail (new address, Ajustes > Segurança) replaces the tick box: it proves the address was read.
    var ack by remember(pt) { mutableStateOf(info.ackText == null || info.confirmSuffix != null) }
    var typedTail by remember(pt) { mutableStateOf("") }
    val tailOk = info.confirmSuffix == null || typedTail == info.confirmSuffix
    var tech by remember { mutableStateOf(false) }
    val me = pt.intent.wallet
    val v = valuation(c)
    val blocks = pt.blockers.map { TxText.blocker(it) } + pt.analysis.blockers.map { TxText.finding(it) }
    val warns = pt.analysis.warnings.map { TxText.finding(it) } + info.warnings
    Screen(info.title, onBack = { onCancel() }, help = Help.ANALYZER, imeAware = true, bottom = {
        c.chain.notice?.let { ErrorText(it); Secondary("Revisar de novo") { onReviewAgain() } }
        ErrorText(c.error)
        if (c.busy) Busy() else {
            if (pt.signable) Primary(signLabel, enabled = ack && tailOk, icon = Ic.LOCK, tag = "sign") { onSign() }
            Secondary("Cancelar") { onCancel() }
        }
    }) {
        // M-22: a mismatch is a refusal, not a warning — the button below is already disabled
        // (non-signable), and this notice says why instead of letting the hero assert the intent.
        if (mismatch.isNotEmpty()) Notice(TxText.blocker(PrepBlocker.INTENT_MISMATCH), Ic.X_CIRCLE, strong = true)
        // Hero: what moves.
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val icon = when (pt.intent.kind) { TxKind.SEND_SOL, TxKind.SEND_TOKEN -> Ic.SEND; TxKind.STAKE_CREATE -> Ic.STAKE; else -> Ic.BOLT }
            if (pt.intent.kind == TxKind.SEND_SOL) SolLogo(56.dp, Modifier.shared("logo-sol")) else
                Box(Modifier.size(56.dp).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) { Icon(icon, C.text, 26.dp) }
            val amt = heroAmountUnits?.let { u -> heroDecimals?.let { d -> Fmt.units(u, d) } }
            val mint = pt.intent.mint
            val nativeSol = mint == null
            val symbol = mint?.let { c.chain.tokenSymbols[it] }
            // M-27: the same sanitisation as tokenName — a spoofed "SOL"/"USDC"/"USDT" never renders here.
            val safeSymbol = symbol?.let { safeTokenDisplayName(it) }
            val unit = if (nativeSol) "SOL" else safeSymbol ?: "Token"
            if (amt != null) {
                // Big amounts shrink to one line and switch to compact notation; the exact value is always shown below.
                val shown = heroAmountUnits?.let { u -> heroDecimals?.let { d -> Compact.reviewUnits(u, d, Compact.enabled) } } ?: amt
                FitText("$shown $unit".trim(), C.text, 40.sp, FontWeight.Black, Modifier.fillMaxWidth().testTag("review-amount")
                    .semantics { contentDescription = "Valor exato: $amt $unit" })
                if (shown != amt) Text("Exato: $amt $unit", color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag("review-amount-exact"))
            }
            if (nativeSol && amt != null && v.price != null) Text(formatFiat(Amounts.toDecimal(heroAmountUnits!!, 9).multiply(v.price), v.fiat!!), color = C.dim, fontSize = 15.sp)
            if (mint != null) Mono("Mint: ${groupedAddress(mint)}", C.dim, 11)
            // The one-line summary repeats the amount and a short recipient; only show it when the hero has no amount.
            if (amt == null) Text(pt.intent.summary, color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        // M-22: on mismatch the counterparty shown is the one decoded from the bytes.
        heroCounterparty?.let { cp ->
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(if (pt.intent.kind == TxKind.STAKE_CREATE) "Validador" else "Para", modifier = Modifier.weight(1f))
                    HelpIcon(if (pt.intent.kind == TxKind.STAKE_CREATE) Help.VALIDATOR else Help.FIRST_SEND, 16.dp)
                }
                GroupedAddressLines(cp, C.text, 16)
            }
            val tail = info.confirmSuffix
            if (tail != null && pt.signable) Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Endereço novo: digite os 4 últimos caracteres", modifier = Modifier.weight(1f))
                    HelpIcon(Help.CONFIRM_NEW, 16.dp)
                }
                Field(typedTail, { typedTail = it.filterNot(Char::isWhitespace).take(4) }, "Últimos 4 caracteres", tag = "confirm-tail", mono = true,
                    keyboard = androidx.compose.ui.text.input.KeyboardType.Ascii)
                if (typedTail.length == 4 && !tailOk) Text("Não confere. Leia o fim do endereço acima.", color = C.down, fontSize = 13.sp)
            }
        }
        Group {
            info.lines.forEach { (k, value) -> DetailLine(k, value) }
            DetailLine("Taxa de rede", (pt.feeLamports?.let { Fmt.sol(it) + " SOL" } ?: "desconhecida") +
                (pt.feeLamports?.let { f -> v.price?.let { pr -> " · " + formatFiat(Amounts.toDecimal(f, 9).multiply(pr), v.fiat!!) } } ?: ""), Help.NETWORK_FEE)
            DetailLine("Rede", "Solana", Help.GENESIS)
            DetailLine("Carteira", groupedAddress(me.toBase58()))
        }
        if (pt.intent.kind == TxKind.SEND_SOL || pt.intent.kind == TxKind.SEND_TOKEN) {
            PrivacyDisclosureCard(review = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Label("O que será assinado"); HelpIcon(Help.ANALYZER, 14.dp) }
        Card {
            pt.analysis.ops.forEach { o ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Ic.CHECK, C.dim, 16.dp, Modifier.padding(top = 2.dp)); Spacer(Modifier.width(10.dp))
                    Text(TxText.op(o, me, c.chain.tokenLabel), color = C.text, fontSize = 15.sp, lineHeight = 21.sp)
                }
            }
        }
        val sim = pt.simulation
        Row(Modifier.fillMaxWidth().surface(RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(when { sim == null -> Ic.INFO; sim.err == null -> Ic.CHECK; else -> Ic.X_CIRCLE }, size = 20.dp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(when { sim == null -> "Teste não executado"; sim.err != null -> "O teste falhou"; else -> "Teste na rede: ok" }, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                // No second "Saldo depois" when the detail list above already states it.
                pt.simulatedPayerLamports?.takeIf { info.lines.none { l -> l.first == "Saldo depois" } }?.let { Text("Saldo depois: ${Fmt.solGrouped(it)} SOL", color = C.dim, fontSize = 13.sp) }
                sim?.err?.let { Text(it.take(140), color = C.dim, fontSize = 12.sp) }
            }
            HelpIcon(Help.SIMULATION, 16.dp)
        }
        blocks.forEach { Notice(it, Ic.X_CIRCLE, strong = true) }
        warns.forEach { Notice(it, Ic.WARN) }
        Row(Modifier.clip(CircleShape).pressable(haptic = Haptic.TICK) { tech = !tech }.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (tech) "Ocultar detalhes técnicos" else "Detalhes técnicos", color = C.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            val r by animateFloatAsState(if (tech) 180f else 0f, Motion.bouncy(), label = "chev")
            Spacer(Modifier.width(4.dp)); Icon(Ic.CHEVRON_DOWN, C.dim, 16.dp, Modifier.androidxRotate(r))
        }
        AnimatedVisibility(tech, enter = expandVertically(Motion.snappy()) + fadeIn(Motion.fadeIn()), exit = shrinkVertically(Motion.snappy())) {
            Card {
                // L-32: the full 64-hex binding hash. Truncating it to 16 bytes made the one human check of
                // "what was shown is what will be signed" unverifiable; the custody layer still compares the
                // complete hash before signing. Mono wraps, so the full hash renders on two lines.
                Mono("Hash: " + pt.messageHash.joinToString("") { "%02x".format(it) }, C.dim, 12)
                Mono("Validade até o bloco ${pt.lastValidBlockHeight}", C.dim, 12)
                Mono("Programas: " + (pt.analysis.message?.instructions?.map { TxText.short(pt.analysis.message!!.accountKeys[it.programIndex]) }?.distinct()?.joinToString() ?: "—"), C.dim, 12)
                sim?.logs?.takeLast(10)?.forEach { Mono(it.take(160), C.dim, 11) }
            }
        }
        if (info.ackText != null && info.confirmSuffix == null && pt.signable) AckRow(info.ackText, ack, "ack") { ack = it }
    }
}

private fun Modifier.androidxRotate(deg: Float) = this.rotate(deg)

@Composable
fun DetailLine(k: String, v: String, help: HelpTopic? = null) =
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        // Side by side when key and value both fit at full size; otherwise the value moves under the key at full
        // size, instead of both shrinking into an unreadable 9 sp line. Values never split across lines.
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val density = LocalDensity.current
        val keyStyle = androidx.compose.ui.text.TextStyle(color = C.dim, fontSize = 15.sp)
        val valStyle = androidx.compose.ui.text.TextStyle(color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
        val need = remember(k, v, density) {
            measurer.measure(k, keyStyle, maxLines = 1, softWrap = false).size.width +
                measurer.measure(v, valStyle, maxLines = 1, softWrap = false).size.width
        }
        val extra = with(density) { ((if (help != null) 28.dp else 0.dp) + 16.dp).roundToPx() }
        if (need + extra <= constraints.maxWidth) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(k, style = keyStyle, maxLines = 1, softWrap = false)
                if (help != null) HelpIcon(help, 14.dp)
                Spacer(Modifier.weight(1f).widthIn(min = 16.dp))
                Text(v, style = valStyle, maxLines = 1, softWrap = false)
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(k, style = keyStyle.copy(fontSize = 13.sp), modifier = Modifier.weight(1f, fill = false))
                    if (help != null) HelpIcon(help, 14.dp)
                }
                NumberText(v, C.text, 15.sp, FontWeight.Medium, Modifier.fillMaxWidth(), align = TextAlign.Start, minScale = 0.6f)
            }
        }
    }

/** Custom check row (spring tick). */
@Composable
fun AckRow(text: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val s by animateFloatAsState(if (checked) 1f else 0f, Motion.bouncy(), label = "tick")
    val bg by animateColorAsState(if (checked) C.text else androidx.compose.ui.graphics.Color.Transparent, Motion.fadeIn(), label = "tickbg")
    Row(Modifier.fillMaxWidth().surface(RoundedCornerShape(18.dp)).pressable(haptic = Haptic.TICK) { onChange(!checked) }.padding(14.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(bg).border(1.5.dp, C.text, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Icon(Ic.CHECK, C.bg, 18.dp, Modifier.scale(s))
        }
        Spacer(Modifier.width(12.dp)); Text(text, color = C.text, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

// ======================================================================= status

@Composable
fun TxStatus(c: AppController, p: Platform, sig: String) {
    val r = c.chain.record(sig)
    val h = LocalHaptics.current
    Screen("", onBack = { c.home() }, actions = { HelpIcon(Help.TX_STATUS, 20.dp) }, bottom = {
        if (r != null) {
            r.cluster.explorerTx(r.signature)?.let { url -> Secondary("Ver no explorador", icon = Ic.GLOBE) { p.openUrl(url) } }
            if (r.state == TransactionState.EXPIRED || r.state == TransactionState.FAILED) Primary("Revisar de novo") { c.chain.reviewAgain() }
            Primary("Concluir", tag = "done") { c.home() }
        }
    }) {
        if (r == null) { Body("Registro não encontrado."); return@Screen }
        val ok = r.state == TransactionState.CONFIRMED || r.state == TransactionState.FINALIZED
        val bad = r.state == TransactionState.FAILED || r.state == TransactionState.EXPIRED || r.state == TransactionState.CANCELLED
        LaunchedEffect(ok, bad) { if (ok) h(Haptic.CONFIRM) else if (bad) h(Haptic.REJECT) }
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusOrb(ok, bad)
            Text(when { ok -> "Enviado!"; bad -> if (r.state == TransactionState.EXPIRED) "Não processada" else "Não concluída"; else -> "Enviando…" },
                color = C.text, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Text(r.summary, color = C.dim, fontSize = 15.sp, textAlign = TextAlign.Center)
            Text(TxText.state(r.state), color = C.text, fontSize = 15.sp, modifier = Modifier.testTag("tx-state"))
        }
        val steps = listOf("Assinada", "Enviada à rede", "Confirmada", "Finalizada")
        val reached = when (r.state) {
            TransactionState.SIGNED -> 0; TransactionState.SUBMITTED, TransactionState.UNKNOWN, TransactionState.PROCESSED -> 1
            TransactionState.CONFIRMED -> 2; TransactionState.FINALIZED -> 3; else -> -1
        }
        Card {
            steps.forEachIndexed { i, label ->
                val done = i <= reached
                val s by animateFloatAsState(if (done) 1f else 0.7f, Motion.bouncy(), label = "step")
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 5.dp)) {
                    Box(Modifier.size(24.dp).scale(s).clip(CircleShape).background(if (done) C.text else C.glass).border(1.dp, C.glassBorder, CircleShape), contentAlignment = Alignment.Center) {
                        if (done) Icon(Ic.CHECK, C.bg, 14.dp)
                    }
                    Text(label, color = if (done) C.text else C.dim, fontSize = 15.sp, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        when (r.state) {
            TransactionState.UNKNOWN -> Notice(S.TX_UNKNOWN, Ic.CLOCK, Help.EXPIRY)
            TransactionState.EXPIRED -> Notice(S.TX_EXPIRED, Ic.INFO, Help.EXPIRY)
            TransactionState.FAILED -> Notice(S.TX_FAILED + (r.detail?.let { " ($it)" } ?: ""), Ic.X_CIRCLE)
            else -> {}
        }
        Label("Assinatura")
        Mono(r.signature, C.dim, 12)
    }
}

/** Pending = orbiting arc; success = check that springs in; failure = X. */
@Composable
private fun StatusOrb(ok: Boolean, bad: Boolean) {
    val t = rememberInfiniteTransition(label = "orb")
    val spin by t.animateFloat(0f, 360f, Motion.spin(), label = "spin")
    val pop = remember { Animatable(0f) }
    LaunchedEffect(ok, bad) { pop.snapTo(0f); if (ok || bad) pop.animateTo(1f, Motion.bouncy()) }
    val ring = C.text
    val faint = C.faint
    Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(120.dp)) {
            drawCircle(faint, style = Stroke(3.dp.toPx()))
            if (!ok && !bad) drawArc(ring, spin, 90f, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        }
        if (ok || bad) Box(Modifier.size(96.dp).scale(pop.value).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (ok) Ic.CHECK else Ic.CLOSE, if (ok) C.up else C.text, 44.dp)
        }
    }
}


// ======================================================================= Solana Privacy Rings — Default Ring (SOL)

@Composable
private fun PrivacyReviewAddress(label: String, address: String) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Label(label)
        Mono(groupedAddress(address), C.text, 12, Modifier.fillMaxWidth())
    }
}

@Composable
fun PrivacyScreen(c: AppController, p: Platform) {
    var action by remember { mutableIntStateOf(0) }
    var recipient by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    val address = c.chain.privacyAddress
    val balance = c.chain.privacyBalanceLamports
    val review = c.chain.privacyReview
    val prepared = c.chain.privacyPrepared
    // V-17 WDLQ: the typed tail / acknowledgement gate the authorize button exactly like the normal send
    // review — the confidential withdrawal can no longer skip the new-destination confirmation. Hoisted so
    // the review body and the bottom bar share one gate.
    var ack by remember(prepared) { mutableStateOf(review?.ackText == null || review?.confirmSuffix != null) }
    var typedTail by remember(prepared) { mutableStateOf("") }
    val tailOk = review?.confirmSuffix == null || typedTail == review?.confirmSuffix

    Screen("Saldo confidencial", onBack = { c.home() }, help = Help.PRIVACY_RING, imeAware = true, bottom = {
        ErrorText(c.error)
        if (prepared != null && review != null) {
            if (c.busy) Busy("Verificando a operação…") else {
                Primary("Autorizar com PIN", enabled = ack && tailOk, icon = Ic.LOCK, tag = "privacy-authorize") {
                    c.chain.authorizePrivacy()
                }
                Secondary("Cancelar revisão", tag = "privacy-cancel-review") {
                    c.chain.cancelPrivacyReview()
                }
            }
        } else {
            if (c.busy) Busy("Consultando o saldo confidencial…") else {
                Primary(
                    "Preparar e revisar",
                    enabled = amount.isNotBlank() && (action == 0 || recipient.isNotBlank()),
                    icon = Ic.LOCK,
                    tag = "privacy-prepare",
                ) {
                    c.error = null
                    when (action) {
                        0 -> c.chain.preparePrivacyDeposit(amount)
                        1 -> c.chain.preparePrivacyTransfer(recipient, amount)
                        else -> c.chain.preparePrivacyWithdraw(recipient, amount)
                    }
                }
                Secondary("Atualizar saldo", icon = Ic.BOLT, tag = "privacy-refresh") {
                    c.chain.refreshPrivacySol()
                }
            }
        }
    }) {
        Card(padding = 18.dp) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text("SALDO DISPONÍVEL", color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FitText(
                    when {
                        c.hideBalance -> "•••••• SOL"
                        balance != null -> Compact.sol(balance, Compact.enabled)
                        else -> "— SOL"
                    },
                    C.text,
                    34.sp,
                    FontWeight.Black,
                    Modifier.fillMaxWidth(),
                )
                Text(
                    if (c.hideBalance) "Saldo oculto"
                    else if (c.chain.privacyUtxoCount != null) "Saldo sincronizado"
                    else "Aguardando sincronização",
                    color = C.dim,
                    fontSize = 12.sp,
                )
            }
        }
        if (address != null) {
            Card(padding = 14.dp) {
                Label("Endereço para receber")
                Mono(groupedAddress(address), C.text, 12, Modifier.fillMaxWidth())
            }
            Secondary("Copiar endereço confidencial", icon = Ic.COPY, tag = "privacy-copy-address") {
                p.copySensitiveAddress(address)
            }
        }

        if (prepared != null && review != null) {
            Group("Revisão da operação") {
                val title = when (review.operation) {
                    "deposit_sol" -> "Depósito público"
                    "transfer_sol" -> "Transferência confidencial"
                    else -> "Retirada pública"
                }
                Text(title, color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                DetailLine("Valor", Fmt.sol(review.amountLamports) + " SOL")
                DetailLine("Visibilidade", review.visibility)
                if (review.counterparty.isNotBlank()) {
                    PrivacyReviewAddress(
                        if (review.operation == "deposit_sol") "Carteira de origem" else "Endereço público embutido",
                        review.counterparty,
                    )
                }
                review.shieldedCounterparty?.let { fullShielded ->
                    PrivacyReviewAddress("Identidade confidencial completa (97 bytes)", fullShielded)
                }
                // The destination exactly as typed (shielded address for private transfers): the only form the
                // user can compare against what they pasted; the derived public address is not comparable by eye.
                review.typedCounterparty?.takeIf { it != review.shieldedCounterparty }?.let { typed ->
                    PrivacyReviewAddress(
                        if (review.operation == "transfer_sol") "Destino digitado (confira)" else "Destino digitado",
                        typed,
                    )
                }
                DetailLine("Taxa estimada", Fmt.sol(prepared.feeLamports) + " SOL")
                DetailLine("Válida até o bloco", review.lastValidBlockHeight.toString())
                if (review.operation == "withdraw_sol" && c.wallets.none { it.address.toBase58() == review.counterparty }) {
                    Notice(
                        "ATENÇÃO: esta retirada pública vai para outro endereço, vinculando publicamente a saída do pool confidencial a um terceiro na blockchain.",
                        Ic.WARN,
                        strong = true,
                    )
                }
                Notice(
                    when (review.operation) {
                        "deposit_sol" -> "O depósito revela publicamente a carteira de origem, o ativo e o valor."
                        "transfer_sol" -> "O anel padrão oculta ativo e valor da transferência, mas não os endereços do remetente e destinatário."
                        else -> "A retirada é pública e revela o ativo, o valor e o endereço de destino."
                    },
                    Ic.INFO,
                    Help.PRIVACY_RING,
                )
                // V-17 WDLQ: lookalike warning (and any other destination warning) on the withdrawal path.
                review.warnings.forEach { Notice(it, Ic.WARN) }
                val tail = review.confirmSuffix
                if (tail != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("Endereço novo: digite os 4 últimos caracteres", modifier = Modifier.weight(1f))
                        HelpIcon(Help.CONFIRM_NEW, 16.dp)
                    }
                    Field(typedTail, { typedTail = it.filterNot(Char::isWhitespace).take(4) }, "Últimos 4 caracteres", tag = "privacy-confirm-tail", mono = true,
                        keyboard = KeyboardType.Ascii)
                    if (typedTail.length == 4 && !tailOk) Text("Não confere. Leia o fim do endereço acima.", color = C.down, fontSize = 13.sp)
                }
                review.ackText?.takeIf { review.confirmSuffix == null }?.let { ackText -> AckRow(ackText, ack, "privacy-ack") { checked -> ack = checked } }
            }
            if (!tailOk || !ack) Notice("Confirme o destino antes de autorizar.", Ic.LOCK, strong = true)
        } else {
            Group("Operação") {
                Segmented(listOf("Depositar", "Transferir", "Retirar"), action) {
                    action = it
                    recipient = ""
                }
                when (action) {
                    0 -> Notice(
                        "O depósito é público e revela o valor enviado.",
                        Ic.ARROW_DOWN,
                        Help.PRIVACY_RING,
                    )
                    1 -> {
                        Notice(
                            "O valor fica oculto; os endereços continuam públicos.",
                            Ic.LOCK,
                            Help.PRIVACY_RING,
                        )
                        Field(
                            recipient,
                            { recipient = it.filterNot(Char::isWhitespace).take(180) },
                            "Endereço Shielded do destinatário",
                            tag = "privacy-recipient",
                            mono = true,
                            keyboard = KeyboardType.Ascii,
                        )
                    }
                    else -> {
                        Notice(
                            "A retirada é pública e revela o valor e o destino.",
                            Ic.ARROW_UP,
                            Help.PRIVACY_RING,
                        )
                        Field(
                            recipient,
                            { recipient = it.filterNot(Char::isWhitespace).take(64) },
                            "Endereço Solana de destino",
                            tag = "privacy-withdraw-recipient",
                            mono = true,
                            keyboard = KeyboardType.Ascii,
                        )
                        c.chain.wallet()?.address?.toBase58()?.let { me ->
                            if (recipient != me) Chip("Esta carteira", Modifier.testTag("privacy-withdraw-self"), icon = Ic.WALLET) { recipient = me }
                        }
                    }
                }
                AmountEntry(amount, { amount = it }, "SOL", "privacy-amount", onMax = null)
            }
        }

    }
}
