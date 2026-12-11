@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.lockwallet.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.key
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.graphics.graphicsLayer
import com.lockwallet.app.Curated
import com.lockwallet.app.CuratedStatus
import com.lockwallet.app.CuratedView
import com.lockwallet.app.VALIDATORS_TTL_MS
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lockwallet.app.ui.foundation.HeroDisc
import com.lockwallet.app.ui.foundation.HeroNumberText
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.app.ui.foundation.SectionCaption
import com.lockwallet.app.ui.foundation.QuietEmpty
import com.lockwallet.app.ui.foundation.AvatarDivider
import com.lockwallet.app.ui.foundation.Stat
import com.lockwallet.app.ui.foundation.StatGrid
import com.lockwallet.app.AppController
import com.lockwallet.app.Loadable
import com.lockwallet.app.Screen
import com.lockwallet.app.Tab
import com.lockwallet.app.valueOrNull
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.state.StakeLifecycle
import com.lockwallet.data.rpc.StakeView
import com.lockwallet.data.rpc.ValidatorInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun StakeTab(c: AppController, p: Platform) {
    LaunchedEffect(c.foreground, c.chain.wallet()?.id, c.chain.config) {
        if (!c.foreground) return@LaunchedEffect
        while (isActive) { c.chain.safely { c.chain.refreshStakes() }; delay(30_000) }
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) { Title("Stake", Modifier.weight(1f)); HelpIcon(Help.STAKE, 20.dp) }
    val w = c.chain.wallet()
    if (w == null) { Card { Body(S.NO_WALLET, C.text) }; return }
    val st = c.chain.stakes
    val data = st.valueOrNull()
    val list = data?.first.orEmpty()
    val v = valuation(c)
    // Hero: flat on the canvas and left-aligned like the Home balance (caption → figure → fiat), no boxed card.
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("stake-hero"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(SK.TOTAL, color = C.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        if (data == null && st !is Loadable.Failed) Skeleton(Modifier.size(180.dp, 44.dp))
        else if (data == null) {
            Text("—", color = C.text, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Text(TK.OFFLINE, color = C.dim, fontSize = 15.sp)
        } else {
            val total = list.sumOf { it.lamports }
            // Hero amount: single-node HeroNumberText, like BalanceHero — not the per-glyph
            // AnimatedNumber, which is for inline values only.
            HeroNumberText(if (c.hideBalance) "••••" else Compact.sol(total, Compact.enabled), C.text, C.dim,
                Modifier.fillMaxWidth(), maxSize = 40.sp, minSize = 9.sp, weight = FontWeight.Bold, align = TextAlign.Start)
            if (!c.hideBalance) v.price?.let { pr -> AnimatedNumber(formatFiat(Amounts.toDecimal(total, 9).multiply(pr), v.fiat!!), 15, C.dim, FontWeight.Normal, Modifier.fillMaxWidth(), Alignment.CenterStart) }
        }
    }
    if (st is Loadable.Failed && data != null) Text(SK.OFFLINE_LAST, color = C.dim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
    // Epoch: one quiet strip (label · progress · percent), thin bar, no second card.
    data?.second?.let { ep ->
        val frac = if (ep.slotsInEpoch > 0) (ep.slotIndex.toBigDecimal().divide(ep.slotsInEpoch.toBigDecimal(), 4, java.math.RoundingMode.DOWN)).toFloat() else 0f
        val anim by animateFloatAsState(frac, LwMotion.settle(), label = "epoch")
        Column(Modifier.fillMaxWidth().surface().padding(horizontal = 16.dp, vertical = 14.dp).testTag("stake-epoch"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(SK.epoch(ep.epoch.toString()), color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold); HelpIcon(Help.EPOCH, 14.dp)
                Spacer(Modifier.weight(1f))
                WordSafeText(SK.epochDone((frac * 100).toInt()), TextStyle(color = C.dim, fontSize = 13.sp, fontFeatureSettings = "tnum", textAlign = TextAlign.End),
                    Modifier.padding(start = 8.dp), maxLines = 1)
            }
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(C.surfaceHi)) {
                Box(Modifier.fillMaxWidth(anim).fillMaxHeight().clip(CircleShape).background(C.text.copy(alpha = 0.85f)))
            }
        }
    }
    Primary(SK.NEW, icon = Ic.PLUS, tag = "stake-new") { c.error = null; c.go(Screen.StakeNew) }
    if (data == null && st !is Loadable.Failed) Column(Modifier.fillMaxWidth().surface().padding(12.dp)) { repeat(2) { SkeletonRow() } }
    else if (data == null) QuietEmpty(Ic.GLOBE, SK.OFFLINE_TITLE, SK.OFFLINE_SUB, Modifier.surface())
    else if (list.isEmpty()) QuietEmpty(Ic.STAKE, SK.EMPTY_TITLE, SK.EMPTY_SUB, Modifier.surface())
    else {
        SectionCaption(if (list.size == 1) SK.YOUR_ACCOUNT else SK.YOUR_ACCOUNTS, trailing = list.size.takeIf { it > 1 }?.toString())
        Column(Modifier.fillMaxWidth().surface().animateContentSize(LwMotion.content())) {
            list.forEachIndexed { i, s ->
                if (i > 0) AvatarDivider()
                StakeRow(c, s) { c.error = null; c.go(Screen.StakeAccount(s.address.toBase58())) }
            }
        }
    }
}

/** Display name of the validator a stake is delegated to (curated name, else the short vote account). */
internal fun stakeValidatorName(v: StakeView): String =
    v.state.voter?.let { vo -> Curated.LIST.firstOrNull { it.vote == vo.toBase58() }?.name ?: SK.validator(TxText.short(vo)) } ?: SK.NO_DELEGATION

/**
 * Asset-row rhythm (Phantom): validator initials · name / status on the left, amount / last reward on the right.
 * The reward sits under the amount it belongs to, so no line has to say "na última época" in tiny type.
 */
@Composable
private fun StakeRow(c: AppController, v: StakeView, onClick: () -> Unit) {
    val name = stakeValidatorName(v)
    Row(Modifier.fillMaxWidth().pressable(haptic = Haptic.TICK, pressScale = 0.985f) { onClick() }.heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 12.dp).testTag("stake-row"),
        verticalAlignment = Alignment.CenterVertically) {
        TokenAvatar(nameInitials(name), 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(S.lifecycle(v.lifecycle).replaceFirstChar { it.titlecase() }, color = C.dim, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Column(Modifier.padding(start = 10.dp).widthIn(max = 150.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            NumberText(if (c.hideBalance) "••••" else Compact.sol(v.lamports, Compact.enabled), C.text, 15.sp, FontWeight.SemiBold)
            v.lastReward?.let {
                NumberText(if (c.hideBalance) "••••" else Compact.gainSol(it.amount, Compact.enabled), C.dim, 13.sp, FontWeight.Normal,
                    Modifier.semantics { contentDescription = SK.LAST_EPOCH })
            }
        }
    }
}

@Composable
fun StakeNew(c: AppController) {
    // Live health: re-read the vote accounts while this screen is open (network work runs on IO inside the model).
    LaunchedEffect(Unit) { while (isActive) { c.chain.safely { c.chain.loadValidators() }; delay(VALIDATORS_TTL_MS) } }
    var amount by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<String?>(null) }
    var advanced by remember { mutableStateOf(false) }
    val curated = c.chain.curated
    // A curated pick that turned unhealthy while the screen was open is dropped, never kept silently.
    LaunchedEffect(curated) { val p0 = picked; if (p0 != null) curated.firstOrNull { it.entry.vote == p0 }?.let { if (!it.selectable) picked = null } }
    Screen(SK.NEW, onBack = { c.home(); c.tab = Tab.STAKE }, help = Help.STAKE, bottom = {
        ErrorText(c.error)
        if (c.busy) Busy(SS.PREPARING) else Primary(SS.REVIEW, enabled = amount.isNotBlank() && picked != null, tag = "review") { c.chain.reviewStakeCreate(amount, picked!!) }
    }) {
        val bal = c.chain.balance.valueOrNull()
        LaunchedEffect(Unit) { c.chain.safely { c.chain.refreshStakeMinimum() } }
        AmountEntry(
            amount, { amount = it }, "SOL", "stake-amount",
            fiatHint = if (c.hideBalance) SK.HIDDEN_AVAILABLE else bal?.let { SS.available(Compact.sol(it, Compact.enabled)) },
            onMax = null,
        )
        // Same number format as "disponíveis" above (two decimals); tiny minimums keep their exact digits.
        SectionCaption(SK.MINIMUM, Help.MIN_STAKE, trailing = c.chain.stakeMinimumLamports?.let { if (it >= 10_000_000L) Compact.sol(it, Compact.enabled) else "${Fmt.sol(it)} SOL" })
        SectionCaption(SK.RECOMMENDED, Help.CURATED_ORDER)
        val vs = c.chain.validators
        when {
            curated.isNotEmpty() -> {
                val visible = curated.filterNot { it.hidden }
                val apy = c.chain.networkApy
                // Simple view: the five best picks, name and estimated yield only. Advanced: every curated entry in detail.
                val rows = if (advanced) visible.sortedByDescending { Curated.apy(apy, it) ?: it.returnIndex ?: -1.0 } else Curated.top(visible, apy)
                Column(Modifier.fillMaxWidth().surface().padding(vertical = 6.dp, horizontal = 4.dp).animateContentSize(Motion.soft()).testTag("curated-block")) {
                    rows.forEachIndexed { i, v ->
                        key(v.entry.vote) {
                            if (advanced) CuratedRow(v, Curated.apy(apy, v), i, picked == v.entry.vote) { picked = v.entry.vote }
                            else SimpleValidatorRow(v, Curated.apy(apy, v), i, picked == v.entry.vote) { picked = v.entry.vote }
                        }
                    }
                    if (visible.isEmpty()) QuietEmpty(Ic.SHIELD, S.curatedHidden(curated.size), S.CURATED_ALL_HIDDEN_WHY, Modifier.testTag("curated-empty"))
                }
                val hidden = curated.count { it.hidden }
                if (hidden in 1 until curated.size) Notice(S.curatedHidden(hidden), Ic.INFO, Help.CURATED)
            }
            vs is Loadable.Failed -> ErrorText(vs.message)
            else -> Column(Modifier.fillMaxWidth().surface().padding(12.dp)) { repeat(5) { SkeletonRow() } }
        }
        Secondary(if (advanced) SK.CLOSE_ADVANCED else SK.ADVANCED, icon = if (advanced) Ic.CLOSE else Ic.SETTINGS, tag = "advanced") {
            advanced = !advanced
            if (!advanced) {
                filter = ""
                // Back to the simple view: a pick that is no longer on screen is dropped, never kept invisibly.
                val p0 = picked
                if (p0 != null && Curated.top(curated.filterNot { it.hidden }, c.chain.networkApy).none { it.entry.vote == p0 }) picked = null
            }
        }
        AnimatedVisibility(advanced, enter = LwMotion.reveal(), exit = LwMotion.conceal()) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Notice(S.ADVANCED_WARNING, Ic.WARN, Help.ADVANCED_STAKE, strong = true)
                Field(filter, { filter = it.trim().take(44) }, SK.SEARCH_VOTE, trailing = { Icon(Ic.SEARCH, C.dim, 18.dp, Modifier.padding(end = 12.dp)) })
                val p0 = picked
                if (p0 != null && Curated.find(p0) == null) Notice(S.NOT_CURATED, Ic.WARN, Help.VALIDATOR)
                when (vs) {
                    is Loadable.Ready -> {
                        val shown = vs.value.filter { filter.isEmpty() || it.vote.toBase58().startsWith(filter) || it.node.toBase58().startsWith(filter) }.take(40)
                        Row(verticalAlignment = Alignment.CenterVertically) { Body(SK.ALL_VALIDATORS, modifier = Modifier.weight(1f)); HelpIcon(Help.VALIDATOR, 14.dp) }
                        Column(Modifier.fillMaxWidth().surface().padding(vertical = 6.dp, horizontal = 4.dp)) {
                            shown.forEach { v -> ValidatorRow(v, Curated.apy(c.chain.networkApy, v), picked == v.vote.toBase58()) { picked = v.vote.toBase58() } }
                        }
                    }
                    is Loadable.Failed -> ErrorText(vs.message)
                    else -> Column(Modifier.fillMaxWidth().surface().padding(12.dp)) { repeat(4) { SkeletonRow() } }
                }
            }
        }
    }
}

@Composable
private fun CuratedRow(v: CuratedView, apy: Double?, index: Int, selected: Boolean, onClick: () -> Unit) {
    // Staggered rise-in (draw-phase only: graphicsLayer reads the animated value, no recomposition per frame).
    // Reduced motion: rows are simply there (no delay, no rise).
    val enter = remember { Animatable(if (Motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) { if (enter.value < 1f) { delay(Motion.stagger(index, 40L, max = 8)); enter.animateTo(1f, Motion.gentle()) } }
    val ring by animateColorAsState(if (selected) C.text else Color.Transparent, Motion.soft(), label = "ring")
    val fill by animateColorAsState(if (selected) C.glassStrong else Color.Transparent, Motion.soft(), label = "fill")
    val alpha = if (v.selectable) 1f else 0.45f
    val live = v.live
    Row(Modifier.fillMaxWidth().graphicsLayer { val e = enter.value; this.alpha = alpha * e; translationY = (1f - e) * 14.dp.toPx() }.clip(LwShape.md).background(fill).border(1.5.dp, ring, LwShape.md)
        .pressable(enabled = v.selectable, haptic = Haptic.TICK, pressScale = 0.985f) { onClick() }.padding(horizontal = 12.dp, vertical = 10.dp).testTag("curated"), verticalAlignment = Alignment.CenterVertically) {
        TokenAvatar(nameInitials(v.entry.name), 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(v.entry.name, color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (live != null) {
                // Metrics wrap as whole items instead of being cut mid-word on narrow screens.
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(SK.commission(Fmt.bps(v.effectiveBps ?: live.commission * 100)), color = C.dim, fontSize = 12.sp, maxLines = 1)
                    v.creditRatio?.let { Text(SK.performance(Fmt.pct1(it)), color = C.dim, fontSize = 12.sp, maxLines = 1) }
                }
                Text(SK.staked(Fmt.solWhole(live.activatedStake)), color = C.dim, fontSize = 12.sp, maxLines = 1)
            }
            when (v.status) {
                CuratedStatus.CONCENTRATED -> Chip(SK.CONCENTRATED, Modifier.padding(top = 4.dp), icon = Ic.INFO)
                CuratedStatus.COMMISSION_UP -> Chip(SK.COMMISSION_UP, Modifier.padding(top = 4.dp), icon = Ic.WARN)
                else -> {}
            }
        }
        if (v.selectable) Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp).testTag("curated-return")) {
            if (apy != null) {
                Text(Fmt.pct1(apy), color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
                Text(SK.APY_EST, color = C.dim, fontSize = 11.sp, maxLines = 1)
            } else {
                Text(v.returnIndex?.let { Fmt.pct1(it) } ?: "—", color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(SK.RETURN, color = C.dim, fontSize = 11.sp, maxLines = 1)
            }
        }
        AnimatedVisibility(selected, enter = LwMotion.popIn(), exit = LwMotion.popOut()) { Icon(Ic.CHECK, size = 18.dp, modifier = Modifier.padding(start = 8.dp)) }
    }
}


/**
 * Simple view row: initials, validator name and the estimated net APY, large and right-aligned. No addresses,
 * commission or stake figures here; those live in the advanced view.
 */
@Composable
private fun SimpleValidatorRow(v: CuratedView, apy: Double?, index: Int, selected: Boolean, onClick: () -> Unit) {
    val enter = remember { Animatable(if (Motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) { if (enter.value < 1f) { delay(Motion.stagger(index, 40L, max = 8)); enter.animateTo(1f, Motion.gentle()) } }
    val ring by animateColorAsState(if (selected) C.text else Color.Transparent, Motion.soft(), label = "simpleRing")
    val fill by animateColorAsState(if (selected) C.glassStrong else Color.Transparent, Motion.soft(), label = "simpleFill")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .graphicsLayer { val e = enter.value; alpha = e; translationY = (1f - e) * 14.dp.toPx() }
            .clip(LwShape.md).background(fill).border(1.5.dp, ring, LwShape.md)
            .pressable(haptic = Haptic.TICK, pressScale = 0.985f) { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("curated"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TokenAvatar(nameInitials(v.entry.name), 40.dp)
        Spacer(Modifier.width(14.dp))
        Text(v.entry.name, Modifier.weight(1f), color = C.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 12.dp).testTag("curated-apy")) {
            Text(apy?.let { Fmt.pct1(it) } ?: "—", color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                style = TextStyle(fontFeatureSettings = "tnum"))
            Text(SK.APY_EST, color = C.dim, fontSize = 11.sp, maxLines = 1)
        }
        AnimatedVisibility(selected, enter = LwMotion.popIn(), exit = LwMotion.popOut()) { Icon(Ic.CHECK, size = 18.dp, modifier = Modifier.padding(start = 10.dp)) }
    }
}

/** Avatar initials from a display name: first letters of the first two words, or the first two letters of one word. */
internal fun nameInitials(name: String): String {
    val words = name.split(' ', '-', '_').map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

@Composable
private fun ValidatorRow(v: ValidatorInfo, apy: Double?, selected: Boolean, onClick: () -> Unit) {
    val ring = if (selected) C.text else Color.Transparent
    Row(Modifier.fillMaxWidth().clip(LwShape.md).background(if (selected) C.glass else Color.Transparent).border(1.5.dp, ring, LwShape.md)
        .pressable(haptic = Haptic.TICK, pressScale = 0.985f) { onClick() }.padding(horizontal = 12.dp, vertical = 10.dp).testTag("validator"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).surface(CircleShape, hi = true), contentAlignment = Alignment.Center) { Icon(Ic.STAKE, size = 18.dp) }
        Spacer(Modifier.width(12.dp))
        // Unlisted validators have no verified name: lead with the decision facts, the vote account as a small reference.
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(SK.commissionStake(v.commission.toString(), Fmt.solWhole(v.activatedStake)), color = C.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(SK.VOTE_ACCOUNT_LC + TxText.short(v.vote), color = C.dim, fontSize = 12.sp, maxLines = 1, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
        if (v.delinquent) Chip(SK.DELINQUENT, icon = Ic.WARN)
        else if (apy != null) Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
            Text(Fmt.pct1(apy), color = C.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
            Text(SK.APY_EST, color = C.dim, fontSize = 11.sp, maxLines = 1)
        }
        if (selected) Icon(Ic.CHECK, size = 18.dp)
    }
}

@Composable
fun StakeAccountScreen(c: AppController, p: Platform, address: String) {
    val v = c.chain.stake(address)
    val me = c.chain.wallet()?.address
    var split by remember { mutableStateOf("") }
    var showSplit by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { c.chain.safely { c.chain.loadValidators() } }
    fun hide(x: String) = if (c.hideBalance) "••••" else x
    Screen(SK.ACCOUNT, onBack = { c.home(); c.tab = Tab.STAKE }, help = Help.STAKE_STATES) {
        if (v == null || me == null) { Body(S.STAKE_GONE); return@Screen }
        val name = stakeValidatorName(v)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HeroDisc(Ic.STAKE, 64.dp, Modifier.shared("stake-$address"))
            SpacerH(4.dp)
            HeroNumberText(hide(Compact.sol(v.lamports, Compact.enabled)), C.text, C.dim,
                Modifier.fillMaxWidth(), maxSize = 40.sp, minSize = 9.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            Text(S.lifecycle(v.lifecycle).replaceFirstChar { it.titlecase() } + " · " + name, color = C.dim, fontSize = 14.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        StakeTimeline(v.lifecycle)
        val info = v.state.voter?.let { c.chain.validator(it) }
        StatGrid(buildList {
            add(Stat(SK.DELEGATED, hide(Compact.sol(v.state.delegatedStake, Compact.enabled))))
            add(Stat(SK.LAST_REWARD, v.lastReward?.let { hide(Compact.gainSol(it.amount, Compact.enabled)) } ?: "—"))
            add(Stat(SK.ACCOUNT_DEPOSIT, hide(Compact.sol(v.state.rentExemptReserve, Compact.enabled)), Help.RENT))
            add(Stat(SK.COMMISSION, info?.let { "${it.commission}%" } ?: "—", Help.COMMISSION))
        }, Modifier.testTag("stake-stats"))
        Group {
            v.state.voter?.let { vote ->
                ListRow(name, Ic.STAKE, SK.VOTE_ACCOUNT + TxText.short(vote) + if (info?.delinquent == true) SK.DELINQUENT_SUFFIX else "", help = Help.VALIDATOR, chevron = false)
                Divider()
            }
            ListRow(SK.CONTROL, Ic.KEY, value = if (v.controlledBy(me)) SK.YOU else SK.OTHER_ACCOUNT, chevron = false)
        }
        if (!v.controlledBy(me)) Notice(S.STAKE_NOT_CONTROLLED, Ic.LOCK)
        val merge = c.chain.mergeCandidates(v, me)
        if (merge.isNotEmpty()) {
            SectionCaption(SK.MERGE_TITLE, Help.MERGE)
            merge.forEach { m ->
                Secondary(SK.merge(TxText.short(m.address), hide(Compact.sol(m.lamports, Compact.enabled))), icon = Ic.MERGE) { c.chain.reviewMerge(address, m.address.toBase58()) }
            }
        }
        ErrorText(c.error)
        if (c.busy) { Busy(); return@Screen }
        val explorer = c.chain.config.cluster.explorerAddress(address)
        val canAct = v.controlledBy(me) && !v.state.hasLockup
        if (canAct) when (v.lifecycle) {
            StakeLifecycle.ACTIVE, StakeLifecycle.ACTIVATING -> Primary(SK.DEACTIVATE, tag = "deactivate") { c.chain.reviewDeactivate(address) }
            StakeLifecycle.INACTIVE, StakeLifecycle.INITIALIZED -> Primary(
                if (c.hideBalance) SK.WITHDRAW_HIDDEN else SK.withdraw(Compact.sol(v.lamports, Compact.enabled)),
                tag = "withdraw",
            ) { c.chain.reviewWithdraw(address) }
            StakeLifecycle.DEACTIVATING -> Notice(SK.DEACTIVATING_NOTICE, Ic.CLOCK, Help.EPOCH)
        }
        if (canAct && showSplit) {
            SectionCaption(SK.SPLIT_TITLE, Help.SPLIT)
            AmountEntry(split, { split = it }, "SOL", "split-amount", onMax = null)
            Primary(SK.REVIEW_SPLIT, enabled = split.isNotBlank()) { c.chain.reviewSplit(address, split) }
            Secondary(S.CANCEL, tag = "cancel-split") { showSplit = false; split = "" }
        } else {
            // Secondary actions share one row with equal weight (no orphan help icon pushing one pill off-centre).
            val splitOk = canAct && v.lifecycle != StakeLifecycle.DEACTIVATING
            if (splitOk || explorer != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (splitOk) PillButton(SK.SPLIT, Modifier.weight(1f), icon = Ic.SPLIT, filled = false) { showSplit = true }
                explorer?.let { url -> PillButton(SK.EXPLORER, Modifier.weight(1f), icon = Ic.GLOBE, filled = false) { p.openUrl(url) } }
            }
        }
    }
}

/** Lifecycle: ativando → ativo → desativando → inativo (animated, monochrome). */
@Composable
private fun StakeTimeline(l: StakeLifecycle) {
    val steps = listOf(SK.TL_ACTIVATING, SK.TL_ACTIVE, SK.TL_DEACTIVATING, SK.TL_INACTIVE)
    val at = when (l) { StakeLifecycle.INITIALIZED -> -1; StakeLifecycle.ACTIVATING -> 0; StakeLifecycle.ACTIVE -> 1; StakeLifecycle.DEACTIVATING -> 2; StakeLifecycle.INACTIVE -> 3 }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { i, label ->
            val a by animateFloatAsState(if (i <= at) 1f else 0.2f, Motion.soft(), label = "tl")
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(C.text.copy(alpha = a)))
                Text(label, color = if (i == at) C.text else C.dim, fontSize = 11.sp, fontWeight = if (i == at) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}
