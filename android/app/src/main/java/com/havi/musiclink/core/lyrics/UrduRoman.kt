package com.havi.musiclink.core.lyrics

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * Urdu lyrics in Roman Urdu, the way people type it ("teri judai mein dil roye").
 *
 * Urdu doesn't write its short vowels (تیری جدائی = "t-y-r-y j-d-a-y"), so a letter-by-letter
 * transform (ICU's "Arabic-Latin" gave "tyry jdayy") can't read it. Most of a song is a few
 * hundred common words, so those come from [WORDS]; anything else gets a rough letter-by-letter
 * guess with likely vowels ([guess]). میں is both "main" (I) and "mein" (in): "main" at the start of
 * a line, "mein" elsewhere.
 */
object UrduRoman {
    fun romanize(line: String): String {
        val out = StringBuilder()
        var first = true
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (isUrduLetter(c)) {
                var j = i
                while (j < line.length && (isUrduLetter(line[j]) || isMark(line[j]))) j++
                val word = normalize(line.substring(i, j))
                out.append(if (word == "میں") (if (first) "main" else "mein") else WORDS[word] ?: guess(word))
                first = false
                i = j
            } else {
                out.append(PUNCT[c] ?: c)
                if (c.isLetterOrDigit()) first = false
                i++
            }
        }
        return out.toString()
    }

    /** One spelling of a word: no vowel marks or tatweel, one form of yeh, kaf and heh. */
    fun normalize(word: String): String {
        val sb = StringBuilder()
        for (c in word) {
            if (isMark(c)) continue
            sb.append(
                when (c) {
                    'ي', 'ى' -> 'ی' // Arabic yeh -> Farsi/Urdu yeh
                    'ك' -> 'ک' // Arabic kaf -> keheh
                    'ه', 'ۂ', 'ة' -> 'ہ' // heh forms -> heh goal
                    'أ', 'إ' -> 'ا' // alif with hamza -> alif
                    else -> c
                },
            )
        }
        return sb.toString()
    }

    private fun isMark(c: Char) = c in 'ً'..'ٟ' || c == 'ٰ' || c == 'ـ' || c == '‌' || c == '‍'
    private fun isUrduLetter(c: Char) = (c in 'ء'..'ي' || c in 'ٱ'..'ۓ') && !isMark(c)

    private val PUNCT = mapOf('،' to ',', '؟' to '?', '۔' to '.', '؛' to ';')

    // ---- the guess for words not in the list ----------------------------------------------------

    private const val ALEF = 'ا'
    private const val ALEF_MADDA = 'آ'
    private const val WAW = 'و'
    private const val YEH = 'ی'
    private const val BARI_YEH = 'ے'
    private const val HEH = 'ہ'
    private const val DO_CHASHMI = 'ھ'
    private const val NOON_GHUNNA = 'ں'

    private val CONS = mapOf(
        'ب' to "b", 'پ' to "p", 'ت' to "t", 'ٹ' to "t", 'ث' to "s", 'ج' to "j", 'چ' to "ch", 'ح' to "h", 'خ' to "kh",
        'د' to "d", 'ڈ' to "d", 'ذ' to "z", 'ر' to "r", 'ڑ' to "r", 'ز' to "z", 'ژ' to "zh", 'س' to "s", 'ش' to "sh",
        'ص' to "s", 'ض' to "z", 'ط' to "t", 'ظ' to "z", 'ع' to "", 'غ' to "gh", 'ف' to "f", 'ق' to "q", 'ک' to "k",
        'گ' to "g", 'ل' to "l", 'م' to "m", 'ن' to "n", HEH to "h", 'ء' to "", 'ئ' to "",
    )

    /** A rough reading: consonants as written, و/ی as vowels between consonants, an "a" where Urdu skips one. */
    fun guess(word: String): String {
        val sb = StringBuilder()
        val n = word.length
        var prevConsonant = false
        for (k in 0 until n) {
            val c = word[k]
            val last = k == n - 1
            when (c) {
                ALEF_MADDA -> { sb.append("aa"); prevConsonant = false }
                ALEF -> { sb.append(if (k == 0) "a" else "a"); prevConsonant = false }
                WAW -> {
                    sb.append(if (k == 0) "w" else if (prevConsonant || last) "o" else "w")
                    prevConsonant = k == 0
                }
                YEH -> {
                    sb.append(if (k == 0) "y" else if (last) "i" else if (prevConsonant) "ee" else "y")
                    prevConsonant = k == 0
                }
                BARI_YEH -> { sb.append("e"); prevConsonant = false }
                NOON_GHUNNA -> { sb.append("n"); prevConsonant = false }
                DO_CHASHMI -> sb.append("h") // aspiration: بھ = bh
                HEH -> {
                    if (last && k > 0) sb.append("a") else sb.append("h") // a final ہ after a consonant reads "a"
                    prevConsonant = !last
                }
                else -> {
                    val latin = CONS[c] ?: ""
                    // two consonants in a row at the start of a word: Urdu skipped a short vowel
                    if (prevConsonant && k == 1) sb.append("a")
                    sb.append(latin)
                    prevConsonant = latin.isNotEmpty()
                }
            }
        }
        return sb.toString()
    }

    // ---- common song words ------------------------------------------------------------------------
    // (normalized spelling -> Roman Urdu). Hindi and Urdu share most song words.
    private val WORDS: Map<String, String> = buildMap {
        fun add(text: String) {
            for (pair in text.trim().split(Regex("""\s*,\s*"""))) {
                if (pair.isBlank()) continue
                val parts = pair.trim().split(Regex("""\s+"""), limit = 2)
                put(normalize(parts[0]), parts[1])
            }
        }
        // pronouns and possessives
        add(
            """تو tu, تم tum, ہم hum, آپ aap, وہ woh, یہ yeh, مجھے mujhe, تجھے tujhe, ہمیں humein, تمہیں tumhein,
            انہیں unhein, اسے use, اس is, ان in, مجھ mujh, تجھ tujh, میرا mera, میری meri, میرے mere, تیرا tera,
            تیری teri, تیرے tere, ہمارا hamara, ہماری hamari, ہمارے hamare, تمہارا tumhara, تمہاری tumhari,
            تمہارے tumhare, اپنا apna, اپنی apni, اپنے apne, کوئی koi, کسی kisi, کچھ kuch, سب sab, سارا sara,
            ساری sari, سارے sare, جو jo, جس jis, کون kaun""",
        )
        // little words
        add(
            """کا ka, کی ki, کے ke, کو ko, سے se, نے ne, پر par, پہ pe, تک tak, بھی bhi, ہی hi, نہ na, نہیں nahin,
            مت mat, اور aur, یا ya, پھر phir, اب ab, جب jab, تب tab, کب kab, کیا kya, کیوں kyun, کیسے kaise,
            کیسا kaisa, کیسی kaisi, کہاں kahan, یہاں yahan, وہاں wahan, جہاں jahan, ساتھ saath, بن bin, بنا bina,
            بغیر baghair, لیے liye, لئے liye, جیسے jaise, ایسے aise, ایسا aisa, ایسی aisi, ویسے waise, بہت bohat,
            ذرا zara, زرا zara, اگر agar, مگر magar, لیکن lekin, کبھی kabhi, ہمیشہ hamesha, آج aaj, کل kal,
            اب ab, ابھی abhi, تبھی tabhi, یوں yun, کہ ke, ہر har, بس bas, صرف sirf, کتنا kitna, کتنی kitni,
            اتنا itna, اتنی itni, تھوڑا thoda, زیادہ zyada, کم kam, اے ae, او o, ہائے haaye, ہاں haan, جی ji,
            سنو suno, چلو chalo""",
        )
        // verbs
        add(
            """ہے hai, ہیں hain, ہوں hoon, ہو ho, تھا tha, تھی thi, تھے the, ہوا hua, ہوئی hui, ہوئے hue, ہوگا hoga,
            ہوگی hogi, ہونا hona, ہوتا hota, ہوتی hoti, ہوتے hote, کر kar, کرو karo, کرنا karna, کرتا karta,
            کرتی karti, کرتے karte, کرے kare, کریں karein, جا ja, جاؤ jao, جانا jana, جاتا jata, جاتی jati,
            جاتے jate, جائے jaye, جائیں jayein, گیا gaya, گئی gayi, گئے gaye, آ aa, آؤ aao, آنا aana, آتا aata,
            آتی aati, آتے aate, آیا aaya, آئی aayi, آئے aaye, دے de, دو do, دینا dena, دیا diya, دی di, دیے diye,
            دیتا deta, دیتی deti, لے le, لو lo, لینا lena, لیا liya, کہا kaha, کہو kaho, کہنا kehna, کہتا kehta,
            کہتی kehti, کہتے kehte, سن sun, سنا suna, سنی suni, دیکھ dekh, دیکھو dekho, دیکھا dekha, دیکھی dekhi,
            ملا mila, ملی mili, ملے mile, ملنا milna, مل mil, رہا raha, رہی rahi, رہے rahe, رہنا rehna, رہو raho,
            چل chal, چلا chala, چلی chali, چلے chale, چلنا chalna, رو ro, رونا rona, رویا roya, روئی royi,
            روئے roye, روتے rote, روتا rota, روتی roti, ہنس hans, ہنسنا hansna, سوچ soch, سوچا socha, چاہا chaha,
            چاہیے chahiye, چاہتا chahta, چاہتی chahti, چاہتے chahte, جینا jeena, جیتا jeeta, مرنا marna, مر mar,
            لگا laga, لگی lagi, لگے lage, لگتا lagta, لگتی lagti, سکتا sakta, سکتی sakti, سکے sake, بتا bata,
            بتاؤ batao, بول bol, بولو bolo, بولا bola, ٹوٹا toota, ٹوٹی tooti, ٹوٹے toote, توڑ tod, توڑا toda,
            چھوڑ chhod, چھوڑو chhodo, چھوڑا chhoda, چھوڑی chhodi, چھوڑے chhode, بیٹھا baitha, سو so, ڈوبا dooba,
            ڈوبی doobi, ڈوبے doobe, جلا jala, جلی jali, جلے jale, ناچ naach, ناچو naacho, ناچے naache, جھوم jhoom,
            مسکرا muskura, مسکرائے muskuraye, مسکرانا muskurana, تڑپ tadap, تڑپا tadpa""",
        )
        // nouns and the rest
        add(
            """دل dil, جان jaan, جانم jaanam, پیار pyaar, پیارا pyaara, پیاری pyaari, پیارے pyaare, عشق ishq,
            محبت mohabbat, محبوب mehboob, محبوبہ mehbooba, صنم sanam, یار yaar, دلبر dilbar, دلدار dildaar,
            دیوانہ deewana, دیوانی deewani, دیوانے deewane, عاشق aashiq, عاشقی aashiqui, ساجن saajan, سجنا sajna,
            ماہی mahi, ماہیا mahiya, پیا piya, ہمسفر humsafar, چاہت chahat, آنکھ aankh, آنکھیں aankhein,
            آنکھوں aankhon, آنسو aansu, آنسوؤں aansuon, درد dard, غم gham, خوشی khushi, خوشیاں khushiyan,
            زندگی zindagi, خواب khwaab, خوابوں khwaabon, سپنا sapna, سپنے sapne, چاند chaand, چاندنی chaandni,
            تارے taare, تاروں taaron, ستارے sitaare, ستاروں sitaaron, ستارہ sitara, روشنی roshni, رات raat,
            راتیں raatein, دن din, صبح subah, شام shaam, بارش baarish, ہوا hawa, ہوائیں hawayein, دنیا duniya,
            جہان jahaan, لمحہ lamha, لمحے lamhe, وقت waqt, پل pal, بات baat, باتیں baatein, نام naam, چہرہ chehra,
            ہونٹ hont, ہاتھ haath, سانس saans, سانسیں saansein, دھڑکن dhadkan, نشہ nasha, شراب sharaab,
            پاگل pagal, تنہا tanha, تنہائی tanhai, جدائی judai, یاد yaad, یادیں yaadein, یادوں yaadon,
            انتظار intezaar, وفا wafa, بےوفا bewafa, قسم qasam, دعا dua, خدا khuda, رب rab, اللہ Allah, مولا maula,
            نور noor, حسن husn, جنون junoon, سفر safar, منزل manzil, راستہ raasta, راستے raaste, راہ raah,
            گھر ghar, شہر shehar, دور door, دوری doori, پاس paas, خوشبو khushboo, پھول phool, گلاب gulaab,
            دریا darya, سمندر samandar, آسمان aasmaan, زمین zameen, آگ aag, پانی paani, ساون saawan, موسم mausam,
            بہار bahaar, نیند neend, لوری lori, سویرا savera, اندھیرا andhera, اجالا ujaala, کہانی kahani,
            گیت geet, نغمہ naghma, ساز saaz, رقص raqs, جشن jashn, مستی masti, دھوم dhoom, غصہ ghussa, نفرت nafrat,
            جنگ jang, دشمن dushman, ادھورا adhoora, ادھوری adhoori, زخم zakhm, فاصلے faasle, خاموشی khamoshi,
            اداس udaas, اکیلا akela, اکیلی akeli, اکیلے akele, مسکان muskaan, ہنسی hansi, چمک chamak,
            اچھا achha, اچھی achhi, برا bura, نیا naya, نئی nayi, نئے naye, پرانا purana, پہلا pehla,
            پہلی pehli, آخری aakhri, سچ sach, جھوٹ jhoot, مدہوش madhosh, بےہوش behosh, باؤلا baawla, دل‌بر dilbar,
            ٹھمکا thumka, بھنگڑا bhangra, کھو kho, کھویا khoya, کھوئی khoyi, کھوئے khoye""",
        )
    }
}
