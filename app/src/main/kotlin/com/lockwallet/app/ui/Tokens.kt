package com.lockwallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.Loadable
import com.lockwallet.app.Screen
import com.lockwallet.core.solana.Amounts
import com.lockwallet.data.rpc.TokenHolding
import com.lockwallet.app.ui.foundation.HeroNumberText
import com.lockwallet.app.ui.foundation.QuietToggleRow

/**
 * Token logos are never fetched (a logo URL comes from the token creator: fetching it would leak the user's IP and
 * holdings to an arbitrary server). Tasteful monochrome initials instead.
 */
@Composable
fun TokenAvatar(label: String, size: Dp = 44.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(CircleShape).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) {
        Text(label.filter { it.isLetterOrDigit() }.take(2).uppercase().ifEmpty { "?" }, color = C.text, fontSize = (size.value * 0.34f).sp, fontWeight = FontWeight.Bold)
    }

/**
 * Display units of a holding. When the mint cannot be read its decimals are unknown, so the raw base-unit
 * count must never be shown as if it were the token amount (M-53: 1.500.000 base units of a 6-decimal token
 * would read as "1500000", ~10^6x the real value). "—" marks the value unavailable; the row already explains
 * that the mint is unreadable, and sending is blocked while `mint == null`.
 */
internal fun displayUnitsOf(amount: Long, decimals: Int?, compact: Boolean): String =
    decimals?.let { if (compact) Compact.units(amount, it, Compact.enabled) else Fmt.units(amount, it) } ?: "—"

/** Display amount of a holding (see [displayUnitsOf]). */
internal fun displayAmountOf(h: TokenHolding, compact: Boolean): String = displayUnitsOf(h.state.amount, h.mint?.decimals, compact)

/** True when the display amount was compacted ("1,25 mi") and the exact value is not what is shown (L-84). */
internal fun isCompacted(h: TokenHolding): Boolean =
    Compact.enabled && (h.mint?.let { Compact.short(Amounts.toDecimal(h.state.amount, it.decimals)) != null } ?: false)

/** Exact amount (used to fill "Máx"; never compact). */
private fun amountOf(h: TokenHolding) = displayAmountOf(h, compact = false)
/** Amount for display: compact from one million units up when "Valores grandes" is compact. */
private fun shownAmountOf(h: TokenHolding) = displayAmountOf(h, compact = true)

@Composable
fun TokenRows(c: AppController) {
    val st = c.chain.tokens
    val all = when (st) { is Loadable.Ready -> st.value; is Loadable.Failed -> st.last ?: emptyList(); else -> emptyList() }
    var showHidden by remember { mutableStateOf(false) }
    val visible = all.filter { showHidden || it.state.mint.toBase58() !in c.chain.hidden }
    if (st is Loadable.Loading && all.isEmpty()) { Box(Modifier.padding(horizontal = 12.dp)) { SkeletonRow() } }
    visible.forEach { h ->
        val name = c.chain.tokenName(h)
        val sub = when {
            !h.verdict.allowed -> "bloqueado pela política"
            h.state.frozen -> "congelado"
            h.symbol != null || h.name != null -> "nome não verificado"
            else -> "sem nome"
        }
        AssetRow(logo = { TokenAvatar(name, modifier = Modifier.shared("logo-${h.account.toBase58()}")) }, name = name,
            sub = if (c.hideBalance) "••••" else "${shownAmountOf(h)} · $sub", right = "", change = null, tag = "token-${h.account.toBase58().take(8)}") {
            c.error = null; c.go(Screen.Token(h.account.toBase58()))
        }
    }
    val nHidden = all.count { it.state.mint.toBase58() in c.chain.hidden }
    if (nHidden > 0) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction(if (showHidden) "Esconder ocultos" else "Mostrar ocultos ($nHidden)", color = C.dim) { showHidden = !showHidden }
        HelpIcon(Help.HIDDEN_TOKENS, 16.dp)
    }
    if (st is Loadable.Failed) Text("Sem conexão", color = C.dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
}

@Composable
fun TokenScreen(c: AppController, p: Platform, account: String) {
    val h = c.chain.holding(account)
    Screen("Token", onBack = { c.home() }, bottom = {
        if (h != null) {
            ErrorText(c.error)
            if (c.busy) Busy() else {
                if (h.sendable) Primary("Enviar", icon = Ic.SEND, tag = "token-send") { c.error = null; c.go(Screen.Send(account)) }
                if (h.closable && (h.state.amount == 0L || h.state.isNative)) Secondary("Fechar conta e recuperar depósito") { c.chain.reviewClose(account) }
            }
        }
    }) {
        if (h == null) { Body(S.TOKEN_GONE); return@Screen }
        val name = c.chain.tokenName(h)
        val mint = h.state.mint.toBase58()
        val unnamed = h.name == null && h.symbol == null
        // Symbol (when the token has one) rides with the amount as its unit — "9,00 tri ABC" — and is never repeated
        // in the line below. Names are unverified: they stay dim, with the help icon that says so.
        val unit = h.symbol?.trim()?.takeIf { it.isNotEmpty() }?.take(12)
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TokenAvatar(name, 64.dp, Modifier.shared("logo-$account"))
            SpacerH(4.dp)
            // Hero amount: single-node HeroNumberText, like BalanceHero — not the per-glyph
            // AnimatedNumber, which is for inline values only.
            HeroNumberText(if (c.hideBalance) "••••" else shownAmountOf(h) + (unit?.let { " $it" } ?: ""), C.text, C.dim,
                Modifier.fillMaxWidth(), maxSize = 40.sp, minSize = 9.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            // L-84: a compact hero ("1,25 mi") understates the holding; show the exact value underneath whenever
            // compaction changed it, mirroring the Review screen. Nothing to add when the mint is unreadable
            // (both render "—") or when compaction is off.
            if (!c.hideBalance && isCompacted(h)) Text("Exato: ${amountOf(h)}" + (unit?.let { " $it" } ?: ""),
                color = C.dim, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                val line = when {
                    unnamed -> "Token sem nome"
                    h.name != null && h.name != h.symbol -> h.name!!
                    else -> "Nome não verificado"
                }
                Text(line, color = C.dim, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (!unnamed) HelpIcon(Help.UNVERIFIED_NAME, 16.dp)
            }
        }
        Group("Segurança do token", Help.TOKEN_POLICY) {
            if (h.verdict.allowed) ListRow("Aprovado pela política", Ic.CHECK, "Sem recursos arriscados", chevron = false)
            else h.verdict.reasons.forEach { ListRow(it, Ic.X_CIRCLE, chevron = false) }
            if (h.mint?.freezeAuthority != null) { Divider(); ListRow("Emissor pode congelar", Ic.WARN, help = Help.FREEZE, chevron = false) }
            if (h.mint?.mintAuthority != null) { Divider(); ListRow("Emissor pode criar mais", Ic.WARN, help = Help.MINT_AUTH, chevron = false) }
            if (h.state.delegate != null) {
                Divider()
                val delAmt = displayUnitsOf(h.state.delegatedAmount, h.mint?.decimals, Compact.enabled)
                ListRow(
                    "Há um delegado",
                    Ic.WARN,
                    if (c.hideBalance) "Pode mover até ••••" else "Pode mover até $delAmt",
                    help = Help.DELEGATE,
                    chevron = false,
                )
            }
            if (h.state.frozen) { Divider(); ListRow("Sua conta está congelada", Ic.LOCK, help = Help.FREEZE, chevron = false) }
            if (h.state.isNative) { Divider(); ListRow("SOL embrulhado", Ic.COIN, "Fechar a conta devolve o SOL", chevron = false) }
        }
        Group("Detalhes") {
            ListRow("Endereço do token", Ic.LINK, shortAddress(mint), chevron = false,
                trailing = { Icon(Ic.COPY, C.dim, 18.dp) }) { p.copyAddress(mint) }
            Divider()
            ListRow("Padrão", Ic.CHIP, TxText.program(h.program) + " · ${h.mint?.decimals ?: "?"} casas decimais", chevron = false)
            Divider()
            val hid = mint in c.chain.hidden
            QuietToggleRow("Ocultar da lista", hid, Ic.EYE_OFF, help = Help.HIDDEN_TOKENS) { c.chain.setHidden(mint, it) }
            c.chain.config.cluster.explorerAddress(mint)?.let { url -> Divider(); ListRow("Ver no explorador", Ic.GLOBE, help = Help.EXPLORER) { p.openUrl(url) } }
        }
        if (h.closable && (h.state.amount == 0L || h.state.isNative)) Row(verticalAlignment = Alignment.CenterVertically) {
            Body(if (h.state.amount == 0L) "Conta vazia" else "Fechar conta desembrulha o SOL")
            HelpIcon(Help.CLOSE_TOKEN, 16.dp)
        }
    }
}

@Composable
fun SendToken(c: AppController, p: Platform, account: String) {
    @Suppress("UNUSED_VARIABLE") val pv = c.chain.policyVersion
    val sheets = LocalSheets.current
    val h = c.chain.holding(account)
    var to by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    val name = h?.let { c.chain.tokenName(it) } ?: "token"
    val mintDecimals = h?.mint?.decimals
    val parsedUnits = if (mintDecimals != null && amount.isNotBlank()) runCatching { com.lockwallet.app.UserAmount.units(amount, mintDecimals) }.getOrNull() else null
    val warning = when {
        amount.isBlank() -> null
        com.lockwallet.app.UserAmount.ambiguous(amount) -> S.AMBIGUOUS_AMOUNT
        h != null && parsedUnits != null && parsedUnits > h.state.amount -> "Acima do saldo disponível."
        else -> null
    }
    val quickActions: List<Pair<String, () -> Unit>> = if (h != null && mintDecimals != null && h.state.amount >= 4L && !c.hideBalance) {
        listOf(
            "25%" to { amount = Fmt.units(Amounts.percentFloor(h.state.amount, 25), mintDecimals) },
            "50%" to { amount = Fmt.units(Amounts.percentFloor(h.state.amount, 50), mintDecimals) },
            "75%" to { amount = Fmt.units(Amounts.percentFloor(h.state.amount, 75), mintDecimals) },
        )
    } else emptyList()
    Screen("Enviar $name", onBack = { c.go(Screen.Token(account)) }, imeAware = true, bottom = {
        ErrorText(c.error)
        if (c.busy) Busy("Preparando e testando…") else Primary("Revisar", enabled = to.isNotBlank() && amount.isNotBlank(), icon = Ic.SEND, tag = "review") { c.chain.reviewToken(account, to, amount) }
    }) {
        if (h == null || h.mint == null) { Body(S.TOKEN_GONE); return@Screen }
        c.chain.wallet()?.let { w ->
            FromCard(w.name, w.id, name, if (c.hideBalance) "•••• disponíveis" else "${shownAmountOf(h)} disponíveis") {
                TokenAvatar(name, 42.dp, Modifier.shared("logo-$account"))
            }
        }
        AmountEntry(
            value = amount,
            onChange = { amount = it; if (c.error != null) c.error = null },
            unit = h.symbol?.take(8) ?: "",
            tag = "token-amount",
            warning = warning,
            quickActions = quickActions,
            onMax = { amount = amountOf(h) },
        )
        AddressField(to, { to = it; if (c.error != null) c.error = null }, "token-to", c, p, "Carteira de destino") { scanning = true }
        if (scanning) QrScanner(onAddress = { to = it; scanning = false }, onMessage = { c.error = it; scanning = false }, onClose = { scanning = false })
        // M-15: the SOL daily limit never covered token sends. While it is on, this mint has its own daily
        // cap in native units; with no cap set, the send is blocked. Set it here, on this token's screen.
        if (h != null && mintDecimals != null && c.chain.policy.dailyLimitLamports > 0L) {
            val mint = h.state.mint.toBase58()
            val pol = c.chain.policy
            val cap = pol.dailyTokenLimitUnits(mint)
            val pend = pol.tokenPending(mint)
            Group("Limite diário do token", Help.DAILY_LIMIT) {
                ListRow(
                    "Limite diário de $name", Ic.GAUGE,
                    value = when {
                        pend != null -> "Vale em 24 h"
                        cap > 0L -> Fmt.units(cap, mintDecimals)
                        else -> "Não definido"
                    },
                    help = Help.DAILY_LIMIT, tag = "token-daily-limit",
                ) { sheets.show { TokenLimitSheet(c, mint, name, mintDecimals) } }
            }
        }
        PrivacyDisclosureCard()
        Row(verticalAlignment = Alignment.CenterVertically) { Body("Conta de token", modifier = Modifier.weight(1f)); HelpIcon(Help.ATA, 16.dp) }
    }
}

/** M-15: per-mint daily token cap, in native token units. Mirrors the SOL DailyLimitSheet. */
@Composable
private fun TokenLimitSheet(c: AppController, mint: String, name: String, decimals: Int) {
    val sheets = LocalSheets.current
    val cur = c.chain.policy.dailyTokenLimitUnits(mint)
    var text by remember { mutableStateOf("") }
    Text("Limite diário do token", color = C.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Body("Máximo deste token que pode sair em 24 horas corridas, em unidades do token. O limite diário em SOL nunca cobre envios de token. Diminuir ou remover vale na hora. Definir ou aumentar pede o PIN e vale 24 h depois. Sem limite definido, o envio deste token é bloqueado enquanto o limite diário em SOL estiver ativo.")
    Card(padding = 16.dp) {
        DetailLine("Atual", if (cur > 0L) Fmt.units(cur, decimals) + " $name" else "Não definido")
    }
    AmountEntry(text, { text = it }, name.take(8), "token-limit-amount", onMax = null)
    ErrorText(c.error)
    if (c.busy) Busy() else {
        Primary("Salvar limite", enabled = text.isNotBlank(), tag = "token-limit-save") { c.chain.requestTokenLimit(mint, text, decimals); sheets.dismiss() }
        if (cur > 0L) Secondary("Remover limite", tag = "token-limit-off") { c.chain.requestTokenLimit(mint, "", decimals); sheets.dismiss() }
    }
}
