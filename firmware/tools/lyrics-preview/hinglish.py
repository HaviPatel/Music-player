#!/usr/bin/env python3
"""Prototype: better Hinglish from ICU's "Devanagari-Latin" output (to replace Romanizer.hinglish).

    python3 hinglish.py "camakatī" ...      (or lines on stdin)

Today the app drops every accent, so long and short vowels look the same ("rāta" -> "rat",
"āgē" -> "age") and च comes out as "c" ("camakati"). These rules:
  * long vowels as people type them: ā -> "aa", ū -> "oo" inside a word, "a"/"u" at its end
    (raat, aage, toota, but tera, aansu); ī ē ō -> i e o;
  * च -> "ch", छ -> "chh"; ग़ -> "gh", ख़ -> "kh", ड़ -> "d", ट ड -> t d, श ष -> sh;
  * silent a's dropped like Hindi speakers do (schwa syncope, right to left: VC-a-CV -> VCCV):
    camakatī -> chamakti, dhaṛakatā -> dhadakta, and the last one of the word (dila -> dil);
  * nasal marks -> n, and the commonest words in their usual spelling (mein, main, hain, nahin).
"""
import re
import sys
import unicodedata

VOWELS = ["ai", "au", "ā", "ī", "ū", "ē", "ō", "r̥", "a", "i", "u", "e", "o"]
ASPIRATES = ["kh", "gh", "ch", "jh", "ṭh", "ḍh", "th", "dh", "ph", "bh", "ṛh"]
COMMON = {"mēṁ": "mein", "maiṁ": "main", "haiṁ": "hain", "nahīṁ": "nahin", "hūm̐": "hoon", "hūṁ": "hoon",
          "kyōṁ": "kyun", "yūṁ": "yun", "tō": "toh", "hai": "hai", "aura": "aur", "ēka": "ek"}
CONS_MAP = {"c": "ch", "ch": "chh", "ṭ": "t", "ṭh": "th", "ḍ": "d", "ḍh": "dh", "ṛ": "d", "ṛh": "dh", "ṇ": "n", "ś": "sh",
            "ṣ": "sh", "ñ": "n", "ṅ": "n", "ġ": "gh", "k͟h": "kh", "x": "kh", "ṁ": "n", "m̐": "n", "ḥ": "h", "ẏ": "y"}


def units(word):
    """The word as letters: ('V', vowel) or ('C', consonant), aspirates kept together."""
    w = unicodedata.normalize("NFC", word)
    out, i = [], 0
    while i < len(w):
        for v in VOWELS:
            if w.startswith(v, i):
                out.append(("V", v))
                i += len(v)
                break
        else:
            for a in ASPIRATES:
                if w.startswith(a, i):
                    out.append(("C", a))
                    i += len(a)
                    break
            else:
                ch = w[i]
                if i + 1 < len(w) and unicodedata.category(w[i + 1]) == "Mn":  # a letter with a mark (m̐, k͟h)
                    ch = w[i:i + 2]
                    if w.startswith("k͟h", i):
                        ch = "k͟h"
                out.append(("C", ch))
                i += len(ch)
    return out


def word_hinglish(word):
    if word in COMMON:
        return COMMON[word]
    u = units(word)
    if not any(t == "C" for t, _ in u):
        return unicodedata.normalize("NFD", word).encode("ascii", "ignore").decode()
    # the last silent a: C a at the end of a word of 3+ letters
    if len(u) >= 3 and u[-1] == ("V", "a") and u[-2][0] == "C" and u[-2][1] not in ("'", "ṁ", "m̐"):
        u = u[:-1]
    # silent a's inside, right to left: V C [a] C V -> V C C V
    i = len(u) - 3
    while i >= 2:
        if (u[i] == ("V", "a") and u[i - 1][0] == "C" and u[i - 2][0] == "V" and u[i + 1][0] == "C"
                and i + 2 < len(u) and u[i + 2][0] == "V"):
            del u[i]
            i -= 2
        else:
            i -= 1
    out = []
    for k, (t, s) in enumerate(u):
        last = k == len(u) - 1  # (the word ends with this vowel: tera, aansu; but raat, door)
        if t == "V":
            out.append({"ā": "a" if last else "aa", "ū": "u" if last else "oo", "ī": "i", "ē": "e", "ō": "o", "r̥": "ri"}.get(s, s))
        else:
            out.append(CONS_MAP.get(s, s))
    w = "".join(out).replace("'", "")
    w = re.sub(r"(aa|a|e|i|o|u)e$", lambda m: m.group(1) + "ye", w)  # muskurāē -> muskuraaye
    w = unicodedata.normalize("NFD", w)
    return "".join(c for c in w if unicodedata.category(c) != "Mn")


def hinglish(line):
    return re.sub(r"[^\s.,!?;:()\"-]+", lambda m: word_hinglish(m.group(0)), line)


if __name__ == "__main__":
    src = sys.argv[1:] or [l.rstrip("\n") for l in sys.stdin]
    for line in src:
        print(hinglish(line))
