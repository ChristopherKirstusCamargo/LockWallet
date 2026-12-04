package com.lockwallet.app.ui.foundation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.ui.C
import com.lockwallet.app.ui.Haptic
import com.lockwallet.app.ui.HelpIcon
import com.lockwallet.app.ui.HelpTopic
import com.lockwallet.app.ui.Ic
import com.lockwallet.app.ui.Icon
import com.lockwallet.app.ui.ListRow
import com.lockwallet.app.ui.LocalHaptics
import com.lockwallet.app.ui.NumberText
import com.lockwallet.app.ui.WordSafeText
import com.lockwallet.app.ui.tr

/*
 * Quiet parts (r4-polish): small dark building blocks for the secondary screens (privacy, stake, token, contacts,
 * network, lock). Rule they all follow: the canvas stays black; white fills are reserved for the one primary CTA of a
 * screen. Status, selection and emphasis are carried by weight, hairlines and dim/ink text, never by a white blob.
 */

/** Icon in a dark disc with a hairline ring: the hero mark of a screen or an empty state. Never a white fill. */
@Composable
fun HeroDisc(icon: Ic, size: Dp = 64.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(CircleShape).background(C.surface).border(1.dp, C.hairline, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, C.text, size * 0.42f)
    }

/**
 * Dark switch: off = hollow dark track with a dim knob; on = lifted track with an ink knob. The knob is the only
 * light part and only when on, so a list of switches never reads as a row of white pills.
 * Same semantics as Kit.Toggle (Role.Switch, on/off description, haptics) so tests and TalkBack see no difference.
 */
@Composable
fun QuietSwitch(checked: Boolean, tag: String? = null, onChange: (Boolean) -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val knobW by animateDpAsState(if (pressed) 30.dp else 24.dp, LwMotion.chrome(), label = "qsKnobW")
    val x by animateDpAsState(if (checked) 48.dp - 4.dp - knobW else 4.dp, LwMotion.chrome(), label = "qsKnobX")
    val track by animateColorAsState(if (checked) C.text.copy(alpha = 0.24f) else C.surfaceHi, LwMotion.fadeIn(), label = "qsTrack")
    val ring by animateColorAsState(if (checked) C.text.copy(alpha = 0.32f) else C.hairline, LwMotion.fadeIn(), label = "qsRing")
    val knob by animateColorAsState(if (checked) C.text else C.dim, LwMotion.fadeIn(), label = "qsKnob")
    val h = LocalHaptics.current
    val onText = tr("on", "已开启", "चालू", "activado", "مفعل", "activé", "চালু", "ligado", "aktif", "آن")
    val offText = tr("off", "已关闭", "बंद", "desactivado", "متوقف", "désactivé", "বন্ধ", "desligado", "mati", "بند")
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
    ) {
        Box(Modifier.size(48.dp, 32.dp).clip(CircleShape).background(track).border(1.dp, ring, CircleShape)
            .clickable(src, indication = null, role = Role.Switch) { h(if (!checked) Haptic.CONFIRM else Haptic.TICK); onChange(!checked) }
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics { contentDescription = if (checked) onText else offText }) {
            Box(Modifier.offset(x = x, y = 4.dp).size(knobW, 24.dp).clip(CircleShape).background(knob))
        }
    }
}

/** Settings-style row with a [QuietSwitch]. */
@Composable
fun QuietToggleRow(title: String, checked: Boolean, icon: Ic? = null, subtitle: String? = null, help: HelpTopic? = null, tag: String? = null, onChange: (Boolean) -> Unit) =
    ListRow(title, icon, subtitle, help = help, chevron = false, trailing = { QuietSwitch(checked, tag, onChange) })

/** Outlined status pill (hairline ring, no fill): "Pronto", "Configuração pendente". */
@Composable
fun StatusPill(text: String, icon: Ic? = null, modifier: Modifier = Modifier) =
    Row(modifier.clip(CircleShape).border(1.dp, C.hairline, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, C.dim, 14.dp); Spacer(Modifier.width(6.dp)) }
        WordSafeText(text, TextStyle(color = C.dim, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }

/** One figure of a stat grid: dim label above, value below (Ave style). Numbers shrink before they would be cut. */
class Stat(val label: String, val value: String, val help: HelpTopic? = null)

/**
 * Two-column stat grid on one flat surface: labels dim above values, hairline between rows. Used for the facts of a
 * position (delegated, deposit, commission…) so the eye reads pairs, not a ragged list.
 */
@Composable
fun StatGrid(stats: List<Stat>, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).background(C.surface)) {
        stats.chunked(2).forEachIndexed { i, row ->
            if (i > 0) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(C.hairline))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { s ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WordSafeText(s.label, TextStyle(color = C.dim, fontSize = 13.sp), Modifier.weight(1f, fill = false), maxLines = 2)
                            if (s.help != null) HelpIcon(s.help, 14.dp)
                        }
                        NumberText(s.value, C.text, 16.sp, FontWeight.SemiBold, Modifier.fillMaxWidth(), androidx.compose.ui.text.style.TextAlign.Start, minScale = 0.6f)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

/** Section caption with an optional help icon and an optional trailing figure (dim, right). */
@Composable
fun SectionCaption(title: String, help: HelpTopic? = null, trailing: String? = null, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = C.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp)
        if (help != null) HelpIcon(help, 16.dp)
        Spacer(Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = C.dim, fontSize = 13.sp, style = TextStyle(fontFeatureSettings = "tnum"))
    }

/** Hairline between avatar rows, inset to the text column (16 dp gutter + 40 dp avatar + 12 dp gap). */
@Composable
fun AvatarDivider(inset: Dp = 68.dp) = Box(Modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(C.hairline))

/**
 * Empty / unavailable state: dark disc, a title whose lines are balanced (no orphan last word such as "agora"),
 * one calm explanatory paragraph. Flat — the caller decides whether it sits on a surface.
 */
@Composable
fun QuietEmpty(icon: Ic, title: String, body: String? = null, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HeroDisc(icon, 52.dp)
        Spacer(Modifier.height(6.dp))
        WordSafeText(title, TextStyle(color = C.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineBreak = androidx.compose.ui.text.style.LineBreak.Heading), maxLines = 3)
        if (body != null) Text(body, color = C.dim, fontSize = 13.sp, lineHeight = 18.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = TextStyle(lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph))
    }
