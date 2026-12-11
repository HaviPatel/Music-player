package com.havi.musiclink.interop

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.protocol.CoverColors
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.DisplayCodec
import com.havi.musiclink.core.protocol.FrameBuilder
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.LyricsFrames
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PhoneFrames
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.Utf8
import java.io.File

/**
 * v1.1 (PROTOCOL.md §9) against the real firmware codec:
 *  * SET_DISPLAY (Kotlin DisplayCodec) -> firmware parse + clamp -> DISPLAY_STATE (firmware encoder)
 *    -> Kotlin DeviceMessage.decode, and DISPLAY_STATE after HELLO;
 *  * lyrics: Kotlin LyricsFrames.build (truncation, budget, frame splitting) -> firmware
 *    LyricsStore, line by line, plus the highlighted line for a range of positions;
 *  * INFO: the v1.1 feature bits and trailing maxLyricsBytes, encoded on each side and decoded on
 *    the other.
 */
internal fun v11Scenarios(root: File, exe: String) {
    val dir = File(root, "v11").apply {
        deleteRecursively()
        mkdirs()
    }
    for (mtu in listOf(23, 185, 517)) {
        DeviceSim(exe, File(dir, "mtu$mtu").apply { mkdirs() }, mtu, 1, 32_768).use { d ->
            val link = V11Link(d, mtu)
            Report.group("v11/display mtu=$mtu (SET_DISPLAY -> DISPLAY_STATE round trip)") { display(link) }
            Report.group("v11/lyrics mtu=$mtu (LyricsFrames -> firmware LyricsStore)") { lyrics(link, d) }
            Report.group("v14/tempo mtu=$mtu (PhoneFrames.tempo -> firmware parseTempo)") { tempo(link, d) }
            Report.group("v15/colors+moods mtu=$mtu (PhoneFrames.coverColors, LyricsFrames moods -> firmware)") { colorsAndMoods(link, d) }
        }
    }
    DeviceSim(exe, File(dir, "info").apply { mkdirs() }, 23, 1, 32_768).use { d ->
        Report.group("v11/info (feature bits 2/3 + maxLyricsBytes, both directions)") { info(d) }
    }
}

/** Phone side of one connection: frames -> packets -> device, device notifications -> messages. */
private class V11Link(val d: DeviceSim, mtu: Int) {
    private val writer = PacketWriter()
    private val reader = PacketReader()
    private val maxPacket = Protocol.maxPacketSize(mtu)

    fun send(frame: ByteArray): List<DeviceMessage> {
        val out = ArrayList<DeviceMessage>()
        for (p in writer.packetize(frame, maxPacket)) {
            for (n in d.packet(p)) reader.feed(n)?.let { f -> DeviceMessage.decode(f)?.let { out += it } }
        }
        return out
    }

    fun reset() {
        writer.reset()
        reader.reset()
        d.call("RESET")
    }
}

private fun displayStates(msgs: List<DeviceMessage>) = msgs.filterIsInstance<DeviceMessage.DisplayState>().map { it.settings }

private fun display(l: V11Link) {
    l.reset()
    // No settings reported yet (a sketch without display settings): HELLO gets no DISPLAY_STATE.
    Report.eq("no DISPLAY_STATE before the sketch reports", emptyList<DisplaySettings>(), displayStates(l.send(PhoneFrames.hello())))
    // After reportDisplay(): the defaults go out, and again after the next HELLO.
    val defaults = DisplaySettings(brightness = 170, contrast = 1f, blackLevel = 0f, gamma = 1f, saturation = 1f,
        rotation = 0, mode = DisplayMode.NOW_PLAYING, landscapeLyrics = false, showProgress = false)
    val reported = d2pDisplayStates(l.d.call("REPORT"))
    Report.eq("DISPLAY_STATE on reportDisplay() after HELLO", listOf(defaults), reported)
    l.reset()
    Report.eq("DISPLAY_STATE right after HELLO", listOf(defaults), displayStates(l.send(PhoneFrames.hello())))

    val cases = listOf(
        DisplaySettings(),
        DisplaySettings(brightness = 0, contrast = 0.5f, blackLevel = 0f, gamma = 0.5f, saturation = 0f, rotation = 3,
            mode = DisplayMode.LYRICS, landscapeLyrics = false, showProgress = true),
        DisplaySettings(brightness = 255, contrast = 2f, blackLevel = 0.3f, gamma = 2f, saturation = 2f, rotation = 1,
            mode = DisplayMode.NOW_PLAYING, landscapeLyrics = true, showProgress = true),
        DisplaySettings(brightness = 77, contrast = 1.234f, blackLevel = 0.017f, gamma = 0.987f, saturation = 1.5f,
            rotation = 2, mode = DisplayMode.LYRICS, landscapeLyrics = true, showProgress = false),
        // out of range on the phone side: DisplayCodec clamps before sending
        DisplaySettings(brightness = 999, contrast = 9f, blackLevel = -1f, gamma = 0.1f, saturation = 7f, rotation = 9),
    )
    for ((i, s) in cases.withIndex()) {
        val back = displayStates(l.send(DisplayCodec.setDisplay(s)))
        Report.eq("case $i: DISPLAY_STATE echoes the clamped settings", listOf(DisplayCodec.clamp(s)), back)
    }
    // Out-of-range bytes straight on the wire: the firmware clamps (§9.2), the phone sees the result.
    val raw = FrameBuilder(FrameType.SET_DISPLAY).u8(200).u16(100).u16(999).u16(5000).u16(3000).u8(7).u8(9).u8(0xFF).build()
    val clamped = DisplaySettings(brightness = 200, contrast = 0.5f, blackLevel = 0.3f, gamma = 2f, saturation = 2f,
        rotation = 3, mode = DisplayMode.PICTURE, landscapeLyrics = true, showProgress = true)  // (v1.9: modes go up to 3)
    Report.eq("raw out-of-range SET_DISPLAY is clamped by the firmware", listOf(clamped), displayStates(l.send(raw)))
    // Trailing bytes are ignored, a short frame is dropped (no reply).
    Report.eq("SET_DISPLAY with trailing bytes", listOf(DisplayCodec.clamp(cases[1])),
        displayStates(l.send(DisplayCodec.setDisplay(cases[1]) + byteArrayOf(1, 2, 3))))
    Report.eq("short SET_DISPLAY dropped", emptyList<DisplaySettings>(),
        displayStates(l.send(DisplayCodec.setDisplay(cases[1]).copyOf(12))))
}

/** DISPLAY_STATE frames among "N" lines from a harness command (fresh reader: single-packet frames). */
private fun d2pDisplayStates(lines: List<String>): List<DisplaySettings> {
    val r = PacketReader()
    return lines.filter { it.startsWith("N ") }.mapNotNull { r.feed(unhex(it.substring(2))) }
        .mapNotNull { (DeviceMessage.decode(it) as? DeviceMessage.DisplayState)?.settings }
}

private data class DevLyrics(val state: Int, val synced: Boolean, val count: Int, val announced: Int, val trackId: Long,
                             val lines: List<Pair<Long, String>>)

private fun deviceLyrics(d: DeviceSim): DevLyrics {
    val lines = d.call("LYRICS")
    val h = lines.first { it.startsWith("L ") }.split(' ')
    val ls = lines.filter { it.startsWith("Y ") }.map {
        val p = it.split(' ')
        p[1].toLong() to String(unhex(p[2]), Charsets.UTF_8)
    }
    return DevLyrics(h[1].toInt(), h[2] == "1", h[3].toInt(), h[4].toInt(), h[5].toLong(16), ls)
}

private const val STATE_NONE = 0
private const val STATE_READY = 2
private const val STATE_NO_LYRICS = 3

private fun lyrics(l: V11Link, d: DeviceSim) {
    l.reset()
    l.send(PhoneFrames.hello())
    val trackId = 0x51319466L
    l.send(PhoneFrames.track(trackId, 200_040, "Blinding Lights", "The Weeknd", "After Hours", "Apple Music"))

    val longLine = "Ünïcødé ☕ " + "日本語".repeat(20)  // > 120 bytes: truncated on a code point
    val lines = listOf(
        LyricLine(12_000, "I've been tryna call"),
        LyricLine(15_500, ""),  // instrumental gap
        LyricLine(17_250, "Café ☕ 日本"),
        LyricLine(21_000, longLine),
        LyricLine(25_000, "zero\u0000byte"),
    ) + (0 until 300).map { LyricLine(30_000L + it * 1_000L, "line $it — ${"x".repeat(it % 40)}") }
    val budget = 8192
    val frames = LyricsFrames.build(TrackLyrics(trackId, true, lines), budget)
    Report.check("several LYRICS_LINES frames", frames.size > 2) { "${frames.size}" }
    Report.check("every lyrics frame fits 2048 bytes", frames.all { it.size <= Protocol.MAX_FRAME_BYTES })
    for (f in frames) l.send(f)
    val dev = deviceLyrics(d)
    // What the phone meant: the same truncation and budget as LyricsFrames.build.
    var total = 0
    val expected = ArrayList<Pair<Long, String>>()
    for (line in lines.take(LyricsFrames.MAX_LINES)) {
        val b = Utf8.truncate(Utf8.withoutNul(line.text), LyricsFrames.MAX_LINE_BYTES)
        if (total + b.size > budget) break
        total += b.size
        expected += line.startMs to String(b, Charsets.UTF_8)
    }
    Report.eq("firmware state READY", STATE_READY, dev.state)
    Report.eq("synced", true, dev.synced)
    Report.eq("trackId", trackId, dev.trackId)
    Report.eq("announced = lines sent", expected.size, dev.announced)
    Report.eq("line count", expected.size, dev.count)
    Report.eq("every line (start, text) as the phone sent it", expected, dev.lines)
    Report.check("long line truncated to <= 120 bytes", dev.lines[3].second.toByteArray().size <= 120)

    // Highlighted line: the last start <= position (binary search on the device, any seek order).
    for (pos in listOf(0L, 11_999L, 12_000L, 15_499L, 15_500L, 17_000L, 26_000L, 31_500L, 200_000L, 13_000L, 0L)) {
        val want = expected.indexOfLast { it.first <= pos }
        Report.eq("lineAt($pos)", "A $want", d.call("LYRICSAT $pos").single())
    }

    // Lines for another track are ignored; a TRACK for another track clears.
    l.send(LyricsFrames.lines(trackId + 1, 0, listOf(LyricLine(1, "other"))))
    Report.eq("LYRICS_LINES for another track ignored", expected.size, deviceLyrics(d).count)
    l.send(PhoneFrames.track(0x1234, 1000, "Other", "Artist", "", ""))
    Report.eq("TRACK for another track clears the lyrics", STATE_NONE, deviceLyrics(d).state)

    // LYRICS_NONE (what LyricsFrames.build sends for no lines), then unsynced lyrics.
    for (f in LyricsFrames.build(TrackLyrics(0x1234, true, emptyList()), budget)) l.send(f)
    val none = deviceLyrics(d)
    Report.eq("LYRICS_NONE -> NoLyrics", STATE_NO_LYRICS to 0x1234L, none.state to none.trackId)
    val plain = listOf(LyricLine(LyricLine.UNSYNCED, "Plain line"), LyricLine(LyricLine.UNSYNCED, "Second"))
    for (f in LyricsFrames.build(TrackLyrics(0x1234, false, plain), budget)) l.send(f)
    val un = deviceLyrics(d)
    Report.eq("unsynced lines", listOf(0xFFFF_FFFFL to "Plain line", 0xFFFF_FFFFL to "Second"), un.lines)
    Report.eq("unsynced -> not synced, lineAt -1", false to "A -1", un.synced to d.call("LYRICSAT 5000").single())

    // A smaller budget on the phone side: fewer lines, never more than the device keeps.
    for (f in LyricsFrames.build(TrackLyrics(0x1234, true, lines), 500)) l.send(f)
    val small = deviceLyrics(d)
    Report.check("500-byte budget respected", small.lines.sumOf { it.second.toByteArray().size } <= 500) { "${small.lines.size} lines" }
    Report.eq("all announced lines stored", small.announced, small.count)

    // RESET (disconnect) drops the lyrics.
    l.reset()
    Report.eq("disconnect clears the lyrics", STATE_NONE, deviceLyrics(d).state)
}

private fun info(d: DeviceSim) {
    val name = "MusicLink C3 1.1"
    for (features in listOf(0x03, 0x07, 0x0B, 0x0F)) {
        for (maxLyrics in listOf(0, 1, 8192, 65535)) {
            val nameHex = hex(name.toByteArray())
            val bytes = unhex(d.call("INFO11 1 220 220 24576 $features 0 $nameHex $maxLyrics").single().substring(2))
            val info = DeviceInfoCodec.decode(bytes)
            Report.check("INFO decodes (features $features, maxLyrics $maxLyrics)", info != null)
            if (info == null) continue
            Report.eq("display settings bit ($features)", features and 4 != 0, info.supportsDisplaySettings)
            Report.eq("lyrics (bit3 && maxLyrics > 0)", features and 8 != 0 && maxLyrics > 0, info.supportsLyrics)
            Report.eq("maxLyricsBytes", maxLyrics, info.maxLyricsBytes)
            Report.eq("name", name, info.firmwareName)
            // Kotlin encoder == C++ encoder for the same INFO.
            val k = DeviceInfoCodec.encode(DeviceInfo(1, ArtFormat.fromWire(1), 220, 220, 24576, features and 1 != 0,
                features and 2 != 0, 0, name, features and 4 != 0, features and 8 != 0, maxLyrics))
            Report.eq("Kotlin INFO encoding == firmware ($features, $maxLyrics)", hex(bytes), hex(k))
        }
    }
}

/** §12: what the phone's TEMPO frame says is what the firmware reads; a frame cut short is dropped. */
private fun tempo(l: V11Link, d: DeviceSim) {
    l.reset()
    l.send(PhoneFrames.hello())
    fun device(): Triple<Long, Int, Int> = d.call("TEMPO").first { it.startsWith("M ") }.split(' ').let {
        Triple(it[1].toLong(16), it[2].toInt(), it[3].toInt())
    }
    val before = device().third
    val cases = listOf(
        0x51319466L to 118.0, 0xFFFFFFFFL to 171.0, 1L to 0.0, 0x80000001L to 92.37, 42L to 655.35, 7L to 1_000.0,
        9L to Double.NaN, 10L to -3.0, 11L to 39.999,
    )
    for ((i, c) in cases.withIndex()) {
        val (trackId, bpm) = c
        l.send(PhoneFrames.tempo(trackId, bpm))
        val want = if (bpm.isNaN() || bpm <= 0) 0 else Math.round(bpm * 100).coerceAtMost(0xFFFF).toInt()
        Report.eq("tempo $trackId @ $bpm BPM", Triple(trackId, want, before + i + 1), device())
    }
    // a TEMPO without its bpm (6 bytes) is ignored, the last good one stays
    val last = device()
    l.send(PhoneFrames.tempo(99, 120.0).copyOf(6))
    Report.eq("short TEMPO dropped", last, device())
}

/** §13: the cover's colours and the lyric feelings as the phone builds them are what the firmware reads. */
private fun colorsAndMoods(l: V11Link, d: DeviceSim) {
    l.reset()
    l.send(PhoneFrames.hello())
    fun colors(): List<String> = d.call("COLORS").first { it.startsWith("K ") }.split(' ')
    val before = colors()[5].toInt()
    val cases = listOf(
        CoverColors(0xFD803B, 0xAE2936, true), CoverColors(0x27D4E2, 0xB7209A, true), CoverColors.NONE,
        CoverColors(0xFFFFFF, 0x000001, true),
    )
    for ((i, c) in cases.withIndex()) {
        val tid = 0x51319466L + i
        l.send(PhoneFrames.coverColors(tid, c))
        val k = colors()
        Report.eq("colours $i: track", "%08x".format(tid), k[1])
        Report.eq("colours $i: flags", if (c.hasColors) "1" else "0", k[2])
        Report.eq("colours $i: main", "%06x".format(c.main), k[3])
        Report.eq("colours $i: second", "%06x".format(c.second), k[4])
        Report.eq("colours $i: count", before + i + 1, k[5].toInt())
    }
    // a COVER_COLORS cut short is dropped
    val last = colors()
    l.send(PhoneFrames.coverColors(7, CoverColors(1, 2, true)).copyOf(11))
    Report.eq("short COVER_COLORS dropped", last, colors())

    // the feelings of 250 lines: two LYRICS_MOODS frames (200 + 50), after the lines
    val moods = List(250) { (it * 7) % 9 }
    val lyrics = TrackLyrics(0x51319466L, true, List(250) { LyricLine(it * 1000L, "line $it", moods[it]) })
    val frames = LyricsFrames.build(lyrics, 8192, withMoods = true)
    for (f in frames) l.send(f)
    val q = d.call("MOODS 250").first { it.startsWith("Q ") }.split(' ')
    Report.eq("moods: track", "51319466", q[1])
    Report.eq("moods: frames", 2, q[2].toInt())
    Report.eq("moods: values", moods, q.drop(3).map { it.toInt() })
}
