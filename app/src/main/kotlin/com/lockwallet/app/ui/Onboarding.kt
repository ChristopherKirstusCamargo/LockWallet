package com.lockwallet.app.ui

import com.lockwallet.app.ui.foundation.appear
import android.provider.Settings
import kotlinx.coroutines.launch
import com.lockwallet.app.biometricAllowed
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lockwallet.app.AppController
import com.lockwallet.app.FlowMode
import com.lockwallet.app.RestoreKind
import com.lockwallet.app.Screen
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.BiometricAvailability
import com.lockwallet.app.ui.foundation.Emblem
import com.lockwallet.app.ui.foundation.FlatGroup
import com.lockwallet.app.ui.foundation.LwMotion
import com.lockwallet.app.ui.foundation.OptionRow
import com.lockwallet.app.ui.foundation.PhraseGrid
import com.lockwallet.app.ui.foundation.PointRow
import com.lockwallet.app.ui.foundation.RowHairline
import com.lockwallet.app.ui.foundation.StepScaffold
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ======================================================================= welcome

/** First run: a calm monochrome emblem, the name, one line of promise, then create / add. */
@Composable
fun Welcome(c: AppController) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            CircleButton(Ic.SHIELD, S.SECURITY_CENTER, size = 40.dp) { c.go(Screen.SecurityCenter) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight, 300.dp)
            if (side >= 96.dp) Emblem(Ic.LOCK, side, live = true)
        }
        // Staggered entrance: title, tagline, then the actions settle in (no bounce).
        val enter = remember { List(3) { Animatable(if (Motion.reduced) 1f else 0f) } }
        LaunchedEffect(Unit) { enter.forEachIndexed { i, a -> launch { delay(80L + i * 70L); a.animateTo(1f, LwMotion.settle()) } } }
        fun Modifier.rise(i: Int) = graphicsLayer { val v = enter[i].value; alpha = v; translationY = (1f - v) * 18.dp.toPx() }
        androidx.compose.foundation.text.BasicText(
            "Lock Wallet",
            Modifier.fillMaxWidth().rise(0).semantics { heading() },
            style = androidx.compose.ui.text.TextStyle(color = C.text, fontSize = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp, textAlign = TextAlign.Center),
            maxLines = 1,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = 38.sp, stepSize = 1.sp),
        )
        SpacerH(10.dp)
        Text(
            OS.TAGLINE,
            color = C.dim, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().rise(1),
        )
        SpacerH(32.dp)
        Column(Modifier.fillMaxWidth().rise(2), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(OS.WELCOME_CREATE, Modifier.fillMaxWidth(), tag = "create") { c.startFlow(FlowMode.CREATE) }
            PillButton(OS.WELCOME_ADD, Modifier.fillMaxWidth(), filled = false, tag = "restore") { c.startFlow(FlowMode.RESTORE) }
            CloudPill(c)
        }
        SpacerH(12.dp)
    }
}

// ======================================================================= create / restore steps

@Composable
fun LengthChoice(c: AppController) {
    val d = c.draft ?: return
    StepScaffold(
        S.LENGTH_TITLE,
        tr("Both are secure. Pick how many words you will write down.", "两种都安全。选择您要抄写的单词数量。", "दोनों सुरक्षित हैं। चुनें कि कितने शब्द लिखेंगे।", "Ambas son seguras. Elige cuántas palabras vas a anotar.", "كلاهما آمن. اختر عدد الكلمات التي ستدونها.", "Les deux sont sûres. Choisissez combien de mots noter.", "দুটোই নিরাপদ। কতগুলো শব্দ লিখবেন বেছে নিন।", "As duas são seguras. Escolha quantas palavras você vai anotar.", "Keduanya aman. Pilih berapa kata yang akan Anda catat.", "دونوں محفوظ ہیں۔ چنیں کہ کتنے الفاظ لکھیں گے۔"),
        onBack = { c.discardDraft(); c.home() }, step = 0, help = Help.PHRASE_LENGTH,
    ) {
        FlatGroup {
            OptionRow(S.LENGTH_12, OS.LEN12_SUB, Ic.FILE, selected = d.words == 12, tag = "len-12") { d.words = 12; c.go(Screen.Warning) }
            RowHairline()
            OptionRow(S.LENGTH_24, OS.LEN24_SUB, Ic.SHIELD, selected = d.words == 24, tag = "len-24") { d.words = 24; c.go(Screen.Warning) }
        }
    }
}

@Composable
fun Warning(c: AppController) = StepScaffold(
    S.WARN_TITLE,
    tr("Read this once. It is the only key to your money.", "请阅读一次。它是您资金的唯一钥匙。", "इसे एक बार पढ़ें। यह आपके पैसों की एकमात्र चाबी है।", "Léelo una vez. Es la única llave de tu dinero.", "اقرأ هذا مرة واحدة. إنه المفتاح الوحيد لأموالك.", "Lisez ceci une fois. C’est la seule clé de votre argent.", "একবার পড়ুন। এটিই আপনার টাকার একমাত্র চাবি।", "Leia com atenção. Ela é a única chave do seu dinheiro.", "Baca sekali. Ini satu-satunya kunci uang Anda.", "اسے ایک بار پڑھیں۔ یہ آپ کے پیسوں کی واحد چابی ہے۔"),
    onBack = { c.go(Screen.Length) }, step = 1, help = Help.PHRASE,
    bottom = { ErrorText(c.error); if (c.busy) Busy() else Primary(S.WARN_ACK, tag = "warn-ack") { c.generatePhrase() } },
) {
    val icons = listOf(Ic.KEY, Ic.FILE, Ic.EYE_OFF, Ic.WARN)
    FlatGroup {
        S.WARN_POINTS.forEachIndexed { i, t ->
            if (i > 0) RowHairline(72.dp)
            PointRow(icons[i % icons.size], t)
        }
    }
}

@Composable
fun ShowPhrase(c: AppController) {
    val m = c.draft?.material ?: return
    val words = remember(m) { m.words() }
    DisposableEffect(words) { onDispose { words.forEach { it.fill('\u0000') } } }
    StepScaffold(
        S.PHRASE_TITLE,
        tr("Write the words on paper, in this order.", "按顺序把单词抄写在纸上。", "शब्दों को इसी क्रम में कागज़ पर लिखें।", "Anota las palabras en papel, en este orden.", "دوّن الكلمات على الورق بهذا الترتيب.", "Notez les mots sur papier, dans cet ordre.", "শব্দগুলো এই ক্রমে কাগজে লিখুন।", "Anote as palavras no papel, nesta ordem.", "Tulis kata-kata di kertas, sesuai urutan.", "الفاظ اسی ترتیب سے کاغذ پر لکھیں۔"),
        onBack = { c.go(Screen.Warning) }, step = 2, help = Help.PHRASE,
        bottom = { if (c.busy) Busy() else Primary(S.PHRASE_WROTE, tag = "phrase-wrote") { c.beginQuiz() } },
    ) {
        ErrorText(c.error)
        PhraseGrid(words)
    }
}

@Composable
fun Quiz(c: AppController) {
    val d = c.draft ?: return
    val m = d.material ?: return
    var step by remember { mutableIntStateOf(0) }
    val h = androidx.compose.runtime.rememberUpdatedState(LocalHaptics.current)
    StepScaffold(
        S.QUIZ_TITLE,
        tr("Question ${step + 1} of ${d.quiz.size}", "第 ${step + 1} 题，共 ${d.quiz.size} 题", "प्रश्न ${step + 1} / ${d.quiz.size}", "Pregunta ${step + 1} de ${d.quiz.size}", "السؤال ${step + 1} من ${d.quiz.size}", "Question ${step + 1} sur ${d.quiz.size}", "প্রশ্ন ${step + 1} / ${d.quiz.size}", "Pergunta ${step + 1} de ${d.quiz.size}", "Pertanyaan ${step + 1} dari ${d.quiz.size}", "سوال ${step + 1} از ${d.quiz.size}"),
        onBack = { c.go(Screen.ShowPhrase) }, step = 3, help = Help.QUIZ,
    ) {
        AnimatedContent(step, transitionSpec = {
            // Forward through the quiz, back when a wrong answer restarts it.
            LwMotion.step(targetState > initialState)
        }, label = "quiz") { st ->
            val q = d.quiz.getOrNull(st) ?: return@AnimatedContent
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                WordSafeText(S.quizQuestion(q.position), androidx.compose.ui.text.TextStyle(color = C.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp))
                FlatGroup {
                    q.options.forEachIndexed { i, opt ->
                        if (i > 0) RowHairline(16.dp)
                        // Wrong answer: back to the phrase, quiz restarts (unchanged safeguard).
                        Row(Modifier.fillMaxWidth().pressable {
                            if (m.isWordAt(q.position, opt)) { h.value(Haptic.CONFIRM); if (st + 1 < d.quiz.size) step++ else c.quizPassed() }
                            else { step = 0; c.go(Screen.ShowPhrase); c.error = S.QUIZ_WRONG }
                        }.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 12.dp).testTag("quiz-opt-$i"), verticalAlignment = Alignment.CenterVertically) {
                            SecretChars(opt, Modifier.weight(1f)); Spacer(Modifier.width(10.dp)); Icon(Ic.CHEVRON, C.dim, 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RestoreMethod(c: AppController) = StepScaffold(
    S.RESTORE_TITLE,
    tr("Your phrase and keys are opened only on this device.", "你的助记词和密钥只在此设备上打开。", "आपका वाक्यांश और कुंजियाँ केवल इसी डिवाइस पर खोली जाती हैं।", "Tu frase y tus claves se abren solo en este dispositivo.", "تُفتح عبارتك ومفاتيحك على هذا الجهاز فقط.", "Votre phrase et vos clés ne sont ouvertes que sur cet appareil.", "আপনার বাক্যাংশ ও কী শুধু এই ডিভাইসেই খোলা হয়।", "Sua frase e suas chaves são abertas só neste aparelho.", "Frasa dan kunci Anda hanya dibuka di perangkat ini.", "آپ کا فقرہ اور کلیدیں صرف اسی ڈیوائس پر کھولی جاتی ہیں۔"),
    onBack = { c.discardDraft(); c.home() }, help = Help.RESTORE_PRIVACY,
) {
    FlatGroup {
        OptionRow(S.R_PHRASE, OS.R_PHRASE_SUB, Ic.FILE, tag = "r-phrase") { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }
        RowHairline()
        OptionRow(S.R_LWRP, OS.R_LWRP_SUB, Ic.SHIELD, tag = "r-lwrp") { c.go(Screen.RestoreInput(RestoreKind.LWRP)) }
        RowHairline()
        OptionRow(CS.RESTORE_TITLE, CS.RESTORE_SUB, Ic.GLOBE, tag = "r-cloud") { c.go(Screen.CloudRestore) }
        RowHairline()
        OptionRow(S.R_PRIVKEY, OS.R_PRIVKEY_SUB, Ic.KEY, tag = "r-privkey") { c.go(Screen.RestoreInput(RestoreKind.PRIVATE_KEY)) }
        RowHairline()
        OptionRow(S.R_JSON, OS.R_JSON_SUB, Ic.CHIP, tag = "r-json") { c.go(Screen.RestoreInput(RestoreKind.KEYPAIR_JSON)) }
    }
}

/** Local plausibility only (word count); the full BIP-39 checksum runs in custody on Continuar. */
private fun phraseLooksComplete(t: String): Boolean = t.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size in setOf(12, 15, 18, 21, 24)

/**
 * Keyboards that ship with the device (or AOSP). Anything else is a third-party IME: it receives every
 * keystroke typed into the restore fields — phrase, private key and LWRP password — regardless of
 * KeyboardType.Password, which is only a hint well-behaved IMEs honour.
 */
private val OEM_IME_PREFIXES = listOf(
    "com.google.android.inputmethod", // Gboard
    "com.android.inputmethod", // AOSP LatinIME
    "com.samsung.android.honeyboard", "com.sec.android.inputmethod",
    "com.huawei.android.inputmethod", "com.hihonor",
    "com.xiaomi", "com.oneplus", "com.oppo", "com.coloros", "com.oplus", "com.vivo", "com.iqoo",
    "com.motorola", "com.lenovo", "com.zte", "com.nubia",
    "com.sonyericsson.textinput", "com.sony.device", "com.sharp", "com.amazon",
    "com.lge", "com.lg", "com.htc", "com.asus",
)

/** Warns (never blocks) when the active keyboard is not from the device maker: it can record the secret. */
@Composable
private fun ThirdPartyImeNotice() {
    val ctx = LocalContext.current
    val ime = remember(ctx) {
        runCatching {
            (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: "").substringBefore('/')
        }.getOrNull() ?: ""
    }
    if (ime.isNotEmpty() && OEM_IME_PREFIXES.none { ime.startsWith(it) }) {
        Notice(
            OS.imeWarning(ime),
            Ic.WARN, strong = true,
        )
    }
}

/**
 * Text input for restore. Compose TextField state is a String (platform limitation, ADR 0012): it is cleared
 * as soon as the value is handed to custody as a CharArray. Password keyboard ⇒ no suggestions/learning.
 * "Colar" reads the clipboard once and then wipes it (other apps/keyboards cannot read the phrase again).
 * The phrase field keeps a TextFieldValue so a tapped BIP-39 suggestion leaves the cursor after the word.
 */
@Composable
fun RestoreInput(c: AppController, p: Platform, kind: RestoreKind) {
    var raw by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue()) }
    var file by remember { mutableStateOf<ByteArray?>(null) }
    DisposableEffect(Unit) { onDispose { raw = ""; phrase = androidx.compose.ui.text.input.TextFieldValue(); file?.fill(0) } }
    val text = if (kind == RestoreKind.PHRASE) phrase.text else raw
    val (title, sub, help) = when (kind) {
        RestoreKind.PHRASE -> Triple(OS.IN_PHRASE_TITLE, OS.IN_PHRASE_SUB, Help.PHRASE)
        RestoreKind.LWRP -> Triple(OS.RECOVERY_PACKAGE, OS.IN_LWRP_SUB, Help.LWRP)
        RestoreKind.PRIVATE_KEY -> Triple(OS.IN_PRIVKEY_TITLE, OS.IN_PRIVKEY_SUB, Help.PRIVATE_KEY)
        RestoreKind.KEYPAIR_JSON -> Triple(OS.IN_JSON_TITLE, OS.IN_JSON_SUB, Help.KEYPAIR_JSON)
    }
    val valid = when (kind) {
        RestoreKind.PHRASE -> phraseLooksComplete(text)
        RestoreKind.PRIVATE_KEY -> text.trim().length in 80..90
        RestoreKind.KEYPAIR_JSON -> file != null
        RestoreKind.LWRP -> file != null && text.isNotEmpty()
    }
    val suggestions = remember(phrase, kind) {
        if (kind == RestoreKind.PHRASE) PhraseEditor.suggestions(phrase) else emptyList()
    }
    StepScaffold(title, sub, onBack = { c.go(Screen.RestoreMethod) }, help = help, imeAware = true, bottom = {
        // Fixed bottom slot + IME insets: suggestions remain visible directly above the open keyboard.
        if (kind == RestoreKind.PHRASE) {
            SuggestionBar(suggestions, PhraseEditor.typedPrefix(phrase)) { word -> phrase = PhraseEditor.select(phrase, word) }
        }
        ErrorText(c.error)
        if (c.busy) Busy() else Primary(S.CONTINUE, enabled = valid, tag = "restore-continue") {
            val chars = text.toCharArray(); raw = ""; phrase = androidx.compose.ui.text.input.TextFieldValue()
            when (kind) {
                RestoreKind.PHRASE, RestoreKind.PRIVATE_KEY -> c.submitRestore(kind, chars)
                RestoreKind.KEYPAIR_JSON -> { val f = file!!; c.submitRestore(kind, CharArray(f.size) { (f[it].toInt() and 0xff).toChar() }); chars.fill('\u0000') }
                RestoreKind.LWRP -> c.submitLwrp(file!!, chars)
            }
        }
    }) {
        // Typed secrets (phrase, private key, LWRP password) pass through the active IME; warn about third-party keyboards.
        if (kind != RestoreKind.KEYPAIR_JSON) ThirdPartyImeNotice()
        val pasteChip = @Composable {
            Chip(OS.PASTE, Modifier.padding(end = 8.dp).testTag("paste"), icon = Ic.PASTE) {
                p.pasteSecret()?.let { pasted ->
                    when (kind) {
                        RestoreKind.PHRASE -> phrase = PhraseEditor.pasted(pasted)
                        RestoreKind.PRIVATE_KEY -> raw = pasted.trim().filterNot(Char::isWhitespace).take(100)
                        else -> raw = pasted.trim().take(300)
                    }
                }
            }
        }
        when (kind) {
            RestoreKind.PHRASE -> {
                Box {
                    Field(phrase, { phrase = PhraseEditor.onEdit(it) }, tr("Recovery phrase", "恢复助记词", "रिकवरी वाक्यांश", "Frase de recuperación", "عبارة الاسترداد", "Phrase de récupération", "রিকভারি ফ্রেজ", "Frase de recuperação", "Frasa pemulihan", "ریکوری فریز"), Modifier.height(190.dp), tag = "phrase-input", secret = true, minLines = 5)
                    Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 12.dp)) { pasteChip() }
                }
                PhraseProgress(PhraseEditor.wordCount(text), valid)
                Notice(S.BIP39_PASSPHRASE_UNSUPPORTED, Ic.WARN, strong = true)
            }
            RestoreKind.PRIVATE_KEY -> Field(raw, { raw = it.trim().take(100) }, S.PRIVKEY_INPUT, secret = true, mono = true, trailing = { pasteChip() })
            RestoreKind.KEYPAIR_JSON, RestoreKind.LWRP -> {
                FlatGroup {
                    ListRow(if (file == null) S.PICK_FILE else OS.FILE_PICKED, Ic.FILE, subtitle = file?.let { OS.bytes(it.size) }) {
                        p.openDocument { b -> file?.fill(0); file = b; if (b == null) c.error = S.BAD_FILE }
                    }
                }
                if (kind == RestoreKind.LWRP) Field(raw, { raw = it.take(300) }, S.LWRP_PASSWORD, secret = true)
            }
        }
    }
}

/**
 * Live word count against the accepted BIP-39 lengths: a hairline track fills toward the next valid length,
 * the reached length turns solid and gains a check. Numbers use tabular figures so nothing shifts while typing.
 */
@Composable
private fun PhraseProgress(n: Int, valid: Boolean) {
    val target = PhraseEditor.targetLength(n)
    val fraction by androidx.compose.animation.core.animateFloatAsState(
        (n.toFloat() / target).coerceIn(0f, 1f), com.lockwallet.app.ui.foundation.LwMotion.content(), label = "phraseProgress",
    )
    val accent by androidx.compose.animation.animateColorAsState(if (valid) C.text else C.dim, com.lockwallet.app.ui.foundation.LwMotion.content(), label = "phraseAccent")
    Column(Modifier.fillMaxWidth().testTag("phrase-progress"), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$n / $target", color = accent, fontSize = Type.label, fontWeight = FontWeight.SemiBold,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"), maxLines = 1,
            )
            androidx.compose.animation.AnimatedVisibility(valid, enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.6f), exit = androidx.compose.animation.fadeOut()) {
                Row { Spacer(Modifier.width(6.dp)); Icon(Ic.CHECK, C.text, 14.dp) }
            }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                PhraseEditor.VALID_LENGTHS.forEach { len ->
                    val reached = n == len
                    val next = !valid && len == target
                    Text(
                        "$len", maxLines = 1, fontSize = Type.small,
                        color = when { reached -> C.text; next -> C.text.copy(alpha = 0.72f); else -> C.faint },
                        fontWeight = if (reached || next) FontWeight.SemiBold else FontWeight.Normal,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(C.hairline)) {
            Box(Modifier.fillMaxWidth(fraction).height(2.dp).clip(CircleShape).background(accent))
        }
    }
}

/**
 * BIP-39 suggestions pinned right above the keyboard: hairline pills sized for a thumb, the letters already typed
 * drawn dim and the completion solid. A single remaining match is shown inverted as the obvious pick.
 */
@Composable
private fun SuggestionBar(suggestions: List<String>, typed: String, onPick: (String) -> Unit) {
    // Keep the last list while the bar folds away so the exit animation never shows an empty strip.
    var shown by remember { mutableStateOf(suggestions) }
    var shownPrefix by remember { mutableStateOf(typed) }
    if (suggestions.isNotEmpty()) { shown = suggestions; shownPrefix = typed }
    DisposableEffect(Unit) { onDispose { shown = emptyList(); shownPrefix = "" } }
    val scroll = rememberScrollState()
    LaunchedEffect(shownPrefix) { scroll.scrollTo(0) }
    androidx.compose.animation.AnimatedVisibility(
        suggestions.isNotEmpty(),
        enter = com.lockwallet.app.ui.foundation.LwMotion.reveal(),
        exit = com.lockwallet.app.ui.foundation.LwMotion.conceal(),
    ) {
        Column(
            Modifier.fillMaxWidth().testTag("mnemonic-suggestions"),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            Text(OS.BIP39_SUGGEST, color = C.dim, fontSize = Type.small, fontWeight = FontWeight.Medium, maxLines = 1)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val single = shown.size == 1
                shown.forEach { word -> SuggestionPill(word, shownPrefix, single) { onPick(word) } }
            }
        }
    }
}

@Composable
private fun SuggestionPill(word: String, typed: String, emphasized: Boolean, onClick: () -> Unit) {
    val fg = if (emphasized) C.bg else C.text
    val label = androidx.compose.ui.text.buildAnnotatedString {
        val cut = if (word.startsWith(typed)) typed.length else 0
        pushStyle(androidx.compose.ui.text.SpanStyle(color = fg.copy(alpha = 0.5f), fontWeight = FontWeight.Normal))
        append(word.substring(0, cut)); pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = fg, fontWeight = FontWeight.SemiBold))
        append(word.substring(cut)); pop()
    }
    Box(
        Modifier.heightIn(min = 40.dp).clip(CircleShape)
            .background(if (emphasized) C.text else C.surface)
            .border(1.dp, if (emphasized) C.text else C.glassBorder, CircleShape)
            .pressable(haptic = Haptic.TICK) { onClick() }
            .testTag("mnemonic-suggestion-$word")
            .padding(horizontal = Space.l, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = Type.bodySmall, letterSpacing = 0.2.sp, maxLines = 1)
    }
}

@Composable
fun NameWallet(c: AppController) {
    val d = c.draft ?: return
    var name by remember { mutableStateOf(OS.DEFAULT_NAME) }
    StepScaffold(
        S.NAME_TITLE,
        tr("Only you see it. You can change it later.", "只有您能看到，之后可以修改。", "यह सिर्फ़ आपको दिखेगा। बाद में बदल सकते हैं।", "Solo tú lo ves. Puedes cambiarlo después.", "لا يراه غيرك. يمكنك تغييره لاحقاً.", "Vous seul le voyez. Modifiable plus tard.", "শুধু আপনিই দেখবেন। পরে বদলানো যায়।", "Só você vê. Dá para mudar depois.", "Hanya Anda yang melihatnya. Bisa diubah nanti.", "یہ صرف آپ کو نظر آئے گا۔ بعد میں بدل سکتے ہیں۔"),
        onBack = { c.home() }, imeAware = true,
        bottom = { ErrorText(c.error); if (c.busy) Busy() else Primary(S.CONTINUE, enabled = name.isNotBlank(), tag = "name-continue") { c.submitName(name) } },
    ) {
        // Live preview of the identity the profile will show: avatar, name, short address.
        Row(Modifier.fillMaxWidth().surface().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(name.ifBlank { "?" }, 56.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name.ifBlank { " " }, color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                d.account?.let { Text(shortAddress(it.address.toBase58()), color = C.dim, fontSize = 14.sp, maxLines = 1) }
            }
        }
        Field(name, { if (it.length <= 32) name = it }, tr("Name", "名称", "नाम", "Nombre", "الاسم", "Nom", "নাম", "Nome", "Nama", "نام"), tag = "name")
    }
}

@Composable
private fun PinLengthOption(length: Int, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = LwShape.md
    val bg by androidx.compose.animation.animateColorAsState(if (selected) C.text else C.surface, LwMotion.content(), label = "pinLenBg")
    val fg by androidx.compose.animation.animateColorAsState(if (selected) C.bg else C.text, LwMotion.content(), label = "pinLenFg")
    val sub by androidx.compose.animation.animateColorAsState(if (selected) C.bg.copy(alpha = 0.66f) else C.dim, LwMotion.content(), label = "pinLenSub")
    Column(
        modifier.fillMaxWidth().heightIn(min = 72.dp).clip(shape).background(bg)
            .pressable(haptic = Haptic.TICK) { onClick() }
            .testTag("pin-length-$length")
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        // "8\u00A0dígitos" keeps the number with its word; WordSafeText shrinks rather than split "dígi/tos".
        WordSafeText(OS.digits(length), androidx.compose.ui.text.TextStyle(color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold))
        Text(
            when (length) {
                6 -> OS.PIN_COMPAT
                8 -> OS.PIN_RECOMMENDED
                10 -> OS.PIN_LONGER
                else -> OS.PIN_MAX
            },
            color = sub, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PinCreate(c: AppController) {
    var first by remember { mutableStateOf<CharArray?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var pinLength by remember { mutableIntStateOf(8) }
    DisposableEffect(Unit) { onDispose { first?.fill('\u0000') } }
    StepScaffold(
        tr("Your Lock Wallet PIN", "您的 Lock Wallet PIN", "आपका Lock Wallet PIN", "Tu PIN de Lock Wallet", "رمز PIN الخاص بـ Lock Wallet", "Votre PIN Lock Wallet", "আপনার Lock Wallet PIN", "Seu PIN da Lock Wallet", "PIN Lock Wallet Anda", "آپ کا Lock Wallet PIN"),
        if (first == null) OS.PIN_CREATE_SUB
        else OS.PIN_CONFIRM_SUB,
        onBack = { c.home() }, help = Help.PIN,
    ) {
        if (first == null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinLengthOption(6, pinLength == 6, Modifier.weight(1f)) { pinLength = 6 }
                    PinLengthOption(8, pinLength == 8, Modifier.weight(1f)) { pinLength = 8 }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinLengthOption(10, pinLength == 10, Modifier.weight(1f)) { pinLength = 10 }
                    PinLengthOption(12, pinLength == 12, Modifier.weight(1f)) { pinLength = 12 }
                }
            }
        }
        AnimatedContent(first == null, transitionSpec = {
            // Create (true) -> confirm (false) is forward; a mismatch going back to create is back.
            if (targetState) LwMotion.pop() else LwMotion.push()
        }, label = "pin") { isFirst ->
            PinPad(if (isFirst) S.pinCreate(pinLength) else S.pinConfirm(pinLength), msg, subtitle = null, digits = pinLength) { pin ->
                val f = first
                when {
                    f == null && com.lockwallet.custody.local.pin.Pin.isTrivial(pin) -> { pin.fill('\u0000'); msg = S.PIN_TRIVIAL }
                    f == null -> { first = pin; msg = null }
                    f.contentEquals(pin) -> { f.fill('\u0000'); first = null; c.setNewPin(pin) }
                    else -> { f.fill('\u0000'); pin.fill('\u0000'); first = null; msg = S.PIN_MISMATCH }
                }
            }
        }
    }
}

/** New local vaults require BIOMETRIC_STRONG for every KEK operation. */
@Composable
fun BioChoice(c: AppController) {
    val deviceSecure = remember { c.capabilities.hasSecureLockScreen() }
    val biometric = remember { c.capabilities.biometricAvailability() }
    val biometricReady = biometric == com.lockwallet.custody.local.BiometricAvailability.AVAILABLE
    StepScaffold(
        OS.VAULT_TITLE,
        OS.VAULT_SUB,
        onBack = { c.go(Screen.PinCreate) }, help = Help.BIOMETRIC,
        bottom = {
            ErrorText(c.error)
            // The vault is only created with a secure lock screen AND strong biometrics (no PIN-only local vault).
            when {
                !deviceSecure || !biometricReady -> PillButton(OS.VAULT_CREATE, Modifier.fillMaxWidth(), enabled = false, icon = Ic.SHIELD, tag = "bio-enable-blocked") {}
                c.busy -> Busy()
                else -> PillButton(OS.VAULT_CREATE, Modifier.fillMaxWidth(), icon = Ic.SHIELD, tag = "bio-enable") {
                    c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
                }
            }
        },
    ) {
        // What is missing is said up front, in the scrolling content, so it never squeezes the page on small phones.
        when {
            !deviceSecure -> Notice(
                OS.VAULT_NEED_LOCK,
                Ic.WARN, strong = true,
            )
            !biometricReady -> Notice(
                OS.VAULT_NEED_BIO,
                Ic.WARN, strong = true,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Emblem(Ic.FINGER, minOf(maxWidth * 0.62f, 200.dp))
        }
        FlatGroup {
            PointRow(Ic.CHIP, OS.VAULT_P1)
            RowHairline(72.dp)
            PointRow(Ic.FINGER, OS.VAULT_P2)
            RowHairline(72.dp)
            PointRow(Ic.LOCK, OS.VAULT_P3)
        }
        Body(OS.VAULT_P4)
    }
}

/** Lock screen ([purpose] = null) and authorization for sensitive actions. Countdown while locked out. */
@Composable
fun LockScreen(c: AppController, purpose: com.lockwallet.app.AuthPurpose?) {
    LaunchedEffect(purpose) { c.lockMessage = null; c.refreshLockout() }
    LaunchedEffect(c.lockoutMs > 0) { while (c.lockoutMs > 0) { delay(1000); c.refreshLockout() } }
    val title = when (purpose) {
        null -> OS.LOCK_WELCOME
        com.lockwallet.app.AuthPurpose.SealDraft -> OS.A_SEAL
        is com.lockwallet.app.AuthPurpose.RevealPhrase -> OS.A_REVEAL
        is com.lockwallet.app.AuthPurpose.ExportLwrp -> OS.A_EXPORT
        is com.lockwallet.app.AuthPurpose.AddAccount -> OS.A_ADD_ACCOUNT
        is com.lockwallet.app.AuthPurpose.Sign -> OS.A_SIGN
        is com.lockwallet.app.AuthPurpose.PrivacyOpen -> OS.A_PRIVACY_OPEN
        is com.lockwallet.app.AuthPurpose.PrivacySign -> OS.A_PRIVACY_SIGN
        is com.lockwallet.app.AuthPurpose.LoosenPolicy -> OS.A_LOOSEN
        is com.lockwallet.app.AuthPurpose.AddContact -> OS.A_ADD_CONTACT
        is com.lockwallet.app.AuthPurpose.RenameContact -> OS.A_RENAME_CONTACT
        is com.lockwallet.app.AuthPurpose.RemoveContact -> OS.A_REMOVE_CONTACT
        com.lockwallet.app.AuthPurpose.OpenLightningSettings -> OS.A_OPEN_LIGHTNING
        is com.lockwallet.app.AuthPurpose.AddLightningAddress -> OS.A_ADD_TRUSTED
        is com.lockwallet.app.AuthPurpose.RenameLightningAddress -> OS.A_RENAME_TRUSTED
        is com.lockwallet.app.AuthPurpose.RemoveLightningAddress -> OS.A_REMOVE_TRUSTED
        is com.lockwallet.app.AuthPurpose.SetLightningMultiplier -> OS.A_LIGHTNING_MULT
        is com.lockwallet.app.AuthPurpose.LightningSign -> OS.A_LIGHTNING_SIGN
        com.lockwallet.app.AuthPurpose.EnableBiometric -> OS.A_ENABLE_BIO
        is com.lockwallet.app.AuthPurpose.SetBioWindow -> OS.A_BIO_WINDOW
        is com.lockwallet.app.AuthPurpose.DeleteWallet -> OS.A_DELETE_WALLET
    }
    val biometricViewUnlock = c.canUseBiometric && purpose.biometricAllowed()
    val sub = when (purpose) {
        null -> when {
            c.biometricPolicyRefreshing -> OS.LOCK_CHECKING
            biometricViewUnlock -> OS.LOCK_BIO_OR_PIN
            c.bioEnabled -> OS.LOCK_BIO_DOWN
            else -> S.PIN_ENTER
        }
        is com.lockwallet.app.AuthPurpose.Sign -> c.chain.prepared?.intent?.summary
        is com.lockwallet.app.AuthPurpose.LightningSign -> c.chain.lightningPrepared?.intent?.summary
        is com.lockwallet.app.AuthPurpose.PrivacyOpen -> OS.LOCK_PRIVACY_SUB
        is com.lockwallet.app.AuthPurpose.PrivacySign -> c.chain.privacyReview?.let { Fmt.sol(it.amountLamports) + " SOL · " + it.visibility }
        else -> S.PIN_ENTER
    }
    val back: (() -> Unit)? = when (purpose) {
        null -> null
        is com.lockwallet.app.AuthPurpose.Sign -> ({ c.go(Screen.Review) })
        is com.lockwallet.app.AuthPurpose.LightningSign -> ({ c.go(Screen.LightningSend) })
        is com.lockwallet.app.AuthPurpose.AddLightningAddress,
        is com.lockwallet.app.AuthPurpose.RenameLightningAddress,
        is com.lockwallet.app.AuthPurpose.RemoveLightningAddress,
        is com.lockwallet.app.AuthPurpose.SetLightningMultiplier -> ({ c.error = null; c.tab = com.lockwallet.app.Tab.SETTINGS; c.home() })
        is com.lockwallet.app.AuthPurpose.AddContact,
        is com.lockwallet.app.AuthPurpose.RenameContact,
        is com.lockwallet.app.AuthPurpose.RemoveContact -> ({ c.error = null; c.go(com.lockwallet.app.Screen.Contacts) })
        else -> ({ c.home() })
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Top row: back (or the auto-lock help, so it is not an orphan at the bottom) · security centre.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) CircleButton(Ic.BACK, S.BACK, onClick = back)
            else if (purpose == null) Box(Modifier.size(44.dp).glass(CircleShape, strong = true), contentAlignment = Alignment.Center) { HelpIcon(Help.AUTO_LOCK, 20.dp) }
            else Spacer(Modifier.size(44.dp))
            Spacer(Modifier.weight(1f))
            if (purpose == null) CircleButton(Ic.SHIELD, S.SECURITY_CENTER, tag = "lock-security") { c.go(Screen.SecurityCenter) }
        }
        Spacer(Modifier.weight(0.5f))
        // One mark, no shouting caps chip: the disc says locked (or fingerprint when it is offered), the title says why.
        val discIn = com.lockwallet.app.ui.foundation.rememberAppear()
        Box(Modifier.appear(discIn, rise = 0.dp, scaleFrom = 0.9f)) { com.lockwallet.app.ui.foundation.HeroDisc(if (biometricViewUnlock) Ic.FINGER else Ic.LOCK, 72.dp) }
        SpacerH(20.dp)
        if (c.lockoutMs > 0) {
            Text(title, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            SpacerH(12.dp)
            Row(verticalAlignment = Alignment.CenterVertically) { Body(S.lockedOut(c.lockoutMs), C.text, align = TextAlign.Center, modifier = Modifier.weight(1f, fill = false)); HelpIcon(Help.LOCKOUT, 18.dp) }
            Spacer(Modifier.weight(1f))
        } else if (c.finalizingManualLock) {
            Busy(OS.SAVING_PIN_LOCK)
            Spacer(Modifier.weight(1f))
        } else if (c.busy) { Busy(S.UNLOCKING); Spacer(Modifier.weight(1f)) }
        else {
            val bio = biometricViewUnlock
            // The system biometric prompt opens automatically when policy allows; the PIN remains available.
            LaunchedEffect(purpose, bio, c.foreground) {
                if (bio && c.foreground) c.autoBiometric(purpose)
            }
            Column(Modifier.fillMaxWidth()) {
                PinPad(
                    title,
                    c.lockMessage ?: c.error,
                    subtitle = sub,
                    onBiometric = if (bio) ({ c.submitBiometric(purpose) }) else null,
                    digits = c.pinLength,
                ) { pin -> c.submitPin(pin, purpose) }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}
