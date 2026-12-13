package com.lockwallet.app.ui

import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Finding
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.data.rpc.PrepBlocker

/** Human-readable localized text derived ONLY from decoded instructions — what the user approves. */
object TxText {
    fun short(k: SolanaPublicKey) = k.toBase58().let { it.take(4) + "…" + it.takeLast(4) }

    fun op(o: Op, me: SolanaPublicKey, token: (SolanaPublicKey) -> String = { short(it) }): String = when (o) {
        is Op.SolTransfer -> {
            val s = Fmt.sol(o.lamports); val f = who(o.from, me); val t = who(o.to, me)
            tr("Transfer $s SOL from $f to $t", "将 $s SOL 从 $f 转至 $t", "$f से $t को $s SOL भेजें", "Transferir $s SOL de $f a $t", "تحويل $s SOL من $f إلى $t", "Transférer $s SOL de $f vers $t", "$f থেকে $t-এ $s SOL পাঠান", "Transferir $s SOL de $f para $t", "Transfer $s SOL dari $f ke $t", "$f سے $t کو $s SOL منتقل کریں")
        }
        is Op.CreateAccountWithSeed -> {
            val a = short(o.address); val s = Fmt.sol(o.lamports)
            tr("Create stake account $a (seed \"${o.seed}\") with $s SOL", "使用 $s SOL 创建质押账户 $a（种子 \"${o.seed}\"）", "$s SOL के साथ स्टेक खाता $a (सीड \"${o.seed}\") बनाएँ", "Crear cuenta de stake $a (semilla \"${o.seed}\") con $s SOL", "إنشاء حساب رهن $a (بذرة \"${o.seed}\") بمبلغ $s SOL", "Créer le compte de stake $a (graine \"${o.seed}\") avec $s SOL", "$s SOL দিয়ে স্টেক অ্যাকাউন্ট $a (সিড \"${o.seed}\") তৈরি করুন", "Criar conta de stake $a (semente \"${o.seed}\") com $s SOL", "Buat akun stake $a (seed \"${o.seed}\") dengan $s SOL", "$s SOL کے ساتھ اسٹیک اکاؤنٹ $a (سیڈ \"${o.seed}\") بنائیں")
        }
        is Op.StakeInitialize -> {
            val w = who(o.staker, me)
            tr("Set $w as stake and withdraw authority, no lockup", "将 $w 设为质押与提取权限，无锁定期", "$w को स्टेक और निकासी प्राधिकारी बनाएँ, बिना लॉकअप", "Definir $w como autoridad de stake y retiro, sin bloqueo", "تعيين $w كصلاحية رهن وسحب دون قفل زمني", "Définir $w comme autorité de stake et retrait, sans lockup", "$w-কে স্টেক ও উত্তোলন কর্তৃপক্ষ নির্ধারণ করুন", "Definir $w como autoridade de stake e de saque, sem lockup", "Tetapkan $w sebagai otoritas stake dan tarik, tanpa lockup", "$w کو اسٹیک اور واپسی کا اختیار دیں، بغیر لاک اپ")
        }
        is Op.StakeDelegate -> {
            val s = short(o.stake); val v = short(o.vote)
            tr("Delegate account $s to validator $v", "将账户 $s 委托给验证节点 $v", "खाता $s को वैलिडेटर $v को सौंपें", "Delegar la cuenta $s al validador $v", "تفويض الحساب $s للمدقق $v", "Déléguer le compte $s au validateur $v", "$s অ্যাকাউন্টটি ভ্যালিডেটর $v-কে ডেলিগেট করুন", "Delegar a conta $s ao validador $v", "Delegasikan akun $s ke validator $v", "اکاؤنٹ $s کو ویلیڈیٹر $v کو تفویض کریں")
        }
        is Op.StakeDeactivate -> {
            val s = short(o.stake)
            tr("Deactivate stake account $s (withdrawable after cooldown)", "停用质押账户 $s（冷却结束后可提取）", "स्टेक खाता $s निष्क्रिय करें (कूलडाउन के बाद निकासी योग्य)", "Desactivar la cuenta de stake $s (retirable tras enfriamiento)", "إيقاف حساب الرهن $s (قابل للسحب بعد التهدئة)", "Désactiver le compte de stake $s (retirable après refroidissement)", "স্টেক অ্যাকাউন্ট $s নিষ্ক্রিয় করুন", "Desativar a conta de stake $s (o SOL fica sacável após o resfriamento)", "Nonaktifkan akun stake $s (dapat ditarik setelah pendinginan)", "اسٹیک اکاؤنٹ $s غیر فعال کریں")
        }
        is Op.StakeWithdraw -> {
            val l = Fmt.sol(o.lamports); val s = short(o.stake); val t = who(o.to, me)
            tr("Withdraw $l SOL from stake account $s to $t", "从质押账户 $s 提取 $l SOL 至 $t", "स्टेक खाता $s से $t में $l SOL निकालें", "Retirar $l SOL de la cuenta de stake $s a $t", "سحب $l SOL من حساب الرهن $s إلى $t", "Retirer $l SOL du compte de stake $s vers $t", "স্টেক অ্যাকাউন্ট $s থেকে $t-এ $l SOL তুলুন", "Sacar $l SOL da conta de stake $s para $t", "Tarik $l SOL dari akun stake $s ke $t", "اسٹیک اکاؤنٹ $s سے $t کو $l SOL نکالیں")
        }
        is Op.StakeSplit -> {
            val l = Fmt.sol(o.lamports); val s = short(o.stake); val d = short(o.dest)
            tr("Split: move $l SOL from $s to new account $d", "拆分：将 $l SOL 从 $s 移至新账户 $d", "विभाजन: $s से नए खाते $d में $l SOL भेजें", "Dividir: mover $l SOL de $s a la nueva cuenta $d", "تقسيم: نقل $l SOL من $s إلى الحساب الجديد $d", "Diviser : déplacer $l SOL de $s vers le nouveau compte $d", "বিভাজন: $s থেকে নতুন অ্যাকাউন্ট $d-এ $l SOL সরান", "Dividir: mover $l SOL de $s para a nova conta $d", "Pisah: pindahkan $l SOL dari $s ke akun baru $d", "تقسیم: $s سے نئے اکاؤنٹ $d میں $l SOL منتقل کریں")
        }
        is Op.StakeMerge -> {
            val s = short(o.source); val d = short(o.dest)
            tr("Merge account $s into $d (source is closed)", "将账户 $s 合并至 $d（源账户关闭）", "खाता $s को $d में मिलाएँ (स्रोत बंद होगा)", "Unir la cuenta $s en $d (la de origen se cierra)", "دمج الحساب $s في $d (يُغلق المصدر)", "Fusionner le compte $s dans $d (source fermée)", "$s অ্যাকাউন্টটি $d-এ একত্র করুন", "Unir a conta $s na conta $d (a de origem é fechada)", "Gabungkan akun $s ke $d (akun asal ditutup)", "اکاؤنٹ $s کو $d میں ضم کریں")
        }
        is Op.TokenTransfer -> {
            val u = Fmt.units(o.amount, o.decimals); val tk = token(o.mint); val p = program(o.program); val d = short(o.dest)
            tr("Transfer $u $tk ($p) to account $d", "向账户 $d 转账 $u $tk ($p)", "खाता $d को $u $tk ($p) भेजें", "Transferir $u $tk ($p) a la cuenta $d", "تحويل $u $tk ($p) إلى الحساب $d", "Transférer $u $tk ($p) vers le compte $d", "$d অ্যাকাউন্টে $u $tk ($p) পাঠান", "Transferir $u $tk ($p) para a conta $d", "Transfer $u $tk ($p) ke akun $d", "اکاؤنٹ $d کو $u $tk ($p) منتقل کریں")
        }
        is Op.TokenClose -> {
            val a = short(o.account); val d = who(o.dest, me)
            tr("Close empty token account $a; deposit returns to $d", "关闭空代币账户 $a；押金退回至 $d", "खाली टोकन खाता $a बंद करें; जमा $d को लौटेगा", "Cerrar cuenta de token vacía $a; el depósito vuelve a $d", "إغلاق حساب الرمز الفارغ $a؛ تعود الوديعة إلى $d", "Fermer le compte de jeton vide $a ; dépôt rendu à $d", "খালি টোকেন অ্যাকাউন্ট $a বন্ধ করুন; জামানত $d-এ ফিরবে", "Fechar a conta de token vazia $a; o depósito volta para $d", "Tutup akun token kosong $a; deposit kembali ke $d", "خالی ٹوکن اکاؤنٹ $a بند کریں؛ ڈپازٹ $d کو واپس ملے گا")
        }
        is Op.CreateAta -> {
            val w = who(o.owner, me); val tk = token(o.mint)
            tr("Create (if absent) token account of $w for $tk — deposit paid by you", "为 $w 创建（若不存在）$tk 代币账户——押金由您支付", "$w के लिए $tk का टोकन खाता बनाएँ (यदि न हो)", "Crear (si no existe) la cuenta de token de $w para $tk", "إنشاء حساب رمز لـ $w لعملة $tk (إن لم يوجد)", "Créer (si absent) le compte de jeton de $w pour $tk", "$w-এর জন্য $tk টোকেন অ্যাকাউন্ট তৈরি করুন", "Criar (se não existir) a conta de token de $w para $tk — depósito reembolsável pago por você", "Buat (jika belum ada) akun token $w untuk $tk", "$w کے لیے $tk ٹوکن اکاؤنٹ بنائیں")
        }
        is Op.ComputeUnitLimit -> tr("Compute limit: ${o.units} units", "计算上限：${o.units} 单元", "कम्प्यूट सीमा: ${o.units} इकाइयाँ", "Límite de cómputo: ${o.units} unidades", "حد الحوسبة: ${o.units} وحدة", "Limite de calcul : ${o.units} unités", "কম্পিউট সীমা: ${o.units} ইউনিট", "Limite de computação: ${o.units} unidades", "Batas komputasi: ${o.units} unit", "کمپیوٹ کی حد: ${o.units} یونٹس")
        is Op.ComputeUnitPrice -> tr("Priority price: ${o.microLamports} micro-lamports per unit", "优先单价：每单元 ${o.microLamports} 微 lamport", "प्राथमिकता शुल्क: ${o.microLamports} माइक्रो-लैम्पॉर्ट प्रति इकाई", "Precio prioritario: ${o.microLamports} micro-lamports por unidad", "سعر الأولوية: ${o.microLamports} ميكرو-لامبورت لكل وحدة", "Prix prioritaire : ${o.microLamports} micro-lamports par unité", "অগ্রাধিকার হার: প্রতি ইউনিট ${o.microLamports} মাইক্রো-ল্যাম্পোর্ট", "Taxa de prioridade: ${o.microLamports} micro-lamports por unidade", "Biaya prioritas: ${o.microLamports} mikro-lamport per unit", "ترجیحی شرح: ${o.microLamports} مائیکرو لیمپورٹ فی یونٹ")
    }

    private fun who(k: SolanaPublicKey, me: SolanaPublicKey) =
        if (k == me) tr("you", "您", "आप", "ti", "أنت", "vous", "আপনি", "você", "Anda", "آپ") else short(k)

    fun program(p: SolanaPublicKey) = if (p == ProgramIds.TOKEN_2022) "Token-2022" else "SPL Token"

    fun finding(f: Finding): String = when (f) {
        Finding.MALFORMED -> tr("Transaction is malformed.", "交易数据损坏。", "ट्रांज़ैक्शन विकृत है।", "La transacción está corrupta.", "المعاملة تالفة.", "La transaction est corrompue.", "লেনদেনটি ত্রুটিপূর্ণ।", "A transação está corrompida.", "Transaksi rusak.", "ٹرانزیکشن خراب ہے۔")
        Finding.UNSUPPORTED_FORMAT -> tr("Unsupported transaction format.", "不支持的交易格式。", "असमर्थित ट्रांज़ैक्शन प्रारूप।", "Formato de transacción no soportado.", "تنسيق معاملة غير مدعوم.", "Format de transaction non pris en charge.", "অসমর্থিত লেনদেন ফরম্যাট।", "Formato de transação que a Lock Wallet não analisa (só o formato clássico é aceito).", "Format transaksi tidak didukung.", "ناقابلِ سپورٹ ٹرانزیکشن فارمیٹ۔")
        Finding.EXTRA_SIGNER -> tr("Requires another signer besides this wallet.", "除当前钱包外还要求其他签名者。", "इस वॉलेट के अतिरिक्त अन्य हस्ताक्षरकर्ता माँगता है।", "Exige otro firmante además de esta billetera.", "تتطلب موقعاً آخر غير هذه المحفظة.", "Exige un autre signataire.", "অন্য স্বাক্ষরকারী প্রয়োজন।", "Exige outro assinador além desta carteira.", "Meminta penanda tangan lain selain dompet ini.", "اس والیٹ کے علاوہ ایک اور دستخط کنندہ درکار ہے۔")
        Finding.FEE_PAYER_MISMATCH -> tr("Fee payer is not this wallet.", "手续费支付方不是当前钱包。", "शुल्क भुगतानकर्ता यह वॉलेट नहीं है।", "Quien paga la comisión no es esta billetera.", "دافع الرسوم ليس هذه المحفظة.", "Le payeur des frais n’est pas ce portefeuille.", "ফি প্রদানকারী এই ওয়ালেট নয়।", "Quem paga a taxa não é esta carteira.", "Pembayar biaya bukan dompet ini.", "فیس ادا کرنے والا یہ والیٹ نہیں ہے۔")
        Finding.UNKNOWN_PROGRAM -> tr("Calls an unauthorized program.", "调用了未授权的程序。", "अज्ञात प्रोग्राम को कॉल करता है।", "Llama a un programa no permitido.", "تستدعي برنامجاً غير معروف.", "Appelle un programme inconnu.", "অপরিচিত প্রোগ্রাম কল করছে।", "Chama um programa fora da lista que a Lock Wallet sabe analisar.", "Memanggil program di luar daftar aman.", "غیر مجاز پروگرام کو کال کرتا ہے۔")
        Finding.UNKNOWN_INSTRUCTION -> tr("Contains a disallowed instruction.", "包含不允许的指令。", "अमान्य निर्देश शामिल है।", "Contiene una instrucción no permitida.", "تحتوي على تعليمة غير مسموحة.", "Contient une instruction non autorisée.", "অনুমোদিত নয় এমন নির্দেশ রয়েছে।", "Contém uma instrução que a Lock Wallet não permite.", "Berisi instruksi yang tidak diizinkan.", "غیر مجاز ہدایت شامل ہے۔")
        Finding.BAD_ACCOUNTS -> tr("Involved accounts do not match expected layout.", "涉及的账户与预期不符。", "शामिल खाते अपेक्षित से मेल नहीं खाते।", "Las cuentas involucradas no coinciden con lo esperado.", "الحسابات المشاركة لا تطابق المتوقع.", "Les comptes impliqués ne correspondent pas.", "সংশ্লিষ্ট অ্যাকাউন্টগুলো প্রত্যাশিত নয়।", "As contas envolvidas não batem com o esperado.", "Akun yang terlibat tidak sesuai.", "شامل اکاؤنٹس متوقع ترتیب سے مختلف ہیں۔")
        Finding.UNEXPECTED_WRITABLE -> tr("Requests unnecessary write access to an account.", "请求了不必要的账户写入权限。", "अनावश्यक लेखन अनुमति माँगता है।", "Pide permiso de escritura innecesario.", "تطلب صلاحية كتابة غير ضرورية.", "Demande un accès en écriture inutile.", "অপ্রয়োজনীয় রাইট অনুমতি চাচ্ছে।", "Pede permissão de alteração numa conta sem necessidade.", "Meminta izin tulis yang tidak perlu.", "بلا ضرورت تبدیلی کی اجازت مانگ رہا ہے۔")
        Finding.AUTHORITY_NOT_WALLET -> tr("An authority is not this wallet.", "某项权限不属于当前钱包。", "प्राधिकारी यह वॉलेट नहीं है।", "Una autoridad no es esta billetera.", "إحدى الصلاحيات ليست لهذه المحفظة.", "Une autorité n’est pas ce portefeuille.", "কর্তৃপক্ষ এই ওয়ালেট নয়।", "Uma autoridade não é esta carteira.", "Otoritas bukan dompet ini.", "ایک اتھارٹی یہ والیٹ نہیں ہے۔")
        Finding.LOCKUP_OR_CUSTODIAN -> tr("Stake lockup or custodian is unsupported.", "不支持质押锁定或托管人。", "स्टेक लॉकअप या कस्टोडियन समर्थित नहीं।", "Lockup o custodio en stake no soportado.", "القفل الزمني أو الحارس غير مدعوم.", "Lockup ou dépositaire non pris en charge.", "স্টেক লকআপ সমর্থিত নয়।", "Lockup ou custodiante na conta de stake (não suportado).", "Lockup atau kustodian stake tidak didukung.", "اسٹیک لاک اپ یا کسٹوڈین سپورٹ نہیں ہے۔")
        Finding.BAD_DERIVED_ADDRESS -> tr("Incorrect derived address.", "派生地址不正确。", "गलत व्युत्पन्न पता।", "Dirección derivada incorrecta.", "عنوان مشتق غير صحيح.", "Adresse dérivée incorrecte.", "ভুল ডিরাইভড ঠিকানা।", "Endereço derivado incorreto.", "Alamat turunan salah.", "اخذ کردہ ایڈریس غلط ہے۔")
        Finding.STAKE_ACCOUNT_NOT_CREATED_HERE -> tr("Stake account not created in this transaction.", "质押账户并非在此交易中创建。", "स्टेक खाता इस ट्रांज़ैक्शन में नहीं बना।", "Cuenta de stake no creada en esta transacción.", "حساب الرهن لم يُنشأ في هذه المعاملة.", "Compte de stake non créé dans cette transaction.", "স্টেক অ্যাকাউন্ট এই লেনদেনে তৈরি হয়নি।", "Conta de stake não criada nesta transação.", "Akun stake tidak dibuat di transaksi ini.", "اسٹیک اکاؤنٹ اس ٹرانزیکشن میں نہیں بنایا گیا۔")
        Finding.DUPLICATE_COMPUTE_BUDGET -> tr("Duplicate compute budget configuration.", "重复的计算预算配置。", "दोहराया गया शुल्क विन्यास।", "Configuración de cómputo duplicada.", "إعدادات ميزانية الحوسبة مكررة.", "Configuration de budget dupliquée.", "ডুপ্লিকেট ফি কনফিগারেশন।", "Configuração de taxa repetida.", "Konfigurasi biaya ganda.", "فیس کی ترتیب دہرائی گئی ہے۔")
        Finding.COMPUTE_LIMIT_TOO_HIGH -> tr("Requests compute above network maximum.", "请求的计算单元超出网络上限。", "नेटवर्क सीमा से अधिक कम्प्यूट माँगता है।", "Pide cómputo por encima del máximo de la red.", "تطلب حوسبة أعلى من الحد الأقصى للشبكة.", "Demande un calcul supérieur au maximum.", "সর্বোচ্চ সীমার বেশি কম্পিউট চাচ্ছে।", "Pede processamento acima do máximo da rede.", "Meminta komputasi di atas batas jaringan.", "نیٹ ورک کی حد سے زیادہ کمپیوٹ مانگ رہا ہے۔")
        Finding.CLOSE_TO_THIRD_PARTY -> tr("Deposit would go to a third party.", "退回押金将发送给第三方。", "जमा राशि किसी तीसरे पक्ष को जाएगी।", "El depósito iría a otra persona.", "ستذهب الوديعة لطرف ثالث.", "Le dépôt irait à un tiers.", "জামানত অন্য কারো কাছে যাবে।", "O depósito iria para outra pessoa.", "Deposit akan dikirim ke pihak lain.", "ڈپازٹ کسی تیسرے فریق کو جائے گا۔")
        Finding.SELF_TRANSFER -> tr("Source and destination are identical.", "发送方与接收方相同。", "स्रोत और गंतव्य समान हैं।", "Origen y destino iguales.", "المصدر والوجهة متطابقان.", "Source et destination identiques.", "উৎস এবং গন্তব্য একই।", "Origem e destino iguais.", "Asal dan tujuan sama.", "بھیجنے اور وصول کرنے والا ایڈریس ایک ہی ہے۔")
        Finding.ZERO_AMOUNT -> tr("Zero amount.", "金额为零。", "शून्य राशि।", "Monto cero.", "المبلغ صفر.", "Montant nul.", "শূন্য পরিমাণ।", "Valor zero.", "Jumlah nol.", "رقم صفر ہے۔")
        Finding.TOKEN_UNVERIFIED_CONTEXT -> tr("Token metadata mismatches on-chain mint/owner/program.", "代币数据与链上不符。", "टोकन डेटा नेटवर्क से मेल नहीं खाता।", "Los datos del token no coinciden con la red.", "بيانات الرمز لا تطابق الشبكة.", "Les données du jeton ne correspondent pas au réseau.", "টোকেনের তথ্য নেটওয়ার্কের সাথে মেলেনি।", "Dados do token não conferem com a rede (mint, dono ou programa).", "Data token tidak cocok dengan jaringan.", "ٹوکن کا ڈیٹا نیٹ ورک سے مطابقت نہیں رکھتا۔")
        Finding.TOKEN_POLICY_BLOCKED -> tr("Token carries risky extensions and is blocked.", "代币包含高风险扩展，已被安全策略拦截。", "जोखिम भरे एक्सटेंशन के कारण टोकन अस्वीकृत।", "Token con extensiones riesgosas, rechazado.", "رمز بميزات خطرة، مرفوض أمنياً.", "Jeton à extensions risquées, refusé.", "ঝুঁকিপূর্ণ টোকেন, নীতিমালায় প্রত্যাখ্যাত।", "Token com recursos arriscados, recusado pela política de tokens.", "Token berfitur berisiko, ditolak kebijakan.", "خطرناک فیچرز والا ٹوکن پالیسی کے تحت مسترد۔")
        Finding.TOKEN_DECIMALS_MISMATCH -> tr("Decimals do not match mint.", "小数位数与铸币账户不符。", "दशमलव मिंट से मेल नहीं खाते।", "Los decimales no coinciden con la mint.", "المنازل العشرية تختلف عن العملة.", "Les décimales diffèrent de la mint.", "দশমিক সংখ্যা মিন্টের সাথে মেলেনি।", "Casas decimais divergem da mint.", "Desimal berbeda dari mint.", "اعشاریہ منٹ سے مختلف ہے۔")
        Finding.UNKNOWN_VALIDATOR -> S.UNKNOWN_VALIDATOR
        Finding.EMPTY -> tr("Empty transaction.", "空交易。", "खाली ट्रांज़ैक्शन।", "Transacción vacía.", "معاملة فارغة.", "Transaction vide.", "খালি লেনদেন।", "Transação vazia.", "Transaksi kosong.", "خالی ٹرانزیکشن۔")
        Finding.PRIORITY_FEE -> tr("Includes priority fee for faster inclusion.", "包含优先费以加快上链。", "तेज़ प्रोसेसिंग हेतु प्राथमिकता शुल्क शामिल है।", "Incluye comisión de prioridad para entrar antes.", "تتضمن رسوم أولوية للتنفيذ الأسرع.", "Inclut des frais de priorité.", "দ্রুত অন্তর্ভুক্তির জন্য অগ্রাধিকার ফি যুক্ত।", "Inclui taxa de prioridade (para entrar mais rápido na fila).", "Termasuk biaya prioritas agar lebih cepat diproses.", "تیز شمولیت کے لیے ترجیحی فیس شامل ہے۔")
        Finding.WITHDRAW_TO_OTHER -> tr("Withdrawal goes to another address, not yours.", "提取目标为其他地址，而非当前钱包。", "निकासी किसी अन्य पते पर जा रही है।", "El retiro va a otra dirección, no a ti.", "السحب يذهب لعنوان آخر وليس لك.", "Le retrait va vers une autre adresse.", "উত্তোলন অন্য ঠিকানায় যাচ্ছে।", "O saque vai para outro endereço, não para você.", "Penarikan menuju alamat lain, bukan milik Anda.", "واپسی کسی دوسرے ایڈریس پر جا رہی ہے۔")
        Finding.DELINQUENT_VALIDATOR -> S.VALIDATOR_DELINQUENT
        Finding.TOKEN_DELEGATE_SET -> tr("Your token account has an active delegate.", "您的代币账户存在授权代表。", "आपके टोकन खाते पर एक डेलिगेट सक्रिय है।", "Tu cuenta de token tiene un delegado activo.", "حساب الرمز لديك عليه مفوض نشط.", "Votre compte de jeton a un délégué actif.", "টোকেন অ্যাকাউন্টে একজন ডেলিগেট যুক্ত আছে।", "Sua conta de token tem um delegado que pode mover parte do saldo.", "Akun token Anda memiliki delegasi aktif.", "آپ کے ٹوکن اکاؤنٹ پر ایک ڈیلیگیٹ مقرر ہے۔")
        Finding.MINT_FREEZE_AUTHORITY -> tr("The issuer can freeze accounts of this token.", "发行方有权冻结此代币账户。", "जारीकर्ता इस टोकन के खातों को फ़्रीज़ कर सकता है।", "El emisor puede congelar cuentas de este token.", "يمكن للمُصدر تجميد حسابات هذا الرمز.", "L’émetteur peut geler les comptes de ce jeton.", "ইস্যুকারী এই টোকেনের অ্যাকাউন্ট ফ্রিজ করতে পারে।", "O emissor pode congelar contas deste token.", "Penerbit dapat membekukan akun token ini.", "جاری کنندہ اس ٹوکن کے اکاؤنٹس منجمد کر سکتا ہے۔")
        Finding.NEW_RECIPIENT_ACCOUNT -> tr("New recipient account.", "收款方为新账户。", "नया प्राप्तकर्ता खाता।", "Cuenta destinataria nueva.", "حساب مستلم جديد.", "Nouveau compte destinataire.", "নতুন প্রাপক অ্যাকাউন্ট।", "Conta de destino nova.", "Akun penerima baru.", "نیا وصول کنندہ اکاؤنٹ۔")
        Finding.FEE_TOO_HIGH -> tr("Priority fee exceeds safety cap (0.005 SOL).", "优先费超出安全上限 (0.005 SOL)。", "प्राथमिकता शुल्क सुरक्षा सीमा (0.005 SOL) से अधिक है।", "La comisión prioritaria supera el límite de seguridad (0,005 SOL).", "رسوم الأولوية تتجاوز سقف الأمان (0.005 SOL).", "Les frais de priorité dépassent la limite (0,005 SOL).", "অগ্রাধিকার ফি নিরাপত্তা সীমা (0.005 SOL) ছাড়িয়েছে।", "A taxa de prioridade passa do limite de segurança (0,005 SOL). Isso pode ser uma tentativa de esvaziar a carteira.", "Biaya prioritas melebihi batas keamanan (0,005 SOL).", "ترجیحی فیس حفاظتی حد (0.005 SOL) سے زیادہ ہے۔")
    }

    fun blocker(b: PrepBlocker): String = when (b) {
        PrepBlocker.BUSY -> tr(
            "This wallet has a pending transaction. Wait for confirmation or verified expiry before sending again.",
            "此钱包有一笔待确认的交易。请等待确认或核实交易已过期后再发送。",
            "इस वॉलेट का एक लेनदेन लंबित है। दोबारा भेजने से पहले पुष्टि या सत्यापित समाप्ति की प्रतीक्षा करें।",
            "Esta billetera tiene una transacción pendiente. Espera a que se confirme o se verifique que ha caducado antes de volver a enviar.",
            "لدى هذه المحفظة معاملة معلقة. انتظر تأكيدها أو التحقق من انتهاء صلاحيتها قبل الإرسال مجددًا.",
            "Ce portefeuille a une transaction en attente. Attendez sa confirmation ou la vérification de son expiration avant tout nouvel envoi.",
            "এই ওয়ালেটের একটি লেনদেন অপেক্ষমাণ। আবার পাঠানোর আগে নিশ্চিতকরণ বা মেয়াদ শেষ হওয়ার যাচাই পর্যন্ত অপেক্ষা করুন।",
            "Esta carteira tem uma transação pendente. Aguarde a confirmação ou a verificação de que ela expirou antes de enviar novamente.",
            "Dompet ini memiliki transaksi tertunda. Tunggu konfirmasi atau pastikan transaksi sudah kedaluwarsa sebelum mengirim lagi.",
            "اس والیٹ کی ایک ٹرانزیکشن زیرِ التوا ہے۔ دوبارہ بھیجنے سے پہلے تصدیق یا میعاد ختم ہونے کی توثیق کا انتظار کریں۔",
        )
        PrepBlocker.TOO_LARGE -> tr("Transaction exceeds maximum wire size.", "交易体积超出上限。", "ट्रांज़ैक्शन बहुत बड़ा है।", "Transacción demasiado grande.", "المعاملة كبيرة جداً.", "Transaction trop volumineuse.", "লেনদেনটি অতিরিক্ত বড়।", "Transação grande demais.", "Transaksi terlalu besar.", "ٹرانزیکشن بہت بڑی ہے۔")
        PrepBlocker.ANALYZER -> tr("Security analyzer refused this transaction.", "安全分析器拒绝了此交易。", "सुरक्षा विश्लेषक ने इसे अस्वीकार किया।", "El analizador de seguridad rechazó esta transacción.", "رفض محلل الأمان هذه المعاملة.", "L’analyseur de sécurité a refusé cette transaction.", "নিরাপত্তা বিশ্লেষক লেনদেনটি প্রত্যাখ্যান করেছে।", "O analisador de segurança recusou esta transação.", "Penganalisis keamanan menolak transaksi ini.", "سیکیورٹی تجزیہ کار نے یہ ٹرانزیکشن مسترد کر دی۔")
        PrepBlocker.FEE_UNAVAILABLE -> tr("Could not calculate fee. Blocked for safety.", "无法计算手续费，已安全拦截。", "शुल्क गणना विफल। सुरक्षा हेतु रोका गया।", "No se pudo calcular la comisión. Bloqueado.", "تعذر حساب الرسوم. تم الحظر للأمان.", "Impossible de calculer les frais. Bloqué.", "ফি গণনা করা যায়নি। ব্লক করা হয়েছে।", "Não foi possível calcular a taxa. Bloqueado por segurança.", "Gagal menghitung biaya. Diblokir.", "فیس کا حساب ممکن نہ ہو سکا۔ بلاک کر دیا گیا۔")
        PrepBlocker.SIMULATION_FAILED -> tr("Simulation failed: the network would reject this transaction.", "模拟执行失败：链上将会拒绝此交易。", "सिमुलेशन विफल: नेटवर्क इसे अस्वीकार कर देगा।", "La simulación falló: la red rechazaría esta transacción.", "فشلت المحاكاة: سترفض الشبكة هذه المعاملة.", "La simulation a échoué : le réseau rejetterait la transaction.", "সিমুলেশন ব্যর্থ: নেটওয়ার্ক এটি প্রত্যাখ্যান করবে।", "A simulação falhou: a rede recusaria esta transação.", "Simulasi gagal: jaringan akan menolak transaksi ini.", "سمولیشن ناکام: نیٹ ورک اس ٹرانزیکشن کو مسترد کر دے گا۔")
        PrepBlocker.FEE_OVER_CAP -> tr("The network fee would exceed your fee limit. Nothing was signed.", "网络费将超过你设定的上限，未签名。", "नेटवर्क शुल्क आपकी सीमा से अधिक होगा। कुछ भी हस्ताक्षरित नहीं हुआ।", "La comisión superaría tu límite. No se firmó nada.", "ستتجاوز الرسوم الحد الذي حددته. لم يُوقّع شيء.", "Les frais dépasseraient votre plafond. Rien n’a été signé.", "নেটওয়ার্ক ফি আপনার সীমা ছাড়াবে। কিছুই স্বাক্ষরিত হয়নি।", "A taxa de rede passaria do seu limite. Nada foi assinado.", "Biaya jaringan akan melebihi batas Anda. Tidak ada yang ditandatangani.", "نیٹ ورک فیس آپ کی حد سے بڑھ جائے گی۔ کچھ دستخط نہیں ہوا۔")
        PrepBlocker.SIMULATION_UNAVAILABLE -> tr("Could not simulate right now (offline). Without simulation, nothing is signed.", "当前无法模拟（离线）。未经模拟测试绝不签名。", "अभी सिमुलेशन संभव नहीं (ऑफ़लाइन)। बिना जाँच हस्ताक्षर नहीं होते।", "No se pudo simular ahora (sin conexión). Sin prueba nada se firma.", "تعذرت المحاكاة الآن. بدون اختبار لا يُوقّع شيء.", "Impossible de simuler hors ligne. Sans test, rien n’est signé.", "এখন সিমুলেট করা যায়নি। পরীক্ষা ছাড়া স্বাক্ষর করা হয় না।", "Não foi possível testar a transação agora (sem conexão). Sem teste, nada é assinado.", "Gagal melakukan simulasi saat ini. Tanpa uji, tidak ada tanda tangan.", "اس وقت سمولیشن ممکن نہیں۔ ٹیسٹ کے بغیر دستخط نہیں ہوتے۔")
    }

    fun state(s: TransactionState): String = when (s) {
        TransactionState.DRAFT -> tr(
            "• draft", "• 草稿", "• मसौदा", "• borrador", "• مسودة",
            "• brouillon", "• খসড়া", "• rascunho", "• draf", "• مسودہ",
        )
        TransactionState.PREPARED -> tr(
            "• prepared", "• 已准备", "• तैयार", "• preparada", "• جاهزة",
            "• préparée", "• প্রস্তুত", "• preparada", "• disiapkan", "• تیار شدہ",
        )
        TransactionState.SIMULATED -> tr(
            "• simulated", "• 已模拟", "• सिमुलेशन पूरा", "• simulada", "• تمت المحاكاة",
            "• simulée", "• সিমুলেশন সম্পন্ন", "• simulada", "• disimulasikan", "• سمولیشن مکمل",
        )
        TransactionState.AWAITING_AUTHORIZATION -> tr(
            "• awaiting authorization", "• 等待授权", "• अनुमति की प्रतीक्षा", "• pendiente de autorización", "• بانتظار التفويض",
            "• en attente d’autorisation", "• অনুমোদনের অপেক্ষায়", "• aguardando autorização", "• menunggu otorisasi", "• اجازت کا انتظار",
        )
        TransactionState.SIGNED -> tr("• signed", "• 已签名", "• हस्ताक्षरित", "• firmada", "• موقعة", "• signée", "• স্বাক্ষরিত", "• assinada", "• ditandatangani", "• دستخط شدہ")
        TransactionState.SUBMITTED -> tr("• submitted", "• 已提交", "• भेजा गया", "• enviada", "• مرسلة", "• envoyée", "• প্রেরিত", "• enviada", "• terkirim", "• بھیجا گیا")
        TransactionState.PROCESSED -> tr("• processed", "• 已处理", "• प्रोसेस्ड", "• procesada", "• معالجة", "• traitée", "• প্রক্রিয়াকৃত", "• processada", "• diproses", "• پروسیس شدہ")
        TransactionState.CONFIRMED -> tr("✓ confirmed", "✓ 已确认", "✓ पुष्ट", "✓ confirmada", "✓ مؤكدة", "✓ confirmée", "✓ নিশ্চিত", "✓ confirmada", "✓ dikonfirmasi", "✓ تصدیق شدہ")
        TransactionState.FINALIZED -> tr("✓ finalized", "✓ 已最终确认", "✓ अंतिम", "✓ finalizada", "✓ نهائية", "✓ finalisée", "✓ চূড়ান্ত", "✓ finalizada", "✓ final", "✓ حتمی")
        TransactionState.FAILED -> tr("✕ failed", "✕ 失败", "✕ विफल", "✕ falló", "✕ فشلت", "✕ échouée", "✕ ব্যর্থ", "✕ falhou", "✕ gagal", "✕ ناکام")
        TransactionState.EXPIRED -> tr(
            "✕ expired (not included)", "✕ 已过期（未上链）", "✕ समय-सीमा समाप्त (ब्लॉक में शामिल नहीं)",
            "✕ caducada (no incluida)", "✕ انتهت صلاحيتها (لم تُدرج)", "✕ expirée (non incluse)",
            "✕ মেয়াদ শেষ (ব্লকে অন্তর্ভুক্ত হয়নি)", "✕ expirou (não incluída)", "✕ kedaluwarsa (tidak masuk blok)",
            "✕ میعاد ختم (بلاک میں شامل نہیں ہوئی)",
        )
        TransactionState.UNKNOWN -> tr("? awaiting confirmation", "? 等待确认", "? पुष्टि की प्रतीक्षा", "? esperando confirmación", "? بانتظار التأكيد", "? en attente de confirmation", "? নিশ্চিতকরণের অপেক্ষায়", "? aguardando confirmação", "? menunggu konfirmasi", "? تصدیق کا انتظار")
        TransactionState.CANCELLED -> tr("– cancelled", "– 已取消", "– रद्द", "– cancelada", "– ملغاة", "– annulée", "– বাতিল", "– cancelada", "– dibatalkan", "– منسوخ")
    }

    fun commitment(c: String) = when (c) {
        "finalized" -> state(TransactionState.FINALIZED)
        "confirmed" -> state(TransactionState.CONFIRMED)
        else -> state(TransactionState.PROCESSED)
    }

    /**
     * Localized reason for an on-chain failure. The node's error is raw technical JSON (e.g. an InstructionError
     * tuple); it is never shown verbatim. Unknown errors add nothing: the explorer link holds the full detail.
     */
    fun failure(err: String?): String? {
        val e = err ?: return null
        return when {
            "InsufficientFundsForRent" in e -> S.NET_RENT
            "InsufficientFunds" in e || "AccountNotFound" in e -> S.NET_INSUFFICIENT
            else -> null
        }
    }
}
