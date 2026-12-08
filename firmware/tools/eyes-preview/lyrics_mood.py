#!/usr/bin/env python3
"""Prototype: which feeling is in a lyric line? English, Hindi and Urdu, in any script.

    python3 lyrics_mood.py "Teri yaadon mein aansu" "तेरे बिना" ...   -> the mood of each line

How it works (the plan for the app, where it would run on the phone before the lyrics go out):
  * One list of feeling words per mood, in four spellings at once: English, Hinglish/Roman Urdu
    (the way people type it), Devanagari and Urdu script. Hindi and Urdu share most song words
    (dil, ishq, dard, aansu...), so one list covers both.
  * Every word is boiled down before comparing, so spellings that sound the same match:
    pyaar = pyar = pyaaar, ishq = ishk, mohabbat = mohabat, aansoo = ansu, zindagi = jindagi;
    Devanagari without nuktas/chandrabindu differences (ग़म = गम), Urdu without vowel marks and with
    one form of yeh/kaf/heh.
  * Endings: an entry ending in * matches any word starting with it (sitar* -> sitare, sitaron).
  * Phrases beat single words: "dil toota" (heartbreak) is sad even though "dil" is love.
  * Strong words count 2, weak ones 1 (dil, heart, baby, yaad...); a line needs 2 to react, so
    "dil mein hai tu" alone doesn't make heart eyes. Ties: sad > love > the rest.
Limits: no grammar, so "no love" still reads as love; metaphors and slang it doesn't know pass
by quietly (no reaction, never a wrong one... mostly).
"""
import re
import sys
import unicodedata

# mood -> (strong words, weak words). Entries ending in * are prefixes.
WORDS = {
    "love": (
        """love lover lovers loving loved kiss darling romance sweetheart crush
        pyaar pyaara pyaari pyaare ishq aashiq* ashiq* mohabbat* muhabbat* mohobbat* jaan jaana jaanam jaanu sanam
        mehboob* mahboob* prem preet chahat aashiqui deewan* diwan* dilbar dildaar dildar humsafar hamsafar
        saajan sajna sajan piya mahiya maahi mahi raanjha heer
        प्यार* इश्क मोहब्बत* मुहब्बत* जान जानम सनम महबूब* प्रेम प्रीत चाहत आशिक* दीवान* दिलबर दिलदार हमसफर
        साजन सजना पिया माही माहिया रांझा हीर
        پیار* عشق* محبت* جان جانم صنم محبوب* پریم چاہت عاشق* دیوان* دلبر دلدار ہمسفر ساجن سجنا پیا ماہی ماہیا رانجھا ہیر""",
        "heart hearts baby babe honey dil dilo दिल دل",
    ),
    "sad": (
        """cry cries crying cried tears sad sadness lonely alone broken heartbreak heartache goodbye hurt hurts
        pain sorrow grief missing
        aansu aansuon ansu ansuon dard* rona roya royi roye rote rulaye rulaya rulake tanha tanhai judaai judai
        gham gam ghum bewafa akela akeli akele toota tuta tooti tuti toote tute alvida udaas* adhoor* zakhm* jakhm*
        intezaar intezar tadap* faasle fasle doori duri
        आंसू* दर्द* रोना रोया रोई रोए रोते रुलाए रुलाया तन्हा तनहा तन्हाई तनहाई जुदाई गम बेवफा अकेला अकेली अकेले
        टूटा टूटी टूटे अलविदा उदास* अधूर* जख्म* इंतजार तडप* फासले दूरी
        آنسو* درد* رونا رویا روئی روئے روتے رلائے رلایا تنہا تنہائی جدائی غم بےوفا بیوفا اکیلا اکیلی اکیلے
        ٹوٹا ٹوٹی ٹوٹے الوداع اداس* ادھور* زخم* انتظار تڑپ* فاصلے دوری""",
        "miss yaad yaadein yaadon याद यादें यादों یاد یادیں یادوں",
    ),
    "happy": (
        """happy smile smiling laugh laughing joy sunshine celebrate
        khushi khushiyan khushiyaan muskaan muskan muskura* hansi hasi jashn mubarak
        खुशी खुशियां मुस्कान मुस्कुरा* हंसी जश्न मुबारक
        خوشی خوشیاں مسکان مسکرا* ہنسی جشن مبارک""",
        "",
    ),
    "party": (
        """dance dancing dancefloor party club naach nach naacho nacho naache nache nachle nachde nachna thumka thumke
        dhoom masti jhoom* bhangra
        नाच नाचो नाचे नाचना ठुमका ठुमके धूम मस्ती झूम* भांगडा
        ناچ ناچو ناچے ناچنا ٹھمکا دھوم مستی جھوم* بھنگڑا""",
        "",
    ),
    "shine": (
        """star stars shine shining sparkle glitter diamond diamonds
        taare tare taaron taron sitaar* sitar* chamak* roshni chaand chand chandni chaandni
        तारे तारों सितार* चमक* रोशनी चांद चांदनी
        تارے تاروں ستار* چمک* روشنی چاند چاندنی""",
        "moon dream dreams khwaab khwab sapna sapne ख्वाब सपना सपने خواب سپنا سپنے",
    ),
    "angry": (
        """angry rage hate fight enemy gussa ghussa nafrat jang dushman badla inteqaam
        गुस्सा नफरत जंग दुश्मन बदला इंतकाम
        غصہ نفرت جنگ دشمن بدلہ انتقام""",
        "",
    ),
    "dizzy": (
        """crazy insane dizzy drunk tipsy pagal paagal nasha sharaab sharab daaru daru madhosh behosh bawra baawra
        पागल नशा शराब दारू मदहोश बेहोश बावरा
        پاگل نشہ شراب مدہوش بےہوش باؤلا""",
        "",
    ),
    "sleepy": (
        """sleep sleeping asleep lullaby sleepy neend nind lori
        नींद लोरी
        نیند لوری""",
        "",
    ),
}

# phrases (3 points, and their words don't count again): mood -> phrases
PHRASES = {
    "sad": """broken heart|heart is broken|let you go|miss you|dil toota|dil tuta|toota dil|tuta dil|dil toot|dil tod|
        yaad aati|yaad aaye|chhod gaye|chod gaye|chhod ke|दिल टूटा|टूटा दिल|दिल टूट|दिल तोड|याद आती|याद आए|छोड गए|
        دل ٹوٹا|ٹوٹا دل|دل ٹوٹ|دل توڑ|یاد آتی|یاد آئے|چھوڑ گئے|بے وفا|be wafa""",
    "love": """i love you|dil se|dil de|दिल से|दिल दे|دل سے|دل دے""",
    "sleepy": """so ja|soja|सो जा|سو جا""",
    "dizzy": """بے ہوش""",
}

# the eyes' mood for each feeling
EYES = {"love": "Love", "sad": "Sad", "happy": "Happy", "party": "Laugh", "shine": "Sparkle", "angry": "Angry",
        "dizzy": "Dizzy", "sleepy": "Sleepy"}
TIE_ORDER = ["sad", "love", "party", "happy", "shine", "dizzy", "angry", "sleepy"]

DEV = re.compile(r"[ऀ-ॿ]")
ARAB = re.compile(r"[؀-ۿ]")


def skeleton(word):
    """A word boiled down so different spellings of the same sound compare equal."""
    if DEV.search(word):
        w = unicodedata.normalize("NFC", word)
        w = w.replace("़", "")  # nukta: ग़ = ग
        w = unicodedata.normalize("NFD", w).replace("़", "")
        w = w.replace("ँ", "ं")  # chandrabindu = anusvara
        return w.replace("‌", "").replace("‍", "")
    if ARAB.search(word):
        w = re.sub(r"[ً-ٰٟـ]", "", word)  # vowel marks, tatweel
        w = w.replace("ي", "ی").replace("ى", "ی").replace("ك", "ک")  # yeh, kaf
        w = w.replace("ه", "ہ").replace("ة", "ہ").replace("ۂ", "ہ")  # heh forms
        return w.replace("‌", "")
    w = unicodedata.normalize("NFD", word.lower())
    w = "".join(c for c in w if unicodedata.category(c) != "Mn")
    w = re.sub(r"[^a-z]", "", w)
    for a, b in (("ee", "i"), ("oo", "u"), ("aa", "a"), ("ii", "i"), ("uu", "u"), ("w", "v"), ("q", "k"),
                 ("z", "j"), ("ph", "f")):
        w = w.replace(a, b)
    w = re.sub(r"(.)\1+", r"\1", w)  # doubled letters: mohabbat = mohabat
    return w


def tokens(text):
    return [skeleton(t) for t in re.findall(r"[\wऀ-ॿ؀-ۿ]+", text) if skeleton(t)]


def _entries(text):
    out = []
    for e in text.split():
        pre = e.endswith("*")
        out.append((skeleton(e.rstrip("*")), pre))
    return out


TABLE = {m: (_entries(s), _entries(w)) for m, (s, w) in WORDS.items()}
PHRASE_TABLE = {m: [tokens(p) for p in s.replace("\n", " ").split("|") if p.strip()] for m, s in PHRASES.items()}


def _hit(tok, entries):
    for e, pre in entries:
        if tok == e or (pre and len(e) >= 3 and tok.startswith(e)):
            return True
    return False


def mood(line):
    """(mood or None, {mood: score}, [matched words]) for one lyric line."""
    toks = tokens(line)
    used = [False] * len(toks)
    score, found = {}, []
    for m, plist in PHRASE_TABLE.items():  # phrases first
        for p in plist:
            for i in range(len(toks) - len(p) + 1):
                if all(not used[i + k] and (toks[i + k] == p[k] or (k == len(p) - 1 and toks[i + k].startswith(p[k])))
                       for k in range(len(p))):
                    for k in range(len(p)):
                        used[i + k] = True
                    score[m] = score.get(m, 0) + 3
                    found.append((" ".join(p), m))
    raw = re.findall(r"[\wऀ-ॿ؀-ۿ]+", line)
    raw = [r for r in raw if skeleton(r)]
    for i, t in enumerate(toks):
        if used[i]:
            continue
        for m, (strong, weak) in TABLE.items():
            if _hit(t, strong):
                score[m] = score.get(m, 0) + 2
                found.append((raw[i], m))
                break
            if _hit(t, weak):
                score[m] = score.get(m, 0) + 1
                found.append((raw[i] + " (weak)", m))
                break
    if not score:
        return None, score, found
    best = max(score.values())
    if best < 2:
        return None, score, found
    top = [m for m in TIE_ORDER if score.get(m) == best]
    return top[0], score, found


def main():
    for line in sys.argv[1:]:
        m, score, found = mood(line)
        print(f"{line!r}: {EYES.get(m, '-')}  {score}  {found}")


if __name__ == "__main__":
    main()
