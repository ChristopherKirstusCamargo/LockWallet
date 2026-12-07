package com.lockwallet.app.ui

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
import com.lockwallet.custody.local.material.MnemonicPhraseInput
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
        val enter = remember { List(3) { Animatable(if (Motion.enabled) 0f else 1f) } }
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
            "Sua chave, seu dinheiro.\nSolana com segurança de cofre.",
            color = C.dim, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().rise(1),
        )
        SpacerH(32.dp)
        Column(Modifier.fillMaxWidth().rise(2), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Criar uma carteira", Modifier.fillMaxWidth(), tag = "create") { c.startFlow(FlowMode.CREATE) }
            PillButton("Adicionar uma carteira existente", Modifier.fillMaxWidth(), filled = false, tag = "restore") { c.startFlow(FlowMode.RESTORE) }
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
            OptionRow(S.LENGTH_12, "Mais fácil de anotar sem erro", Ic.FILE, selected = d.words == 12, tag = "len-12") { d.words = 12; c.go(Screen.Warning) }
            RowHairline()
            OptionRow(S.LENGTH_24, "Margem extra para grandes reservas", Ic.SHIELD, selected = d.words == 24, tag = "len-24") { d.words = 24; c.go(Screen.Warning) }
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
    // M-31: the "I wrote it down" button stays disabled until the words were actually revealed —
    // the old button was always enabled, so the quiz could start without the phrase ever being shown.
    var revealed by remember { mutableStateOf(false) }
    StepScaffold(
        S.PHRASE_TITLE,
        tr("Write the words on paper, in this order.", "按顺序把单词抄写在纸上。", "शब्दों को इसी क्रम में कागज़ पर लिखें।", "Anota las palabras en papel, en este orden.", "دوّن الكلمات على الورق بهذا الترتيب.", "Notez les mots sur papier, dans cet ordre.", "শব্দগুলো এই ক্রমে কাগজে লিখুন।", "Anote as palavras no papel, nesta ordem.", "Tulis kata-kata di kertas, sesuai urutan.", "الفاظ اسی ترتیب سے کاغذ پر لکھیں۔"),
        onBack = { c.go(Screen.Warning) }, step = 2, help = Help.PHRASE,
        bottom = { if (c.busy) Busy() else Primary(S.PHRASE_WROTE, enabled = revealed, tag = "phrase-wrote") { c.beginQuiz() } },
    ) {
        ErrorText(c.error)
        PhraseGrid(words, onRevealed = { revealed = true })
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
                        // Wrong answer: back to the phrase, quiz restarts (M-31: counts toward the lockout).
                        Row(Modifier.fillMaxWidth().pressable {
                            if (m.isWordAt(q.position, opt)) { h.value(Haptic.CONFIRM); if (st + 1 < d.quiz.size) step++ else c.quizPassed() }
                            else { step = 0; c.quizFailed() }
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
    tr("Everything stays on this device.", "所有内容只保存在此设备上。", "सब कुछ इसी डिवाइस पर रहता है।", "Todo queda en este dispositivo.", "يبقى كل شيء على هذا الجهاز.", "Tout reste sur cet appareil.", "সবকিছু এই ডিভাইসেই থাকে।", "Tudo fica só neste aparelho.", "Semuanya tetap di perangkat ini.", "سب کچھ اسی ڈیوائس پر رہتا ہے۔"),
    onBack = { c.discardDraft(); c.home() }, help = Help.RESTORE_PRIVACY,
) {
    FlatGroup {
        OptionRow(S.R_PHRASE, "Palavras em inglês, na ordem", Ic.FILE, tag = "r-phrase") { c.go(Screen.RestoreInput(RestoreKind.PHRASE)) }
        RowHairline()
        OptionRow(S.R_LWRP, "Arquivo de backup da Lock Wallet + senha", Ic.SHIELD, tag = "r-lwrp") { c.go(Screen.RestoreInput(RestoreKind.LWRP)) }
        RowHairline()
        OptionRow(S.R_PRIVKEY, "Uma única conta, sem frase", Ic.KEY, tag = "r-privkey") { c.go(Screen.RestoreInput(RestoreKind.PRIVATE_KEY)) }
        RowHairline()
        OptionRow(S.R_JSON, "Arquivo id.json de ferramentas Solana", Ic.CHIP, tag = "r-json") { c.go(Screen.RestoreInput(RestoreKind.KEYPAIR_JSON)) }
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
            "O teclado ativo ($ime) não é do fabricante do aparelho. Um teclado de terceiros pode gravar tudo o que você digitar aqui, inclusive a frase de recuperação e a senha. Para digitar segredos, prefira o teclado original do sistema (Configurações, Idioma e entrada) ou use o botão Colar.",
            Ic.WARN, strong = true,
        )
    }
}

/**
 * Text input for restore. Compose TextField state is a String (platform limitation, ADR 0012): it is cleared
 * as soon as the value is handed to custody as a CharArray. Password keyboard ⇒ no suggestions/learning.
 * "Colar" reads the clipboard once and then wipes it (other apps/keyboards cannot read the phrase again).
 */
@Composable
fun RestoreInput(c: AppController, p: Platform, kind: RestoreKind) {
    var text by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<ByteArray?>(null) }
    // M-30 (5.13.0): optional BIP-39 passphrase ("25th word"). Kept as UI state only; the CharArrays are
    // handed to custody on submit and wiped there. Never trimmed: spaces are significant in a passphrase.
    var hasPassphrase by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var passphraseConfirm by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { text = ""; file?.fill(0); passphrase = ""; passphraseConfirm = "" } }
    var showPhrase by remember { mutableStateOf(false) }
    val (title, sub, help) = when (kind) {
        RestoreKind.PHRASE -> Triple("Digite sua frase de recuperação", "As palavras separadas por espaço, na ordem.", Help.PHRASE)
        RestoreKind.LWRP -> Triple("Recovery Package", "Escolha o arquivo .lwrp e digite a senha dele.", Help.LWRP)
        RestoreKind.PRIVATE_KEY -> Triple("Chave privada", "Cole a chave exportada da outra carteira.", Help.PRIVATE_KEY)
        RestoreKind.KEYPAIR_JSON -> Triple("Arquivo keypair", "Escolha o arquivo .json com 64 números.", Help.KEYPAIR_JSON)
    }
    val valid = when (kind) {
        // With a declared passphrase both fields must be filled; equality is checked by custody on submit
        // (mismatch surfaces as an error instead of silently deriving the wrong wallet).
        RestoreKind.PHRASE -> phraseLooksComplete(text) && (!hasPassphrase || (passphrase.isNotEmpty() && passphraseConfirm.isNotEmpty()))
        RestoreKind.PRIVATE_KEY -> text.trim().length in 80..90
        RestoreKind.KEYPAIR_JSON -> file != null
        RestoreKind.LWRP -> file != null && text.isNotEmpty()
    }
    val suggestions = remember(text, kind) {
        if (kind == RestoreKind.PHRASE) MnemonicPhraseInput.suggestions(text) else emptyList()
    }
    StepScaffold(title, sub, onBack = { c.go(Screen.RestoreMethod) }, help = help, imeAware = true, bottom = {
        // Fixed bottom slot + IME insets: suggestions remain visible directly above the open keyboard.
        if (kind == RestoreKind.PHRASE && suggestions.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().testTag("mnemonic-suggestions"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Sugestões BIP-39", color = C.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    suggestions.forEach { word ->
                        Chip(word, Modifier.testTag("mnemonic-suggestion-$word"), onClick = {
                            text = MnemonicPhraseInput.complete(text, word)
                        })
                    }
                }
            }
        }
        ErrorText(c.error)
        if (c.busy) Busy() else Primary(S.CONTINUE, enabled = valid, tag = "restore-continue") {
            val chars = text.toCharArray(); text = ""
            when (kind) {
                RestoreKind.PHRASE -> {
                    if (hasPassphrase) {
                        val passChars = passphrase.toCharArray(); passphrase = ""
                        val confirmChars = passphraseConfirm.toCharArray(); passphraseConfirm = ""
                        c.submitRestore(kind, chars, passChars, confirmChars)
                    } else {
                        c.submitRestore(kind, chars)
                    }
                }
                RestoreKind.PRIVATE_KEY -> c.submitRestore(kind, chars)
                RestoreKind.KEYPAIR_JSON -> { val f = file!!; c.submitRestore(kind, CharArray(f.size) { (f[it].toInt() and 0xff).toChar() }); chars.fill('\u0000') }
                RestoreKind.LWRP -> c.submitLwrp(file!!, chars)
            }
        }
    }) {
        // Typed secrets (phrase, private key, LWRP password) pass through the active IME; warn about third-party keyboards.
        if (kind != RestoreKind.KEYPAIR_JSON) ThirdPartyImeNotice()
        val pasteChip = @Composable {
            Chip("Colar", Modifier.padding(end = 8.dp).testTag("paste"), icon = Ic.PASTE) {
                p.pasteSecret()?.let { pasted ->
                    text = when (kind) {
                        RestoreKind.PHRASE -> MnemonicPhraseInput.normalize(pasted).take(400)
                        RestoreKind.PRIVATE_KEY -> pasted.trim().filterNot(Char::isWhitespace).take(100)
                        else -> pasted.trim().take(300)
                    }
                }
            }
        }
        when (kind) {
            RestoreKind.PHRASE -> {
                Box {
                    Field(text, { text = MnemonicPhraseInput.normalize(it).take(400) }, tr("Recovery phrase", "恢复助记词", "रिकवरी वाक्यांश", "Frase de recuperación", "عبارة الاسترداد", "Phrase de récupération", "রিকভারি ফ্রেজ", "Frase de recuperação", "Frasa pemulihan", "ریکوری فریز"), Modifier.height(190.dp), tag = "phrase-input", secret = true, minLines = 5, secretVisible = showPhrase)
                    Row(Modifier.align(Alignment.BottomEnd).padding(bottom = 12.dp)) {
                        Chip(if (showPhrase) "Ocultar" else "Mostrar", Modifier.padding(end = 8.dp).testTag("phrase-visibility"), icon = if (showPhrase) Ic.EYE_OFF else Ic.EYE) { showPhrase = !showPhrase }
                        pasteChip()
                    }
                }
                val n = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                // Word counter + the accepted lengths; the matched length lights up.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (n == 1) "1 palavra" else "$n palavras", color = if (valid) C.text else C.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    if (valid) { Spacer(Modifier.width(6.dp)); Icon(Ic.CHECK, C.up, 14.dp) }
                    Spacer(Modifier.weight(1f))
                    Text("12 · 15 · 18 · 21 · 24", color = C.dim, fontSize = 12.sp, maxLines = 1)
                }
                // M-30: explicit opt-in for a BIP-39 passphrase. Off keeps the previous warning (empty
                // passphrase derivation, unchanged); on requires the passphrase typed twice.
                ToggleRow(S.PASSPHRASE_HAS, hasPassphrase, Ic.KEY, tag = "passphrase-toggle") {
                    hasPassphrase = it
                    if (!it) { passphrase = ""; passphraseConfirm = "" }
                }
                if (hasPassphrase) {
                    Field(passphrase, { passphrase = it.take(256) }, S.PASSPHRASE_LABEL, tag = "passphrase-input", secret = true)
                    Field(passphraseConfirm, { passphraseConfirm = it.take(256) }, S.PASSPHRASE_CONFIRM_LABEL, tag = "passphrase-confirm-input", secret = true)
                    Notice(S.PASSPHRASE_SINGLE_ACCOUNT, Ic.INFO)
                } else {
                    Notice(S.BIP39_PASSPHRASE_UNSUPPORTED, Ic.WARN, strong = true)
                }
            }
            RestoreKind.PRIVATE_KEY -> Field(text, { text = it.trim().take(100) }, S.PRIVKEY_INPUT, secret = true, mono = true, trailing = { pasteChip() })
            RestoreKind.KEYPAIR_JSON, RestoreKind.LWRP -> {
                FlatGroup {
                    ListRow(if (file == null) S.PICK_FILE else "Arquivo selecionado", Ic.FILE, subtitle = file?.let { "${it.size} bytes" }) {
                        p.openDocument { b -> file?.fill(0); file = b; if (b == null) c.error = S.BAD_FILE }
                    }
                }
                if (kind == RestoreKind.LWRP) Field(text, { text = it.take(300) }, S.LWRP_PASSWORD, secret = true)
            }
        }
    }
}

@Composable
fun NameWallet(c: AppController) {
    val d = c.draft ?: return
    var name by remember { mutableStateOf("Conta 1") }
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
    val shape = RoundedCornerShape(18.dp)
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
        WordSafeText("$length\u00A0dígitos", androidx.compose.ui.text.TextStyle(color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold))
        Text(
            when (length) {
                6 -> "Compatibilidade"
                8 -> "Recomendado"
                10 -> "Mais longo"
                else -> "Máximo"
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
        if (first == null) "Mais dígitos, mais resistência contra tentativas de adivinhação."
        else "Digite o mesmo PIN mais uma vez.",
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
        "Proteção do cofre",
        "PIN + biometria forte",
        onBack = { c.go(Screen.PinCreate) }, help = Help.BIOMETRIC,
        bottom = {
            ErrorText(c.error)
            // The vault is only created with a secure lock screen AND strong biometrics (no PIN-only local vault).
            when {
                !deviceSecure || !biometricReady -> PillButton("Criar cofre protegido", Modifier.fillMaxWidth(), enabled = false, icon = Ic.SHIELD, tag = "bio-enable-blocked") {}
                c.busy -> Busy()
                else -> PillButton("Criar cofre protegido", Modifier.fillMaxWidth(), icon = Ic.SHIELD, tag = "bio-enable") {
                    c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
                }
            }
        },
    ) {
        // What is missing is said up front, in the scrolling content, so it never squeezes the page on small phones.
        when {
            !deviceSecure -> Notice(
                "Configure primeiro um bloqueio de tela seguro no Android (PIN, padrão ou senha). Sem ele, a Lock Wallet não cria um cofre local.",
                Ic.WARN, strong = true,
            )
            !biometricReady -> Notice(
                "Cadastre uma biometria forte nas configurações do Android. A Lock Wallet exige essa confirmação em cada uso da chave principal; biometria fraca, indisponível ou não cadastrada não é aceita.",
                Ic.WARN, strong = true,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Emblem(Ic.FINGER, minOf(maxWidth * 0.62f, 200.dp))
        }
        FlatGroup {
            PointRow(Ic.CHIP, "A chave principal do cofre fica no Android Keystore.")
            RowHairline(72.dp)
            PointRow(Ic.FINGER, "Ela só é liberada após uma biometria forte, em cada operação.")
            RowHairline(72.dp)
            PointRow(Ic.LOCK, "Depois, o PIN da Lock Wallet abre a carteira e autoriza ações sensíveis.")
        }
        Body("Não há opção de criar um cofre local protegido apenas pelo PIN.")
    }
}

/** Lock screen ([purpose] = null) and authorization for sensitive actions. Countdown while locked out. */
@Composable
fun LockScreen(c: AppController, purpose: com.lockwallet.app.AuthPurpose?) {
    LaunchedEffect(purpose) { c.lockMessage = null; c.refreshLockout() }
    LaunchedEffect(c.lockoutMs > 0) { while (c.lockoutMs > 0) { delay(1000); c.refreshLockout() } }
    val title = when (purpose) {
        null -> "Bem-vindo de volta"
        com.lockwallet.app.AuthPurpose.SealDraft -> "Confirme para guardar a nova carteira"
        is com.lockwallet.app.AuthPurpose.RevealPhrase -> "Confirme para ver a frase"
        is com.lockwallet.app.AuthPurpose.ExportLwrp -> "Confirme para exportar"
        is com.lockwallet.app.AuthPurpose.AddAccount -> "Confirme para adicionar a conta"
        is com.lockwallet.app.AuthPurpose.Sign -> "Confirme para assinar"
        is com.lockwallet.app.AuthPurpose.PrivacyOpen -> "Autorize o saldo confidencial"
        is com.lockwallet.app.AuthPurpose.PrivacySign -> "Confirme a operação confidencial"
        is com.lockwallet.app.AuthPurpose.LoosenPolicy -> "Confirme o PIN para alterar a proteção"
        is com.lockwallet.app.AuthPurpose.AddContact -> "Confirme o PIN para salvar o contato"
        is com.lockwallet.app.AuthPurpose.RenameContact -> "Confirme o PIN para renomear o contato"
        is com.lockwallet.app.AuthPurpose.RemoveContact -> "Confirme o PIN para excluir o contato"
        com.lockwallet.app.AuthPurpose.OpenLightningSettings -> "Confirme para abrir o Envio Relâmpago"
        is com.lockwallet.app.AuthPurpose.AddLightningAddress -> "Confirme para cadastrar endereço confiável"
        is com.lockwallet.app.AuthPurpose.RenameLightningAddress -> "Confirme para renomear endereço confiável"
        is com.lockwallet.app.AuthPurpose.RemoveLightningAddress -> "Confirme para remover endereço confiável"
        is com.lockwallet.app.AuthPurpose.SetLightningMultiplier -> "Confirme para alterar a taxa Relâmpago"
        is com.lockwallet.app.AuthPurpose.LightningSign -> "Confirme o Envio Relâmpago com PIN"
        com.lockwallet.app.AuthPurpose.EnableBiometric -> "Confirme o PIN para ativar a digital"
        com.lockwallet.app.AuthPurpose.MigrateKek -> "Confirme o PIN para migrar a proteção do cofre"
        is com.lockwallet.app.AuthPurpose.SetBioWindow -> "Confirme o PIN para aumentar o prazo"
        is com.lockwallet.app.AuthPurpose.DeleteWallet -> "Confirme o PIN para excluir a carteira"
        is com.lockwallet.app.AuthPurpose.RemoveQuarantined -> "Confirme o PIN para remover a carteira em quarentena"
    }
    val biometricViewUnlock = c.canUseBiometric && purpose.biometricAllowed()
    val sub = when (purpose) {
        null -> when {
            c.biometricPolicyRefreshing -> "Conferindo a segurança do aparelho…"
            biometricViewUnlock -> "Use a digital ou digite o PIN."
            c.bioEnabled -> "Digital indisponível agora. Digite o PIN."
            else -> S.PIN_ENTER
        }
        is com.lockwallet.app.AuthPurpose.Sign -> c.chain.prepared?.intent?.summary
        is com.lockwallet.app.AuthPurpose.LightningSign -> c.chain.lightningPrepared?.intent?.summary?.let { s ->
            // H-07: Lightning has no Review screen; the single-source warning must be visible here too.
            c.chain.lightningVerifiedWarning?.let { "$s\n$it" } ?: s
        }
        is com.lockwallet.app.AuthPurpose.PrivacyOpen -> "O saldo confidencial será sincronizado."
        is com.lockwallet.app.AuthPurpose.PrivacySign -> c.chain.privacyReview?.let { Fmt.sol(it.amountLamports) + " SOL · " + it.visibility }
        else -> S.PIN_ENTER
    }
    val back: (() -> Unit)? = when (purpose) {
        null -> null
        is com.lockwallet.app.AuthPurpose.Sign -> ({ c.go(Screen.Review) })
        is com.lockwallet.app.AuthPurpose.LightningSign -> ({ c.go(Screen.LightningReview) })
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
        com.lockwallet.app.ui.foundation.HeroDisc(if (biometricViewUnlock) Ic.FINGER else Ic.LOCK, 72.dp)
        SpacerH(20.dp)
        if (c.lockoutMs > 0) {
            Text(title, color = C.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            SpacerH(12.dp)
            Row(verticalAlignment = Alignment.CenterVertically) { Body(S.lockedOut(c.lockoutMs), C.text, align = TextAlign.Center, modifier = Modifier.weight(1f, fill = false)); HelpIcon(Help.LOCKOUT, 18.dp) }
            Spacer(Modifier.weight(1f))
        } else if (c.finalizingManualLock) {
            Busy("Gravando bloqueio por PIN…")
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
