package com.havi.musiclink.interop

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PhoneFrames
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.UpdateSecrets
import com.havi.musiclink.core.protocol.UpdateStatusCode
import java.io.File
import java.util.Random

/**
 * v1.2 (PROTOCOL.md §10) against the real firmware codec:
 *  * UPDATE_MODE (Kotlin PhoneFrames + UpdateSecrets) -> firmware parse + secret check ->
 *    UPDATE_STATUS (firmware encoder) -> Kotlin DeviceMessage.decode, at several MTUs; bad
 *    secrets come back BAD_SECRET;
 *  * INFO: feature bit 4 and the trailing buildId, encoded on each side and decoded on the other.
 */
internal fun v12Scenarios(root: File, exe: String) {
    val dir = File(root, "v12").apply {
        deleteRecursively()
        mkdirs()
    }
    for (mtu in listOf(23, 185, 517)) {
        DeviceSim(exe, File(dir, "mtu$mtu").apply { mkdirs() }, mtu, 1, 32_768).use { d ->
            Report.group("v12/update mode mtu=$mtu (UPDATE_MODE -> UPDATE_STATUS)") { updateMode(d, mtu) }
        }
    }
    DeviceSim(exe, File(dir, "info").apply { mkdirs() }, 23, 1, 32_768).use { d ->
        Report.group("v12/info (feature bit 4 + buildId, both directions)") { info(d) }
    }
}

private fun updateMode(d: DeviceSim, mtu: Int) {
    val writer = PacketWriter()
    val reader = PacketReader()
    val maxPacket = Protocol.maxPacketSize(mtu)
    fun send(frame: ByteArray): List<DeviceMessage> {
        val out = ArrayList<DeviceMessage>()
        for (p in writer.packetize(frame, maxPacket)) {
            for (n in d.packet(p)) reader.feed(n)?.let { f -> DeviceMessage.decode(f)?.let { out += it } }
        }
        return out
    }

    // Secrets the app generates: every length it may use, always accepted, answered READY + hotspot.
    val random = Random(1234L + mtu)
    for (length in listOf(8, 16, 20, 40, 63)) {
        val secret = UpdateSecrets.generate(random, length)
        Report.check("generated secret is valid ($length)", UpdateSecrets.isValid(secret)) { secret }
        val replies = send(PhoneFrames.updateMode(secret))
        val reply = replies.singleOrNull() as? DeviceMessage.UpdateStatus
        Report.check("one UPDATE_STATUS for a $length-character secret", reply != null) { "$replies" }
        Report.eq("READY ($length)", UpdateStatusCode.READY, reply?.status)
        Report.eq("hotspot name ($length)", "MusicLink-51AB", reply?.ssid)
    }

    // Secrets the app never sends (raw frames): the firmware refuses them, the app reads why.
    for (bad in listOf("short12", "a".repeat(64), "has space1", "dash-dash-1", "cafécafé")) {
        Report.check("app rejects '$bad' itself", !UpdateSecrets.isValid(bad))
        val bytes = bad.toByteArray()
        val frame = byteArrayOf(FrameType.UPDATE_MODE.toByte(), bytes.size.toByte()) + bytes
        val reply = send(frame).singleOrNull() as? DeviceMessage.UpdateStatus
        Report.eq("BAD_SECRET for '$bad'", UpdateStatusCode.BAD_SECRET, reply?.status)
        Report.eq("no hotspot for '$bad'", "", reply?.ssid)
    }
}

private fun info(d: DeviceSim) {
    val name = "MusicLink C3 1.2"
    for (features in listOf(0x03, 0x13, 0x1F)) {
        for (maxLyrics in listOf(0, 8192)) {
            for (build in listOf("", "nowplaying-c3@1.2.0+3f2a1b0", "x".repeat(80))) {
                val nameHex = hex(name.toByteArray())
                val buildHex = wireHex(build.toByteArray())
                val bytes = unhex(d.call("INFO12 1 220 220 24576 $features 0 $nameHex $maxLyrics $buildHex").single().substring(2))
                val label = "features $features, maxLyrics $maxLyrics, build ${build.length} chars"
                val info = DeviceInfoCodec.decode(bytes)
                Report.check("INFO decodes ($label)", info != null)
                if (info == null) continue
                Report.eq("update mode bit ($label)", features and 0x10 != 0, info.supportsUpdateMode)
                Report.eq("buildId ($label)", build.take(Protocol.MAX_BUILD_ID_BYTES), info.buildId)
                Report.eq("maxLyricsBytes ($label)", maxLyrics, info.maxLyricsBytes)
                Report.eq("lyrics ($label)", features and 8 != 0 && maxLyrics > 0, info.supportsLyrics)
                Report.eq("name ($label)", name, info.firmwareName)
                // Kotlin encoder == C++ encoder for the same INFO.
                val k = DeviceInfoCodec.encode(
                    DeviceInfo(
                        1, ArtFormat.fromWire(1), 220, 220, 24576, features and 1 != 0, features and 2 != 0, 0, name,
                        supportsDisplaySettings = features and 4 != 0,
                        supportsLyrics = features and 8 != 0,
                        maxLyricsBytes = maxLyrics,
                        supportsUpdateMode = features and 0x10 != 0,
                        buildId = build,
                    ),
                )
                Report.eq("Kotlin INFO encoding == firmware ($label)", hex(bytes), hex(k))
            }
        }
    }
}
