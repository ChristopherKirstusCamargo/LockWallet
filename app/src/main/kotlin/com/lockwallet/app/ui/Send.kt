package com.lockwallet.app.ui

import com.lockwallet.app.ui.foundation.LwMotion
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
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
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.data.rpc.TxKind

// ======================================================================= send SOL

@Composable
fun SendSol(c: AppController, p: Platform) {
    var to by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    val openScanner = rememberQrScanSheet(c) { to = it; if (c.error != null) c.error = null }
    LaunchedEffect(Unit) { if (c.scanOnOpen) { c.scanOnOpen = false; c.requestCamera { openScanner() } } }
    val w = c.chain.wallet()
    val v = valuation(c)
    val avail = v.lamports
    val parsedLamports = com.lockwallet.app.UserAmount.solOrNull(amount)
    val amountWarning = when {
        amount.isBlank() -> null
        com.lockwallet.app.UserAmount.ambiguous(amount) -> S.AMBIGUOUS_AMOUNT
        parsedLamports == null -> null
        avail != null && parsedLamports > avail -> SS.OVER_BALANCE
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
    Screen(SS.SEND, onBack = { c.home() }, imeAware = true, bottom = {
        ErrorText(c.error)
        if (c.busy) Busy(SS.PREPARING) else Primary(SS.REVIEW, enabled = to.isNotBlank() && amount.isNotBlank(), icon = Ic.SEND, tag = "review") { c.chain.reviewSol(to, amount, max = false) }
    }) {
        val solAvailLine = when {
            c.hideBalance -> SS.HIDDEN_AVAILABLE
            avail != null -> SS.available(Compact.sol(avail, Compact.enabled))
            c.chain.balance is com.lockwallet.app.Loadable.Failed -> SS.BALANCE_OFFLINE
            else -> SS.LOADING_BALANCE
        }
        w?.let {
            FromCard(
                it.name, it.id, "Solana",
                solAvailLine,
                subtitle = if (!c.hideBalance && v.liquidValue != null && v.fiat != null) formatFiat(v.liquidValue, v.fiat) else null,
                photoPath = c.profilePhotoPath(it.id), photoRevision = c.profilePhotoRevision,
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
        AddressField(to, { to = it; if (c.error != null) c.error = null }, "send-to", c, p) { openScanner() }
        FeeSelector(c, to)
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
        Row(Modifier.fillMaxWidth().surface(LwShape.md).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.GLOBE, C.dim, 16.dp); Spacer(Modifier.width(10.dp))
            Text(SS.PUBLIC_NOTE, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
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
            Text(SS.VISIBILITY_TITLE, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Chip(SS.PUBLIC)
            HelpIcon(Help.PRIVACY_RING, 16.dp)
        }
        Body(
            (if (review) SS.VIS_REVIEW
            else SS.VIS_GENERAL) +
                SS.VIS_HINT
        )
    }
}

/** Glass "Public" pill on the send card; a tap explains why a traditional transfer is public. */
@Composable
fun PublicPill() {
    val sheets = LocalSheets.current
    Text(SS.PUBLIC_PILL, color = C.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        modifier = Modifier.clip(CircleShape).background(C.glass).border(1.dp, C.glassBorder, CircleShape)
            .pressable(haptic = Haptic.TICK) {
                sheets.show {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) { Icon(Ic.GLOBE, size = 18.dp) }
                        Spacer(Modifier.width(12.dp))
                        Text(SS.VISIBILITY_TITLE, color = C.text, fontSize = Type.headline, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    }
                    Body(SS.VIS_GENERAL + SS.VIS_HINT)
                    Primary(SS.UNDERSTOOD, tag = "public-info-ok") { sheets.dismiss() }
                }
            }
            .padding(horizontal = 12.dp, vertical = 6.dp).testTag("public-pill"))
}

@Composable
fun FromCard(name: String, id: String, asset: String, balance: String?, subtitle: String? = null,
             photoPath: String? = null, photoRevision: Int = 0, logo: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().surface(LwShape.lg).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            logo(); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                WordSafeText(asset, TextStyle(color = C.text, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Avatar(name, 20.dp, Modifier, photoPath, photoRevision)
                    Text(name, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            PublicPill()
        }
        // Balance on its own full-width line: big or long amounts shrink instead of being cut ("4,20 bi SOL dis…").
        Row(Modifier.fillMaxWidth().clip(LwShape.sm).background(C.surfaceHi).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // The fiat value leads the balance block: it never squeezes the asset title or the account name.
                if (subtitle != null) NumberText(subtitle, C.text, 15.sp, FontWeight.SemiBold, Modifier.fillMaxWidth(), align = TextAlign.Start)
                NumberText(balance ?: SS.LOADING_BALANCE, C.dim, 13.sp, FontWeight.Medium, Modifier.fillMaxWidth(), align = TextAlign.Start)
            }
        }
    }

/** V-02 CTSW: chips never show a bare contact name — the abbreviated address rides along so a swapped or
 *  lookalike book entry cannot masquerade as the trusted label alone. */
internal fun contactChipLabel(name: String, address: String): String =
    name.take(13) + " · " + shortAddress(address)

@Composable
fun AddressField(value: String, onChange: (String) -> Unit, tag: String, c: AppController, p: Platform, label: String = OS.SOLANA_ADDRESS, onScan: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val pv = c.chain.policyVersion
    val contacts = c.chain.policy.contacts().filter { it.kind == com.lockwallet.app.policy.SendPolicy.ContactKind.PUBLIC }
    val match = contacts.firstOrNull { it.address == value }
    val validAddr = value.length >= 32 && com.lockwallet.core.solana.SolanaPublicKey.fromBase58OrNull(value) != null
    val blockedByAllowlist = value.length >= 32 && match == null && c.chain.policy.allowlistOnly && c.wallets.none { it.address.toBase58() == value }
    Column(
        Modifier.fillMaxWidth().surface(LwShape.lg).animateContentSize(Motion.smooth()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(SS.RECIPIENT, modifier = Modifier.weight(1f))
            if (match != null) {
                Chip(contactChipLabel(match.name, match.address), icon = Ic.PERSON)
            } else if (validAddr) {
                Chip(SS.VALID_ADDRESS, icon = Ic.CHECK)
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
                        Chip(OS.PASTE, icon = Ic.PASTE) { p.paste()?.let { onChange(it.trim().take(64)) } }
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
                Text(SS.SAVED_CONTACTS, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                Modifier.fillMaxWidth().surface(LwShape.md).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (match != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.PERSON, C.text, 14.dp); Spacer(Modifier.width(6.dp))
                    Text(SS.contact(match.name), color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                } else Text(SS.CHECK_FULL, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Mono(groupedAddress(value), C.text, 12)
            }
        }
        AnimatedVisibility(
            visible = blockedByAllowlist,
            enter = expandVertically(Motion.smooth()) + fadeIn(Motion.fade(200)),
            exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.fade(140)),
        ) {
            Notice(SS.CONTACTS_ONLY_BLOCK, Ic.LIST_CHECK, Help.ALLOWLIST)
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
        Modifier.fillMaxWidth().surface(LwShape.lg).animateContentSize(Motion.smooth()).padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // The unit sits once, beside the number (no second "SOL" chip in the corner).
            Label(SS.AMOUNT, modifier = Modifier.weight(1f))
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
            Text(if (value.isEmpty()) SS.AMOUNT_HINT else " ", color = C.dim, fontSize = 13.sp)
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
                    Chip(SS.MAX, icon = Ic.BOLT, onClick = onMax)
                    HelpIcon(Help.SEND_MAX, 16.dp)
                }
            }
        }
    }
}

// ======================================================================= review (Transaction Security Analyzer)

@Composable
fun Review(c: AppController) {
    val pt = c.chain.prepared
    val info = c.chain.review
    if (pt == null || info == null) { Screen(SS.REVIEW_TITLE, onBack = { c.home() }) { Body(SS.NOTHING_TO_REVIEW) }; return }
    // A typed tail (new address, Ajustes > Segurança) replaces the tick box: it proves the address was read.
    var ack by remember(pt) { mutableStateOf(info.ackText == null || info.confirmSuffix != null) }
    var typedTail by remember(pt) { mutableStateOf("") }
    val tailOk = info.confirmSuffix == null || typedTail == info.confirmSuffix
    var tech by remember { mutableStateOf(false) }
    val me = pt.intent.wallet
    val v = valuation(c)
    val blocks = pt.blockers.map { TxText.blocker(it) } + pt.analysis.blockers.map { TxText.finding(it) }
    val warns = pt.analysis.warnings.map { TxText.finding(it) } + info.warnings
    Screen(info.title, onBack = { c.chain.cancelReview() }, help = Help.ANALYZER, imeAware = true, bottom = {
        c.chain.notice?.let { ErrorText(it); Secondary(SS.REVIEW_AGAIN) { c.chain.reviewAgain() } }
        ErrorText(c.error)
        if (c.busy) Busy() else {
            if (pt.signable) Primary(SS.SIGN, enabled = ack && tailOk, icon = Ic.LOCK, tag = "sign") { c.chain.authorize() }
            Secondary(SS.CANCEL) { c.chain.cancelReview() }
        }
    }) {
        // Hero: what moves.
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val icon = when (pt.intent.kind) { TxKind.SEND_SOL, TxKind.SEND_TOKEN -> Ic.SEND; TxKind.STAKE_CREATE -> Ic.STAKE; else -> Ic.BOLT }
            if (pt.intent.kind == TxKind.SEND_SOL) SolLogo(56.dp, Modifier.shared("logo-sol")) else
                Box(Modifier.size(56.dp).surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) { Icon(icon, C.text, 26.dp) }
            val amt = pt.intent.amountUnits?.let { u -> pt.intent.decimals?.let { d -> Fmt.units(u, d) } }
            val mint = pt.intent.mint
            val nativeSol = mint == null
            val symbol = mint?.let { c.chain.tokenSymbols[it] }
            val safeSymbol = symbol?.takeIf {
                it.length in 1..12 && it.all { ch -> ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "._-" } &&
                    it.uppercase() !in setOf("SOL", "USDC", "USDT")
            }
            val unit = if (nativeSol) "SOL" else safeSymbol ?: "Token"
            if (amt != null) {
                // Big amounts shrink to one line and switch to compact notation; the exact value is always shown below.
                val shown = pt.intent.amountUnits?.let { u -> pt.intent.decimals?.let { d -> Compact.reviewUnits(u, d, Compact.enabled) } } ?: amt
                FitText("$shown $unit".trim(), C.text, 40.sp, FontWeight.Black, Modifier.fillMaxWidth().testTag("review-amount")
                    .semantics { contentDescription = SS.exactValue(amt, unit) })
                if (shown != amt) Text(SS.exact(amt, unit), color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag("review-amount-exact"))
            }
            if (nativeSol && amt != null && v.price != null) Text(formatFiat(Amounts.toDecimal(pt.intent.amountUnits!!, 9).multiply(v.price), v.fiat!!), color = C.dim, fontSize = 15.sp)
            if (mint != null) Mono(SS.mint(groupedAddress(mint)), C.dim, 11)
            // The one-line summary repeats the amount and a short recipient; only show it when the hero has no amount.
            if (amt == null) Text(pt.intent.summary, color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        pt.intent.counterparty?.let { cp ->
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(if (pt.intent.kind == TxKind.STAKE_CREATE) SS.VALIDATOR else SS.TO, modifier = Modifier.weight(1f))
                    HelpIcon(if (pt.intent.kind == TxKind.STAKE_CREATE) Help.VALIDATOR else Help.FIRST_SEND, 16.dp)
                }
                GroupedAddressLines(cp, C.text, 16)
            }
            val tail = info.confirmSuffix
            if (tail != null && pt.signable) Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(SS.NEW_ADDR_TYPE4, modifier = Modifier.weight(1f))
                    HelpIcon(Help.CONFIRM_NEW, 16.dp)
                }
                Field(typedTail, { typedTail = it.filterNot(Char::isWhitespace).take(4) }, SS.LAST4, tag = "confirm-tail", mono = true,
                    keyboard = androidx.compose.ui.text.input.KeyboardType.Ascii)
                if (typedTail.length == 4 && !tailOk) Text(SS.LAST4_MISMATCH, color = C.down, fontSize = 13.sp)
            }
        }
        Group {
            info.lines.forEach { (k, value) -> DetailLine(k, value) }
            DetailLine(SS.NETWORK_FEE, (pt.feeLamports?.let { Fmt.sol(it) + " SOL" } ?: SS.UNKNOWN_FEE) +
                (pt.feeLamports?.let { f -> v.price?.let { pr -> " · " + formatFiat(Amounts.toDecimal(f, 9).multiply(pr), v.fiat!!) } } ?: ""), Help.NETWORK_FEE)
            DetailLine(SS.NETWORK, "Solana", Help.GENESIS)
            DetailLine(SS.WALLET, groupedAddress(me.toBase58()))
        }
        if (pt.intent.kind == TxKind.SEND_SOL || pt.intent.kind == TxKind.SEND_TOKEN) {
            PrivacyDisclosureCard(review = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Label(SS.WHAT_SIGNED); HelpIcon(Help.ANALYZER, 14.dp) }
        Card {
            pt.analysis.ops.forEach { o ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Ic.CHECK, C.dim, 16.dp, Modifier.padding(top = 2.dp)); Spacer(Modifier.width(10.dp))
                    Text(TxText.op(o, me, c.chain.tokenLabel), color = C.text, fontSize = 15.sp, lineHeight = 21.sp)
                }
            }
        }
        val sim = pt.simulation
        Row(Modifier.fillMaxWidth().surface(LwShape.md).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(when { sim == null -> Ic.INFO; sim.err == null -> Ic.CHECK; else -> Ic.X_CIRCLE }, size = 20.dp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(when { sim == null -> SS.SIM_NONE; sim.err != null -> SS.SIM_FAILED; else -> SS.SIM_OK }, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                // No second "Saldo depois" when the detail list above already states it.
                pt.simulatedPayerLamports?.takeIf { info.lines.none { l -> l.first == SS.BALANCE_AFTER } }?.let { Text(SS.balanceAfter(Fmt.solGrouped(it)), color = C.dim, fontSize = 13.sp) }
                sim?.err?.let { Text(it.take(140), color = C.dim, fontSize = 12.sp) }
            }
            HelpIcon(Help.SIMULATION, 16.dp)
        }
        blocks.forEach { Notice(it, Ic.X_CIRCLE, strong = true) }
        warns.forEach { Notice(it, Ic.WARN) }
        Row(Modifier.clip(CircleShape).pressable(haptic = Haptic.TICK) { tech = !tech }.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (tech) SS.TECH_HIDE else SS.TECH_SHOW, color = C.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            val r by animateFloatAsState(if (tech) 180f else 0f, Motion.bouncy(), label = "chev")
            Spacer(Modifier.width(4.dp)); Icon(Ic.CHEVRON_DOWN, C.dim, 16.dp, Modifier.androidxRotate(r))
        }
        AnimatedVisibility(tech, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
            Card {
                Mono(SS.HASH + pt.messageHash.joinToString("") { "%02x".format(it) }.take(32) + "…", C.dim, 12)
                Mono(SS.validUntil(pt.lastValidBlockHeight.toString()), C.dim, 12)
                Mono(SS.PROGRAMS + (pt.analysis.message?.instructions?.map { TxText.short(pt.analysis.message!!.accountKeys[it.programIndex]) }?.distinct()?.joinToString() ?: "—"), C.dim, 12)
                sim?.logs?.takeLast(10)?.forEach { Mono(it.take(160), C.dim, 11) }
            }
        }
        if (info.ackText != null && info.confirmSuffix == null && pt.signable) AckRow(info.ackText, ack, "ack") { ack = it }
    }
}

private fun Modifier.androidxRotate(deg: Float) = this.rotate(deg)

@Composable
fun DetailLine(k: String, v: String, help: HelpTopic? = null, stacked: Boolean = false, inset: Boolean = true) =
    BoxWithConstraints(Modifier.fillMaxWidth().then(if (inset) Modifier.padding(horizontal = 16.dp, vertical = 12.dp) else Modifier)) {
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
        // [stacked] keeps every row of a block in the same layout, so labels and values share one left edge.
        if (!stacked && need + extra <= constraints.maxWidth) {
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
    Row(Modifier.fillMaxWidth().surface(LwShape.md).pressable(haptic = Haptic.TICK) { onChange(!checked) }.padding(14.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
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
            r.cluster.explorerTx(r.signature)?.let { url -> Secondary(SS.VIEW_EXPLORER, icon = Ic.GLOBE) { p.openUrl(url) } }
            if (r.state == TransactionState.EXPIRED || r.state == TransactionState.FAILED) Primary(SS.REVIEW_AGAIN) { c.chain.reviewAgain() }
            Primary(SS.DONE, tag = "done") { c.home() }
        }
    }) {
        if (r == null) { Body(SS.RECORD_MISSING); return@Screen }
        val ok = r.state == TransactionState.CONFIRMED || r.state == TransactionState.FINALIZED
        val bad = r.state == TransactionState.FAILED || r.state == TransactionState.EXPIRED || r.state == TransactionState.CANCELLED
        LaunchedEffect(ok, bad) { if (ok) h(Haptic.CONFIRM) else if (bad) h(Haptic.REJECT) }
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusOrb(ok, bad)
            Text(when { ok -> SS.ST_SENT; bad -> if (r.state == TransactionState.EXPIRED) SS.ST_NOT_PROCESSED else SS.ST_NOT_DONE; else -> SS.ST_SENDING },
                color = C.text, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Text(r.summary, color = C.dim, fontSize = 15.sp, textAlign = TextAlign.Center)
            Text(TxText.state(r.state), color = C.text, fontSize = 15.sp, modifier = Modifier.testTag("tx-state"))
        }
        val steps = listOf(SS.STEP_SIGNED, SS.STEP_SENT, SS.STEP_CONFIRMED, SS.STEP_FINALIZED)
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
            TransactionState.FAILED -> Notice(S.TX_FAILED + (TxText.failure(r.detail)?.let { " $it" } ?: ""), Ic.X_CIRCLE)
            else -> {}
        }
        Label(SS.SIGNATURE)
        Mono(r.signature, C.dim, 12)
    }
}

/**
 * Pending = orbiting arc (a still quarter arc under reduced motion); done = the arc closes into a full ring and the
 * check (or X) springs in. Monochrome: the outcome is carried by the glyph, not by colour.
 */
@Composable
private fun StatusOrb(ok: Boolean, bad: Boolean) {
    val done = ok || bad
    val spin = if (!done && !Motion.reduced) {
        val t = rememberInfiniteTransition(label = "orb")
        t.animateFloat(0f, 360f, Motion.spin(), label = "spin").value
    } else -90f
    val sweep by animateFloatAsState(if (ok) 360f else if (bad) 0f else 90f, Motion.settle(), label = "orb-sweep")
    val pop = remember { Animatable(0f) }
    LaunchedEffect(ok, bad) { pop.snapTo(0f); if (done) pop.animateTo(1f, Motion.chrome()) }
    val ring = C.text
    val faint = C.faint
    Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(120.dp)) {
            drawCircle(faint, style = Stroke(3.dp.toPx()))
            if (sweep > 0.5f) drawArc(ring, spin, sweep, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        }
        if (done) Box(Modifier.size(96.dp).graphicsLayer { val p = pop.value; scaleX = p; scaleY = p; alpha = p.coerceIn(0f, 1f) }
            .surface(CircleShape, hi = true).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (ok) Ic.CHECK else Ic.CLOSE, C.text, 44.dp)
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

    Screen(SS.CONF_BALANCE, onBack = { c.home() }, help = Help.PRIVACY_RING, imeAware = true, bottom = {
        ErrorText(c.error)
        if (prepared != null && review != null) {
            if (c.busy) Busy(SS.VERIFYING_OP) else {
                Primary(SS.AUTH_PIN, enabled = ack && tailOk, icon = Ic.LOCK, tag = "privacy-authorize") {
                    c.chain.authorizePrivacy()
                }
                Secondary(SS.CANCEL_REVIEW, tag = "privacy-cancel-review") {
                    c.chain.cancelPrivacyReview()
                }
            }
        } else {
            if (c.busy) Busy(SS.QUERYING_CONF) else {
                Primary(
                    SS.PREPARE_REVIEW,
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
                Secondary(SS.REFRESH_BALANCE, icon = Ic.BOLT, tag = "privacy-refresh") {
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
                Text(SS.AVAILABLE_CAPS, color = C.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
                    if (c.hideBalance) SS.BALANCE_HIDDEN
                    else if (c.chain.privacyUtxoCount != null) SS.BALANCE_SYNCED
                    else SS.AWAITING_SYNC,
                    color = C.dim,
                    fontSize = 12.sp,
                )
            }
        }
        if (address != null) {
            Card(padding = 14.dp) {
                Label(SS.RECEIVE_ADDR)
                Mono(groupedAddress(address), C.text, 12, Modifier.fillMaxWidth())
            }
            Secondary(SS.COPY_CONF_ADDR, icon = Ic.COPY, tag = "privacy-copy-address") {
                p.copyAddress(address)
            }
        }

        if (prepared != null && review != null) {
            Group(SS.OP_REVIEW) {
                val title = when (review.operation) {
                    "deposit_sol" -> SS.OP_DEPOSIT
                    "transfer_sol" -> SS.OP_TRANSFER
                    else -> SS.OP_WITHDRAW
                }
                Text(title, color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                DetailLine(SS.AMOUNT, Fmt.sol(review.amountLamports) + " SOL")
                DetailLine(SS.VISIBILITY, review.visibility)
                if (review.counterparty.isNotBlank()) {
                    PrivacyReviewAddress(
                        if (review.operation == "deposit_sol") SS.SOURCE_WALLET else SS.EMBEDDED_PUBLIC,
                        review.counterparty,
                    )
                }
                review.shieldedCounterparty?.let { fullShielded ->
                    PrivacyReviewAddress(SS.FULL_IDENTITY, fullShielded)
                }
                // The destination exactly as typed (shielded address for private transfers): the only form the
                // user can compare against what they pasted; the derived public address is not comparable by eye.
                review.typedCounterparty?.takeIf { it != review.shieldedCounterparty }?.let { typed ->
                    PrivacyReviewAddress(
                        if (review.operation == "transfer_sol") SS.TYPED_DEST_CHECK else SS.TYPED_DEST,
                        typed,
                    )
                }
                DetailLine(SS.EST_FEE, Fmt.sol(prepared.feeLamports) + " SOL")
                DetailLine(SS.VALID_UNTIL_BLOCK, review.lastValidBlockHeight.toString())
                if (review.operation == "withdraw_sol" && c.wallets.none { it.address.toBase58() == review.counterparty }) {
                    Notice(
                        SS.WARN_THIRD_PARTY,
                        Ic.WARN,
                        strong = true,
                    )
                }
                Notice(
                    when (review.operation) {
                        "deposit_sol" -> SS.NOTE_DEPOSIT
                        "transfer_sol" -> SS.NOTE_TRANSFER
                        else -> SS.NOTE_WITHDRAW
                    },
                    Ic.INFO,
                    Help.PRIVACY_RING,
                )
                // V-17 WDLQ: lookalike warning (and any other destination warning) on the withdrawal path.
                review.warnings.forEach { Notice(it, Ic.WARN) }
                val tail = review.confirmSuffix
                if (tail != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(SS.NEW_ADDR_TYPE4, modifier = Modifier.weight(1f))
                        HelpIcon(Help.CONFIRM_NEW, 16.dp)
                    }
                    Field(typedTail, { typedTail = it.filterNot(Char::isWhitespace).take(4) }, SS.LAST4, tag = "privacy-confirm-tail", mono = true,
                        keyboard = KeyboardType.Ascii)
                    if (typedTail.length == 4 && !tailOk) Text(SS.LAST4_MISMATCH, color = C.down, fontSize = 13.sp)
                }
                review.ackText?.takeIf { review.confirmSuffix == null }?.let { ackText -> AckRow(ackText, ack, "privacy-ack") { checked -> ack = checked } }
            }
            if (!tailOk || !ack) Notice(SS.CONFIRM_DEST, Ic.LOCK, strong = true)
        } else {
            Group(SS.OPERATION) {
                Segmented(listOf(SS.DEPOSIT, SS.TRANSFER, SS.WITHDRAW), action) {
                    action = it
                    recipient = ""
                }
                when (action) {
                    0 -> Notice(
                        SS.DEPOSIT_NOTE_SHORT,
                        Ic.ARROW_DOWN,
                        Help.PRIVACY_RING,
                    )
                    1 -> {
                        Notice(
                            SS.TRANSFER_NOTE_SHORT,
                            Ic.LOCK,
                            Help.PRIVACY_RING,
                        )
                        Field(
                            recipient,
                            { recipient = it.filterNot(Char::isWhitespace).take(180) },
                            SS.SHIELDED_DEST,
                            tag = "privacy-recipient",
                            mono = true,
                            keyboard = KeyboardType.Ascii,
                        )
                    }
                    else -> {
                        Notice(
                            SS.WITHDRAW_NOTE_SHORT,
                            Ic.ARROW_UP,
                            Help.PRIVACY_RING,
                        )
                        Field(
                            recipient,
                            { recipient = it.filterNot(Char::isWhitespace).take(64) },
                            SS.DEST_SOLANA,
                            tag = "privacy-withdraw-recipient",
                            mono = true,
                            keyboard = KeyboardType.Ascii,
                        )
                        c.chain.wallet()?.address?.toBase58()?.let { me ->
                            if (recipient != me) Chip(SS.THIS_WALLET, Modifier.testTag("privacy-withdraw-self"), icon = Ic.WALLET) { recipient = me }
                        }
                    }
                }
                AmountEntry(amount, { amount = it }, "SOL", "privacy-amount", onMax = null)
            }
        }

    }
}
