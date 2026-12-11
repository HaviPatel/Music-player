// tools/lyrics-ai: the app's real AI lyrics code (LyricsAi + LyricsAiClient) against the real model,
// scored on cases.txt next to today's word lists and romanization. See README.md.

import com.havi.musiclink.core.lyrics.LyricMoods
import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.lyrics.LyricsBody
import com.havi.musiclink.core.lyrics.Romanizer
import com.havi.musiclink.core.lyrics.Script
import com.havi.musiclink.core.lyrics.Scripts
import com.havi.musiclink.core.lyrics.Transliteration
import com.havi.musiclink.core.protocol.LyricLine
import com.ibm.icu.text.Transliterator
import java.io.File
import kotlin.system.exitProcess

class Case(val moods: Set<Int>, val text: String, val roman: String?)
class Song(val title: String, val artist: String, val cases: List<Case>)

/** What Android's ICU does in the app (android.icu = ICU4J here). */
class Icu4j : Transliteration {
    private val cache = HashMap<String, Transliterator>()
    override fun toLatin(text: String, script: Script): String? {
        val id = when (script) {
            Script.DEVANAGARI -> "Devanagari-Latin"
            Script.ARABIC -> "Arabic-Latin; Latin-ASCII"
            else -> return null
        }
        return cache.getOrPut(id) { Transliterator.getInstance(id) }.transliterate(text)
    }
}

fun moodNumber(name: String): Int = LyricsAi.moodOf(name) ?: error("unknown feeling '$name' in cases.txt")

fun readCases(file: File): List<Song> {
    val songs = ArrayList<Song>()
    var title = ""
    var artist = ""
    var cases = ArrayList<Case>()
    fun flush() {
        if (cases.isNotEmpty()) songs += Song(title, artist, cases)
        cases = ArrayList()
    }
    for (raw in file.readLines(Charsets.UTF_8)) {
        val line = raw.trim()
        when {
            line.isEmpty() || line.startsWith("#") && !line.startsWith("##") -> Unit
            line.startsWith("##") -> {
                flush()
                val parts = line.removePrefix("##").split("|").map { it.trim() }
                title = parts[0]
                artist = parts.getOrElse(1) { "" }
            }
            line == "=" -> cases += Case(setOf(LyricMoods.NONE), "", null)
            else -> {
                val parts = line.split(" | ").map { it.trim() }
                require(parts.size >= 2) { "bad line: $line" }
                cases += Case(parts[0].split("/").map(::moodNumber).toSet(), parts[1], parts.getOrNull(2)?.takeIf { it.isNotEmpty() })
            }
        }
    }
    flush()
    return songs
}

/** Loose word-by-word likeness of two romanizations, 0..1 (spellings that sound alike count as equal). */
fun likeness(got: String, want: String): Double {
    fun words(s: String) = s.split(Regex("""[^\p{L}]+""")).filter { it.isNotEmpty() }.map { LyricMoods.skeleton(it) }
    val a = words(got)
    val b = words(want)
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
    }
    return lcs[0][0].toDouble() / maxOf(a.size, b.size)
}

class Tally {
    var lines = 0
    var wordsRight = 0
    var aiRight = 0
    var feelingLines = 0
    var wordsCaught = 0
    var aiCaught = 0
    var plainLines = 0
    var wordsFalse = 0
    var aiFalse = 0
    var romanLines = 0
    var wordsRoman = 0.0
    var aiRoman = 0.0
    var songs = 0
    var aiSongs = 0
    var requests = 0
    var millis = 0L
    var promptTokens = 0
    var completionTokens = 0
    val failures = ArrayList<String>()
}

fun main(args: Array<String>) {
    var free = true
    var thinking = false
    var offline = false
    var only: String? = null
    var keyFile: String? = null
    var out = File("tools/lyrics-ai/build")
    var cases = File("tools/lyrics-ai/cases.txt")
    var pauseMs = 3500L
    val it = args.iterator()
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--paid" -> free = false
            "--thinking" -> thinking = true
            "--offline" -> offline = true
            "--only" -> only = it.next()
            "--key-file" -> keyFile = it.next()
            "--out" -> out = File(it.next())
            "--cases" -> cases = File(it.next())
            "--pause" -> pauseMs = it.next().toLong()
            else -> {
                System.err.println("unknown option $a")
                exitProcess(2)
            }
        }
    }
    val key = (keyFile?.let { File(it).readText().trim() }
        ?: System.getenv("LYRICS_AI_KEY") ?: System.getenv("OPENROUTER_API_KEY") ?: System.getenv("NVIDIA_API_KEY") ?: "").trim()
    if (!offline && !LyricsAi.looksLikeKey(key)) {
        System.err.println("No key: set OPENROUTER_API_KEY (sk-or-...) or NVIDIA_API_KEY (nvapi-...), or pass --key-file, or use --offline")
        exitProcess(2)
    }
    val provider = LyricsAi.providerFor(key)
    val variant = if (offline) "offline" else
        "${provider?.name?.lowercase()}-${if (free) "free" else "paid"}${if (thinking) "-thinking" else ""}"
    out.mkdirs()
    val raw = StringBuilder()
    val client = LyricsAiClient(trace = { raw.append(it).append("\n----\n") })
    val icu = Icu4j()
    val report = StringBuilder()
    val t = Tally()
    val names = (0..8).associateWith { LyricMoods.name(it) }

    report.append("# AI lyrics test: $variant\n\n")
    if (!offline) report.append("Model: `${LyricsAi.model(provider!!, free)}` via ${provider.label}, prompt v${LyricsAi.PROMPT_VERSION}\n\n")
    val songs = readCases(cases).filter { only == null || it.title.contains(only!!, ignoreCase = true) }
    for ((s, song) in songs.withIndex()) {
        t.songs++
        val original = LyricsBody(synced = true, lines = song.cases.mapIndexed { i, c -> LyricLine(i * 4000L, c.text) })
        val prepared = Romanizer.prepare(original, icu)
        val aligned = prepared.found && prepared.lines.size == original.lines.size
        var ai: LyricsBody? = null
        if (!offline) {
            if (s > 0) Thread.sleep(pauseMs) // (free plans: about 20 requests a minute)
            raw.append("## ${song.title}\n")
            when (val r = client.improve(original, prepared, song.title, song.artist, key, free, thinking)) {
                is LyricsAiClient.Outcome.Done -> {
                    ai = r.lyrics
                    t.aiSongs++
                    t.requests += r.stats.requests
                    t.millis += r.stats.millis
                    t.promptTokens += r.stats.promptTokens
                    t.completionTokens += r.stats.completionTokens
                    report.append("## ${song.title}: ${"%.1f".format(r.stats.millis / 1000.0)} s, ${r.stats.answered}/${r.stats.asked} lines, ")
                    report.append("${r.stats.promptTokens}+${r.stats.completionTokens} tokens, served by ${r.stats.servedBy}\n\n")
                }
                is LyricsAiClient.Outcome.Failed -> {
                    t.failures += "${song.title}: ${r.kind} ${r.message ?: ""}"
                    report.append("## ${song.title}: AI FAILED (${r.kind}: ${r.message})\n\n")
                }
            }
        } else {
            report.append("## ${song.title}\n\n")
        }
        report.append("| | expected | word lists | AI | line |\n|---|---|---|---|---|\n")
        for ((i, c) in song.cases.withIndex()) {
            if (c.text.isEmpty()) continue
            t.lines++
            val wordsMood = if (aligned) prepared.lines[i].mood else LyricMoods.NONE
            val aiMood = ai?.lines?.getOrNull(i)?.mood
            val wOk = wordsMood in c.moods
            val aOk = aiMood != null && aiMood in c.moods
            if (wOk) t.wordsRight++
            if (aOk) t.aiRight++
            val wantsFeeling = LyricMoods.NONE !in c.moods
            val plain = c.moods == setOf(LyricMoods.NONE)
            if (wantsFeeling) {
                t.feelingLines++
                if (wOk) t.wordsCaught++
                if (aOk) t.aiCaught++
            }
            if (plain) {
                t.plainLines++
                if (wordsMood != LyricMoods.NONE) t.wordsFalse++
                if (aiMood != null && aiMood != LyricMoods.NONE) t.aiFalse++
            }
            val want = c.moods.joinToString("/") { names.getValue(it) }
            val mark = (if (wOk) "✓" else "✗") + (if (ai == null) "" else if (aOk) "✓" else "✗")
            report.append("| $mark | $want | ${names[wordsMood]} | ${aiMood?.let { names[it] } ?: "-"} | ${c.text} |\n")
            if (c.roman != null && Scripts.dominant(c.text) != Script.LATIN) {
                t.romanLines++
                val wordsText = if (aligned) prepared.lines[i].text else ""
                val aiText = ai?.lines?.getOrNull(i)?.text ?: ""
                val wl = likeness(wordsText, c.roman)
                val al = likeness(aiText, c.roman)
                t.wordsRoman += wl
                t.aiRoman += al
                report.append("| | `${c.roman}` | `$wordsText` (${pct(wl)}) | `$aiText` (${pct(al)}) | |\n")
            }
        }
        report.append('\n')
        System.err.println("${song.title}: done")
    }

    val summary = buildString {
        append("## Summary ($variant)\n\n")
        append("| | word lists | AI |\n|---|---|---|\n")
        append("| feeling right (all ${t.lines} lines) | ${frac(t.wordsRight, t.lines)} | ${frac(t.aiRight, t.lines)} |\n")
        append("| feelings caught (${t.feelingLines} lines with one) | ${frac(t.wordsCaught, t.feelingLines)} | ${frac(t.aiCaught, t.feelingLines)} |\n")
        append("| feelings where there are none (${t.plainLines} plain lines) | ${t.wordsFalse} | ${t.aiFalse} |\n")
        append("| romanization likeness (${t.romanLines} lines) | ${pct(t.wordsRoman / maxOf(1, t.romanLines))} | ${pct(t.aiRoman / maxOf(1, t.romanLines))} |\n\n")
        if (!offline) {
            append("AI: ${t.aiSongs}/${t.songs} songs, ${t.requests} requests, ")
            append("${"%.1f".format(t.millis / 1000.0 / maxOf(1, t.aiSongs))} s per song, ")
            append("${t.promptTokens / maxOf(1, t.aiSongs)}+${t.completionTokens / maxOf(1, t.aiSongs)} tokens per song\n")
            for (f in t.failures) append("- failed: $f\n")
        }
    }
    report.insert(report.indexOf("\n\n") + 2, summary + "\n")
    File(out, "report-$variant.md").writeText(report.toString())
    if (!offline) File(out, "raw-$variant.txt").writeText(raw.toString())
    println(summary)
    println("Report: ${File(out, "report-$variant.md").path}")
}

fun pct(x: Double) = "${Math.round(x * 100)}%"
fun frac(a: Int, b: Int) = "$a/$b (${if (b == 0) "-" else "${Math.round(a * 100.0 / b)}%"})"
