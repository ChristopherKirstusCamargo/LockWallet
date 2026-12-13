package com.lockwallet.app.ui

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
import com.lockwallet.app.ui.foundation.HeroDisc
import com.lockwallet.app.ui.foundation.StatusPill
import com.lockwallet.app.ui.foundation.SectionCaption
import com.lockwallet.app.ui.foundation.QuietEmpty
import com.lockwallet.app.ui.foundation.AvatarDivider
import com.lockwallet.app.AppController
import com.lockwallet.app.AuthPurpose
import com.lockwallet.app.PolicyChange
import com.lockwallet.app.Screen
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.custody.local.api.CustodyProviderId
import com.lockwallet.data.rpc.Cluster

private fun whenText(ms: Long): String = I18n.formatDateTime(ms)

// ======================================================================= Privado tab (Solana Privacy Rings)

/**
 * Confidential balance hub (Solana Privacy Rings, Default Ring, via the user's own Helius endpoint). Explains what is
 * and is not hidden, holds the dedicated endpoint (validated, fail-closed; ADR 0026) and opens the PIN-gated session.
 */
@Composable
fun PrivacyTab(c: AppController) {
    val w = c.chain.wallet()
    val mainnet = c.chain.config.cluster == Cluster.MAINNET
    val eligible = w != null && w.provider == CustodyProviderId.LOCAL_SECURE && mainnet
    val configured = c.prefs.customSpr
    var spr by remember { mutableStateOf("") }
    var currentHost by remember { mutableStateOf(c.prefs.sprEndpoint?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: "") }
    LaunchedEffect(c.chain.notice, c.error) {
        currentHost = c.prefs.sprEndpoint?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: ""
        if (c.prefs.sprEndpoint != null) spr = ""
    }

    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Title(PR.PRIVATE, Modifier.weight(1f))
        HelpIcon(Help.PRIVACY_RING, 20.dp)
    }

    val ready = eligible && configured
    // Hero flat on the canvas (no boxed card): dark disc, title, one calm paragraph, an outlined status pill.
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).testTag("privacy-hero"), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HeroDisc(Ic.RINGS, 64.dp)
        SpacerH(2.dp)
        Text(SS.CONF_BALANCE, color = C.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(PR.HERO_SUB,
            color = C.dim, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
        StatusPill(
            when {
                w == null -> PR.NO_WALLET
                !mainnet -> PR.MAINNET_ONLY
                !eligible -> PR.NOT_ELIGIBLE
                !configured -> PR.SETUP_PENDING
                else -> PR.READY
            },
            icon = if (ready) Ic.CHECK else Ic.INFO,
            modifier = Modifier.testTag("privacy-status"),
        )
    }
    if (ready) {
        Primary(PR.OPEN_CONF, icon = Ic.LOCK, tag = "privacy-open") {
            c.error = null; c.chain.notice = null; c.chain.enterPrivacy()
        }
    }

    Box(Modifier.fillMaxWidth().testTag("privacy-visibility")) { Group(PR.WHAT_VISIBLE, Help.PRIVACY_RING) {
        VisibilityRow(Ic.ARROW_DOWN, PR.DEPOSIT, PR.DEPOSIT_VIS)
        Divider()
        VisibilityRow(Ic.RINGS, SS.OP_TRANSFER, PR.TRANSFER_VIS)
        Divider()
        VisibilityRow(Ic.ARROW_UP, PR.WITHDRAWAL, PR.WITHDRAW_VIS)
    } }

    Box(Modifier.fillMaxWidth().testTag("privacy-helius")) { Group(PR.HELIUS) {
        val endpointLabel = tr(
            "Endpoint", "服务地址", "सेवा का पता", "URL del servicio", "عنوان الخدمة",
            "Adresse du service", "সেবার ঠিকানা", "URL do serviço", "URL layanan", "سروس کا پتہ",
        )
        ListRow(endpointLabel, Ic.LINK, value = if (currentHost.isNotBlank()) currentHost else PR.NOT_SET, chevron = false, tag = "spr-status")
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(spr, { spr = it.trim().take(512) }, if (configured) PR.REPLACE_URL else PR.URL_FIELD,
                keyboard = KeyboardType.Uri, mono = true, secret = true, tag = "spr-field")
            Text(PR.URL_HELP,
                color = C.dim, fontSize = 13.sp, lineHeight = 18.sp)
            c.chain.notice?.let { Notice(it, Ic.INFO) }
            ErrorText(c.error)
            if (c.busy) Busy(PR.CHECKING) else {
                // One white CTA per screen: once the session can be opened, saving a replacement URL is secondary.
                if (ready) Secondary(PR.TEST_SAVE, enabled = spr.isNotBlank(), tag = "spr-save") { c.chain.saveSprEndpoint(spr) }
                else Primary(PR.TEST_SAVE, enabled = spr.isNotBlank(), tag = "spr-save") { c.chain.saveSprEndpoint(spr) }
                if (currentHost.isNotBlank()) Secondary(PR.REMOVE_ENDPOINT, tag = "spr-remove") { c.chain.resetSprEndpoint() }
            }
        }
    }
    }
}

@Composable
private fun VisibilityRow(ic: Ic, title: String, sub: String) =
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) { Icon(ic, size = 20.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }

// ======================================================================= Settings > Security > Send protections

/** Optional send protections, one block. Tightening is immediate; loosening asks for the PIN and waits 24 h. */
@Composable
fun SendProtectionsGroup(c: AppController) {
    val sheets = LocalSheets.current
    @Suppress("UNUSED_VARIABLE") val v = c.chain.policyVersion // re-read on change
    val pol = c.chain.policy
    val pending = pol.pending()
    LaunchedEffect(Unit) { c.chain.settlePolicy() }
    Group(PR.SEND_PROTECTIONS, Help.ALLOWLIST) {
        ListRow(PR.CONTACTS, Ic.CONTACTS, value = pol.contacts().size.toString(), help = Help.CONTACTS, tag = "contacts") { c.error = null; c.go(Screen.Contacts) }
        Divider()
        ToggleRow(PR.CONTACTS_ONLY, pol.allowlistOnly, Ic.LIST_CHECK, help = Help.ALLOWLIST, tag = "allowlist-toggle") { on ->
            if (on) c.chain.enableAllowlist() else c.go(Screen.Authorize(AuthPurpose.LoosenPolicy(PolicyChange.AllowlistOff)))
        }
        Divider()
        val lim = pol.dailyLimitLamports
        ListRow(PR.DAILY_LIMIT, Ic.GAUGE, value = if (lim > 0L) Fmt.sol(lim) + " SOL" else PR.OFF, help = Help.DAILY_LIMIT, tag = "daily-limit") {
            c.error = null; sheets.show { DailyLimitSheet(c) }
        }
        Divider()
        ToggleRow(PR.CONFIRM_NEW, pol.confirmNewAddress, Ic.CHECK, help = Help.CONFIRM_NEW, tag = "confirm-new-toggle") { on ->
            c.chain.setConfirmNewAddress(on)
        }
        Divider()
        ListRow(PR.PIN_EVERY, Ic.KEY, value = PR.ALWAYS, chevron = false, help = Help.PIN, tag = "pin-every-send")
        if (pending != null) {
            Divider()
            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("policy-pending"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val what = when (pending.kind) {
                    SendPolicy.Kind.ALLOWLIST_OFF -> PR.TURN_OFF_ALLOWLIST
                    SendPolicy.Kind.LIMIT_CHANGE -> if (pending.value > 0L) PR.limitTo(Fmt.sol(pending.value)) else PR.TURN_OFF_LIMIT
                }
                Notice(PR.scheduled(what, whenText(pending.effectiveAtMs)), Ic.CLOCK, Help.DAILY_LIMIT)
                Secondary(PR.CANCEL_SCHEDULED, tag = "policy-cancel") { c.chain.cancelPolicyChange() }
            }
        }
    }
}

@Composable
private fun DailyLimitSheet(c: AppController) {
    val sheets = LocalSheets.current
    val cur = c.chain.policy.dailyLimitLamports
    var text by remember { mutableStateOf("") }
    Text(PR.DAILY_LIMIT, color = C.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Body(PR.LIMIT_HELP)
    Card(padding = 16.dp) {
        DetailLine(PR.CURRENT, if (cur > 0L) Fmt.sol(cur) + " SOL" else PR.OFF)
    }
    AmountEntry(text, { text = it }, "SOL", "limit-amount", onMax = null)
    ErrorText(c.error)
    if (c.busy) Busy() else {
        Primary(PR.SAVE_LIMIT, enabled = text.isNotBlank(), tag = "limit-save") { c.chain.requestDailyLimit(text); sheets.dismiss() }
        if (cur > 0L) Secondary(PR.LIMIT_OFF, tag = "limit-off") { c.chain.requestDailyLimit(""); sheets.dismiss() }
    }
}

// ======================================================================= contacts

@Composable
fun ContactsScreen(c: AppController, p: Platform) {
    @Suppress("UNUSED_VARIABLE") val v = c.chain.policyVersion
    val sheets = LocalSheets.current
    val pol = c.chain.policy
    val list = pol.contacts().sortedBy { it.name.lowercase() }
    Screen(PR.CONTACTS, onBack = { c.error = null; c.home() }, help = Help.CONTACTS, bottom = {
        ErrorText(c.error)
        Primary(PR.ADD_CONTACT, icon = Ic.PLUS, tag = "contact-add") { c.error = null; sheets.show { ContactSheet(c, p, null) } }
    }) {
        if (pol.allowlistOnly) Notice(PR.ALLOWLIST_NOTE, Ic.LIST_CHECK, Help.ALLOWLIST)
        if (list.isEmpty()) {
            QuietEmpty(Ic.CONTACTS, PR.NO_CONTACTS, PR.NO_CONTACTS_SUB, Modifier.padding(top = 96.dp))
        } else {
            SectionCaption(PR.contacts(list.size))
            Column(Modifier.fillMaxWidth().surface()) {
                list.forEachIndexed { i, ct ->
                    if (i > 0) AvatarDivider()
                    ContactRow(ct) { c.error = null; sheets.show { ContactSheet(c, p, ct) } }
                }
            }
        }
    }
}

/** Contact row: initials avatar, name, short address (+ "Shielded" for confidential addresses), chevron. */
@Composable
private fun ContactRow(ct: SendPolicy.Contact, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().pressable(haptic = Haptic.TICK, pressScale = 0.985f) { onClick() }.testTag("contact-${ct.name}")
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TokenAvatar(nameInitials(ct.name), 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(ct.name, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val shielded = ct.kind == SendPolicy.ContactKind.SHIELDED
                if (shielded) { Icon(Ic.RINGS, C.dim, 13.dp); Spacer(Modifier.width(4.dp)) }
                val address = shortAddress(ct.address)
                val shieldedLabel = tr(
                    "Shielded", "受保护", "शील्डेड", "Protegida", "محمي",
                    "Protégée", "সুরক্ষিত", "Protegido", "Terlindungi", "محفوظ",
                )
                Text(if (shielded) "$address · $shieldedLabel" else address,
                    color = C.dim, fontSize = 13.sp, maxLines = 1, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
            }
        }
        Icon(Ic.CHEVRON, C.dim, 16.dp)
    }

@Composable
private fun ContactSheet(c: AppController, p: Platform, existing: SendPolicy.Contact?) {
    val sheets = LocalSheets.current
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var address by remember { mutableStateOf(existing?.address ?: "") }
    Text(if (existing == null) PR.NEW_CONTACT else PR.CONTACT, color = C.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Field(name, { name = it.take(SendPolicy.MAX_NAME) }, PR.NAME, tag = "contact-name")
    if (existing == null) {
        Field(address, { address = it.filterNot(Char::isWhitespace).take(180) }, PR.ADDR_FIELD, tag = "contact-address", mono = true, keyboard = KeyboardType.Ascii)
        Body(PR.ADDR_HELP)
    } else {
        Card(padding = 14.dp) { Label(PR.ADDRESS); Mono(groupedAddress(existing.address), C.text, 13, Modifier.fillMaxWidth()) }
        Secondary(PR.COPY_ADDRESS, icon = Ic.COPY) { p.copyAddress(existing.address) }
    }
    ErrorText(c.error)
    if (c.busy) Busy() else if (existing == null) {
        // V-02 CTSW: creating/editing contacts goes through the PIN (the book is a send protection).
        Primary(PR.SAVE_CONTACT, enabled = name.isNotBlank() && address.isNotBlank(), tag = "contact-save") {
            c.chain.requestAddContact(address, name); sheets.dismiss()
        }
    } else {
        Primary(PR.SAVE_NAME, enabled = name.isNotBlank() && name != existing.name, tag = "contact-rename") { c.chain.requestRenameContact(existing.address, name); sheets.dismiss() }
        Secondary(PR.DELETE_CONTACT, icon = Ic.TRASH, tag = "contact-delete") { c.chain.requestRemoveContact(existing.address); sheets.dismiss() }
    }
}
