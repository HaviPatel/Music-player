package com.havi.musiclink.core.lyrics

import java.text.Normalizer

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * The feeling in a lyric line (v1.5 §13), for the display's eyes: heart eyes for "pyaar", tears for
 * "aansu", star eyes for "sitaare"... English, Hindi and Urdu, in any script.
 *
 *  * One list of feeling words per mood in four spellings at once: English, Hinglish / Roman Urdu
 *    (the way people type it), Devanagari and Urdu script. Hindi and Urdu share most song words.
 *  * Words are boiled down before comparing, so spellings that sound the same match: pyaar = pyar =
 *    pyaaar, ishq = ishk, mohabbat = mohabat, zindagi = jindagi; Devanagari without nukta /
 *    chandrabindu differences; Urdu without vowel marks, one form of yeh / kaf / heh.
 *  * An entry ending in * matches word endings too (sitar* → sitaare, sitaron).
 *  * Phrases beat single words: "dil toota" (heartbreak) is sad although "dil" is love.
 *  * Strong words count 2, weak ones 1 (dil, heart, baby, yaad...): a line needs 2, so "dil mein hai
 *    tu" alone shows nothing. Ties: sad > love > party > happy > shine > dizzy > angry > sleepy.
 * No grammar: "neend na aaye" (can't sleep) still reads as sleepy.
 */
object LyricMoods {
    // wire values (PROTOCOL.md §13)
    const val NONE = 0
    const val LOVE = 1
    const val SAD = 2
    const val HAPPY = 3
    const val PARTY = 4
    const val SHINE = 5
    const val ANGRY = 6
    const val DIZZY = 7
    const val SLEEPY = 8

    fun name(mood: Int): String = NAMES.getOrElse(mood) { "?" }

    /** The line's mood, or [NONE]. */
    fun of(line: String): Int {
        val toks = tokens(line)
        if (toks.isEmpty()) return NONE
        val used = BooleanArray(toks.size)
        val score = IntArray(NAMES.size)
        for ((mood, phrases) in PHRASES) { // phrases first
            for (p in phrases) {
                var i = 0
                while (i + p.size <= toks.size) {
                    val hit = p.indices.all { k ->
                        !used[i + k] && (toks[i + k] == p[k] || (k == p.size - 1 && toks[i + k].startsWith(p[k])))
                    }
                    if (hit) {
                        for (k in p.indices) used[i + k] = true
                        score[mood] += 3
                        i += p.size
                    } else {
                        i++
                    }
                }
            }
        }
        for ((i, t) in toks.withIndex()) {
            if (used[i]) continue
            for ((mood, table) in TABLE) {
                when {
                    table.strong.hit(t) -> { score[mood] += 2; break }
                    table.weak.hit(t) -> { score[mood] += 1; break }
                }
            }
        }
        val best = score.max()
        if (best < 2) return NONE
        return TIE_ORDER.first { score[it] == best }
    }

    /** A word boiled down so spellings of the same sound compare equal (exposed for tests). */
    fun skeleton(word: String): String {
        if (word.any { it in 'ऀ'..'ॿ' }) {
            val w = Normalizer.normalize(word, Normalizer.Form.NFD).replace("़", "")
            return w.replace('ँ', 'ं').replace("‌", "").replace("‍", "")
        }
        if (word.any { it in '؀'..'ۿ' }) return UrduRoman.normalize(word)
        var w = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        w = w.filter { it in 'a'..'z' }
        for ((a, b) in LATIN_FOLDS) w = w.replace(a, b)
        return DOUBLED.replace(w) { it.value.substring(0, 1) }
    }

    private fun tokens(text: String): List<String> = TOKEN.findAll(text).map { skeleton(it.value) }.filter { it.isNotEmpty() }.toList()

    private class Entries(text: String) {
        private val exact = HashSet<String>()
        private val prefixes = ArrayList<String>()

        init {
            for (e in text.split(Regex("""\s+""")).filter { it.isNotBlank() }) {
                val pre = e.endsWith("*")
                val s = skeleton(e.removeSuffix("*"))
                if (s.isEmpty()) continue
                if (pre && s.length >= 3) prefixes += s else exact += s
            }
        }

        fun hit(t: String) = t in exact || prefixes.any { t.startsWith(it) }
    }

    private class Table(val strong: Entries, val weak: Entries)

    private val NAMES = listOf("none", "love", "sad", "happy", "party", "shine", "angry", "dizzy", "sleepy")
    private val TIE_ORDER = listOf(SAD, LOVE, PARTY, HAPPY, SHINE, DIZZY, ANGRY, SLEEPY)
    private val MARKS = Regex("""\p{M}+""")
    private val DOUBLED = Regex("""(.)\1+""")
    private val TOKEN = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val LATIN_FOLDS = listOf("ee" to "i", "oo" to "u", "aa" to "a", "ii" to "i", "uu" to "u", "w" to "v", "q" to "k", "z" to "j", "ph" to "f")

    private val TABLE: List<Pair<Int, Table>> = listOf(
        LOVE to Table(
            Entries(
                """love lover lovers loving loved kiss darling romance sweetheart crush
                pyaar pyaara pyaari pyaare ishq aashiq* ashiq* mohabbat* muhabbat* mohobbat* jaan jaana jaanam jaanu sanam
                mehboob* mahboob* prem preet chahat aashiqui deewan* diwan* dilbar dildaar dildar humsafar hamsafar
                saajan sajna sajan piya mahiya maahi mahi raanjha heer
                प्यार* इश्क मोहब्बत* मुहब्बत* जान जानम सनम महबूब* प्रेम प्रीत चाहत आशिक* दीवान* दिलबर दिलदार हमसफर
                साजन सजना पिया माही माहिया रांझा हीर
                پیار* عشق* محبت* جان جانم صنم محبوب* پریم چاہت عاشق* دیوان* دلبر دلدار ہمسفر ساجن سجنا پیا ماہی ماہیا رانجھا ہیر""",
            ),
            Entries("heart hearts baby babe honey dil dilo दिल دل"),
        ),
        SAD to Table(
            Entries(
                """cry cries crying cried tears sad sadness lonely alone broken heartbreak heartache goodbye hurt hurts
                pain sorrow grief missing
                aansu aansuon ansu ansuon dard* rona roya royi roye rote rulaye rulaya rulake tanha tanhai judaai judai
                gham gam ghum bewafa akela akeli akele toota tuta tooti tuti toote tute alvida udaas* adhoor* zakhm* jakhm*
                intezaar intezar tadap* faasle fasle doori duri
                आंसू* दर्द* रोना रोया रोई रोए रोते रुलाए रुलाया तन्हा तनहा तन्हाई तनहाई जुदाई गम बेवफा अकेला अकेली अकेले
                टूटा टूटी टूटे अलविदा उदास* अधूर* जख्म* इंतजार तडप* फासले दूरी
                آنسو* درد* رونا رویا روئی روئے روتے رلائے رلایا تنہا تنہائی جدائی غم بےوفا بیوفا اکیلا اکیلی اکیلے
                ٹوٹا ٹوٹی ٹوٹے الوداع اداس* ادھور* زخم* انتظار تڑپ* فاصلے دوری""",
            ),
            Entries("miss yaad yaadein yaadon याद यादें यादों یاد یادیں یادوں"),
        ),
        HAPPY to Table(
            Entries(
                """happy smile smiling laugh laughing joy sunshine celebrate
                khushi khushiyan khushiyaan muskaan muskan muskura* hansi hasi jashn mubarak
                खुशी खुशियां मुस्कान मुस्कुरा* हंसी जश्न मुबारक
                خوشی خوشیاں مسکان مسکرا* ہنسی جشن مبارک""",
            ),
            Entries(""),
        ),
        PARTY to Table(
            Entries(
                """dance dancing dancefloor party club naach nach naacho nacho naache nache nachle nachde nachna thumka thumke
                dhoom masti jhoom* bhangra
                नाच नाचो नाचे नाचना ठुमका ठुमके धूम मस्ती झूम* भांगडा
                ناچ ناچو ناچے ناچنا ٹھمکا دھوم مستی جھوم* بھنگڑا""",
            ),
            Entries(""),
        ),
        SHINE to Table(
            Entries(
                """star stars shine shining sparkle glitter diamond diamonds
                taare tare taaron taron sitaar* sitar* chamak* roshni chaand chand chandni chaandni
                तारे तारों सितार* चमक* रोशनी चांद चांदनी
                تارے تاروں ستار* چمک* روشنی چاند چاندنی""",
            ),
            Entries("moon dream dreams khwaab khwab sapna sapne ख्वाब सपना सपने خواب سپنا سپنے"),
        ),
        ANGRY to Table(
            Entries(
                """angry rage hate fight enemy gussa ghussa nafrat jang dushman badla inteqaam
                गुस्सा नफरत जंग दुश्मन बदला इंतकाम
                غصہ نفرت جنگ دشمن بدلہ انتقام""",
            ),
            Entries(""),
        ),
        DIZZY to Table(
            Entries(
                """crazy insane dizzy drunk tipsy pagal paagal nasha sharaab sharab daaru daru madhosh behosh bawra baawra
                पागल नशा शराब दारू मदहोश बेहोश बावरा
                پاگل نشہ شراب مدہوش بےہوش باؤلا""",
            ),
            Entries(""),
        ),
        SLEEPY to Table(Entries("sleep sleeping asleep lullaby sleepy neend nind lori नींद लोरी نیند لوری"), Entries("")),
    )

    // phrases: 3 points, and their words don't count again
    private val PHRASES: List<Pair<Int, List<List<String>>>> = listOf(
        SAD to phrases(
            """broken heart|heart is broken|let you go|miss you|dil toota|dil tuta|toota dil|tuta dil|dil toot|dil tod|
            yaad aati|yaad aaye|chhod gaye|chod gaye|chhod ke|दिल टूटा|टूटा दिल|दिल टूट|दिल तोड|याद आती|याद आए|छोड गए|
            دل ٹوٹا|ٹوٹا دل|دل ٹوٹ|دل توڑ|یاد آتی|یاد آئے|چھوڑ گئے|بے وفا|be wafa""",
        ),
        LOVE to phrases("""i love you|dil se|dil de|दिल से|दिल दे|دل سے|دل دے"""),
        SLEEPY to phrases("""so ja|soja|सो जा|سو جا"""),
        DIZZY to phrases("""بے ہوش"""),
    )

    private fun phrases(text: String): List<List<String>> =
        text.replace('\n', ' ').split('|').map { tokens(it) }.filter { it.isNotEmpty() }
}
