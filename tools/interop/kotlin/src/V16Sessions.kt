package com.havi.musiclink.interop

import com.havi.musiclink.core.lyrics.LineArtFonts
import com.havi.musiclink.core.lyrics.LineArtLayout
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.LineArt
import com.havi.musiclink.core.protocol.LineArtFrames
import com.havi.musiclink.core.protocol.LineArtWord
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PhoneFrames
import com.havi.musiclink.core.protocol.Protocol
import java.io.File

/**
 * v1.6 (PROTOCOL.md §14) against the real firmware codec:
 *  * INFO: features2 / lineArtBytes / screen size, encoded on each side and decoded on the other;
 *  * POWER_OFF reaches the device as one request;
 *  * drawn lyric lines (Kotlin LineArtLayout + LineArtFrames, at several MTUs) land whole in the
 *    firmware's LineArtStore, word boxes and pixels intact, and the store refuses what it can't hold.
 *
 * The lines are short made-up phrases, never real lyrics.
 */
internal fun v16Scenarios(root: File, exe: String) {
    val dir = File(root, "v16").apply {
        deleteRecursively()
        mkdirs()
    }
    DeviceSim(exe, File(dir, "info").apply { mkdirs() }, 23, 1, 32_768).use { d ->
        Report.group("v16/info (features2, lineArtBytes, screen size, both directions)") { info(d) }
    }
    for (mtu in listOf(23, 185, 517)) {
        DeviceSim(exe, File(dir, "mtu$mtu").apply { mkdirs() }, mtu, 1, 32_768).use { d ->
            Report.group("v16/power off + drawn lines mtu=$mtu") {
                powerOff(d, mtu)
                drawnLines(d, mtu)
            }
        }
    }
    DeviceSim(exe, File(dir, "refused").apply { mkdirs() }, 185, 1, 32_768).use { d ->
        Report.group("v16/drawn lines the store refuses") { refused(d) }
    }
}

private fun info(d: DeviceSim) {
    val name = "MusicLink C3 1.6"
    val build = "nowplaying-c3@1.6.0+3f2a1b0"
    for (features2 in listOf(0, 1, 2, 3)) {
        for ((art, w, h) in listOf(Triple(0, 0, 0), Triple(20650, 240, 320), Triple(16384, 320, 240))) {
            val label = "features2 $features2, lineArt $art, ${w}x$h"
            val bytes = unhex(
                d.call("INFO16 1 220 220 24576 31 0 ${hex(name.toByteArray())} 8192 ${wireHex(build.toByteArray())} $features2 $art $w $h")
                    .single().substring(2),
            )
            val info = DeviceInfoCodec.decode(bytes)
            Report.check("INFO decodes ($label)", info != null)
            if (info == null) continue
            Report.eq("power off bit ($label)", features2 and 1 != 0, info.supportsPowerOff)
            Report.eq("drawn lyrics bit ($label)", features2 and 2 != 0, info.supportsDrawnLyrics)
            Report.eq("lineArtBytes ($label)", art, info.lineArtBytes)
            Report.eq("screen ($label)", "${w}x$h", "${info.screenWidth}x${info.screenHeight}")
            Report.eq("buildId ($label)", build, info.buildId)
            Report.eq("canDrawLyrics ($label)", features2 and 2 != 0 && art > 0 && w > 0, info.canDrawLyrics)
            val k = DeviceInfoCodec.encode(
                DeviceInfo(
                    1, ArtFormat.fromWire(1), 220, 220, 24576, true, true, 0, name,
                    supportsDisplaySettings = true,
                    supportsLyrics = true,
                    maxLyricsBytes = 8192,
                    supportsUpdateMode = true,
                    buildId = build,
                    supportsPowerOff = features2 and 1 != 0,
                    supportsDrawnLyrics = features2 and 2 != 0,
                    lineArtBytes = art,
                    screenWidth = w,
                    screenHeight = h,
                ),
            )
            Report.eq("Kotlin INFO encoding == firmware ($label)", hex(bytes), hex(k))
        }
    }
}

private class Sender(private val d: DeviceSim, mtu: Int) {
    private val writer = PacketWriter()
    private val max = Protocol.maxPacketSize(mtu)
    fun send(frame: ByteArray) {
        for (p in writer.packetize(frame, max)) d.packet(p)
    }
}

private fun powerOff(d: DeviceSim, mtu: Int) {
    Report.eq("no power off yet", "O 0", d.call("POWEROFFS").single())
    Sender(d, mtu).send(PhoneFrames.powerOff())
    Report.eq("one POWER_OFF arrived (mtu $mtu)", "O 1", d.call("POWEROFFS").single())
}

/** Fixed-width stand-in for the phone's fonts: same rules as the real ones, easy numbers. */
private object FakeFonts : LineArtFonts {
    private val heights = intArrayOf(20, 28, 36, 48)
    private val advance = intArrayOf(10, 14, 18, 24)
    override fun height(font: Int) = heights[font.coerceIn(0, 3)]
    override fun width(font: Int, text: String) = text.codePointCount(0, text.length) * advance[font.coerceIn(0, 3)]
}

/** A deterministic "drawing" of each word (coverage ramps), packed like LyricLinePainter does. */
private fun fakeArt(trackId: Long, index: Int, text: String, w: Int, h: Int, bpp: Int, slot: Int): LineArt? {
    val placed = LineArtLayout.layout(LineArtFrames.sentText(text), index, w, h, FakeFonts)
    if (placed.isEmpty() || placed.size > LineArtFrames.MAX_WORDS) return null
    val words = ArrayList<LineArtWord>()
    val out = java.io.ByteArrayOutputStream()
    for ((k, p) in placed.withIndex()) {
        val ww = p.w.coerceIn(1, w)
        val hh = p.h.coerceIn(1, LineArtFrames.MAX_WORD_HEIGHT)
        val alpha = ByteArray(ww * hh) { i -> (((i % ww) * 7 + (i / ww) * 13 + k * 31 + index) % 256).toByte() }
        out.write(LineArtFrames.pack(alpha, ww, hh, bpp))
        words += LineArtWord(p.x, p.y, ww, hh, p.at)
    }
    val pixels = out.toByteArray()
    if (pixels.size > slot) return null
    return LineArt(trackId, index, LineArtFrames.textCrc(text), w, h, bpp, words, pixels)
}

private fun query(d: DeviceSim, a: LineArt): String =
    d.call("LINEART %08x %d %08x %d %d".format(a.trackId, a.index, a.textCrc, a.width, a.height)).single()

private fun expected(a: LineArt): String =
    "A 1 ${a.bpp} ${a.words.size} ${a.pixels.size} ${"%08x".format(Crc32.of(a.pixels))} " +
        a.words.joinToString("") { "${it.x},${it.y},${it.w},${it.h},${it.at};" }

private fun drawnLines(d: DeviceSim, mtu: Int) {
    val slot = 20650
    d.call("LEND $slot")
    val s = Sender(d, mtu)
    val track = 0x51943166L
    val lines = listOf(
        "Paper boats drift on the morning tide",
        "Hum along",
        "Café ☕ 日本",
        "Lanterns sway above the quiet harbour wall tonight",
        "Go",
    )
    val sent = ArrayList<LineArt>()
    for ((i, text) in lines.withIndex()) {
        for (bpp in listOf(4, 2)) {
            val (w, h) = if (i % 2 == 0) 240 to 320 else 320 to 240
            val art = fakeArt(track, i, text, w, h, bpp, slot) ?: continue
            for (f in LineArtFrames.frames(art, LineArtFrames.dataChunk(mtu))) s.send(f)
            Report.eq("line $i at $bpp bpp lands whole (mtu $mtu, ${art.pixels.size} B)", expected(art), query(d, art))
            sent += art
        }
    }
    Report.check("several lines were drawn (mtu $mtu)", sent.size >= 8) { "${sent.size}" }
    // Three slots: line i lives in slot i % 3, so the newest three are still there.
    val last = sent.last()
    Report.eq("newest line still there", expected(last), query(d, last))
    // A different text (CRC), screen or track never matches a stored picture.
    Report.check("other text misses", query(d, LineArt(last.trackId, last.index, last.textCrc xor 1, last.width, last.height, 4, emptyList(), ByteArray(0))).startsWith("A 0"))
    Report.check("other rotation misses", query(d, LineArt(last.trackId, last.index, last.textCrc, last.height, last.width, 4, emptyList(), ByteArray(0))).startsWith("A 0"))
    Report.check("other track misses", query(d, LineArt(last.trackId + 1, last.index, last.textCrc, last.width, last.height, 4, emptyList(), ByteArray(0))).startsWith("A 0"))
    // Taking the memory back drops everything.
    d.call("LEND 0")
    Report.check("no memory, no line", query(d, last).startsWith("A 0"))
}

private fun refused(d: DeviceSim) {
    val s = Sender(d, 185)
    val track = 0x0BADF00DL
    val word = LineArtWord(10, 10, 40, 20, 0)
    fun art(index: Int, bpp: Int, words: List<LineArtWord>, size: Int) =
        LineArt(track, index, LineArtFrames.textCrc("Line $index"), 240, 320, bpp, words, ByteArray(size) { 0x5A })
    // No memory lent yet: nothing is kept.
    val good = art(0, 4, listOf(word), LineArtFrames.wordBytes(40, 20, 4))
    for (f in LineArtFrames.frames(good, 160)) s.send(f)
    Report.check("refused with no memory", query(d, good).startsWith("A 0"))

    d.call("LEND 1000")
    for (f in LineArtFrames.frames(good, 160)) s.send(f)
    Report.eq("fits once memory is lent", expected(good), query(d, good))

    val big = art(1, 4, listOf(LineArtWord(0, 0, 200, 40, 0)), LineArtFrames.wordBytes(200, 40, 4))
    for (f in LineArtFrames.frames(big, 160)) s.send(f)
    Report.check("bigger than a slot is refused (${big.pixels.size} B)", query(d, big).startsWith("A 0"))

    // bpp 3 never comes from the app; build it by hand from a good header.
    val bad = LineArtFrames.begin(art(2, 4, listOf(word), LineArtFrames.wordBytes(40, 20, 4))).also { it[15] = 3 }
    s.send(bad)
    Report.check("bpp 3 is refused", query(d, art(2, 3, listOf(word), 0)).startsWith("A 0"))

    val wrongSize = art(3, 4, listOf(word), LineArtFrames.wordBytes(40, 20, 4) - 1)
    for (f in LineArtFrames.frames(wrongSize, 160)) s.send(f)
    Report.check("size that doesn't match the words is refused", query(d, wrongSize).startsWith("A 0"))

    val tall = art(4, 2, listOf(LineArtWord(0, 0, 8, LineArtFrames.MAX_WORD_HEIGHT + 1, 0)), LineArtFrames.wordBytes(8, LineArtFrames.MAX_WORD_HEIGHT + 1, 2))
    for (f in LineArtFrames.frames(tall, 160)) s.send(f)
    Report.check("word taller than allowed is refused", query(d, tall).startsWith("A 0"))

    // Out-of-order data: the line won't be whole.
    val order = art(5, 4, listOf(word), LineArtFrames.wordBytes(40, 20, 4))
    val frames = LineArtFrames.frames(order, 100)
    s.send(frames[0])
    s.send(frames[2])
    s.send(frames[1])
    Report.check("out-of-order data is not kept", query(d, order).startsWith("A 0"))
}
