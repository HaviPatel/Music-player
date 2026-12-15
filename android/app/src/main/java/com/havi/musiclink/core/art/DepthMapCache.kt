package com.havi.musiclink.core.art

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

// Plain JVM (java.io, no android.*): unit-tested on the JVM.

/**
 * Saved depth maps for 3D covers, one small file per cover ([DepthMap.key]) in [dir]
 * (cacheDir/depth_maps): "DMAP1" + the [DepthMap.SIZE]² map, deflated (~20-40 KB each). Reading one
 * marks it as used; once the folder passes [maxBytes] the least recently used go first.
 */
class DepthMapCache(private val dir: File, private val maxBytes: Long = MAX_BYTES) {
    fun read(key: String): ByteArray? {
        val file = File(dir, key + SUFFIX)
        if (!file.isFile) return null
        return try {
            val bytes = file.readBytes()
            if (bytes.size <= MAGIC.size || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
            val inflater = Inflater()
            val map = ByteArray(DepthMap.SIZE * DepthMap.SIZE)
            try {
                inflater.setInput(bytes, MAGIC.size, bytes.size - MAGIC.size)
                val n = inflater.inflate(map)
                if (n != map.size || !inflater.finished()) return null
            } finally {
                inflater.end()
            }
            file.setLastModified(System.currentTimeMillis())
            map
        } catch (e: IOException) {
            null
        } catch (e: DataFormatException) {
            null
        }
    }

    fun write(key: String, map: ByteArray) {
        require(map.size == DepthMap.SIZE * DepthMap.SIZE) { "not a depth map" }
        try {
            dir.mkdirs()
            val out = ByteArrayOutputStream(48 * 1024)
            out.write(MAGIC)
            val deflater = Deflater(Deflater.BEST_COMPRESSION)
            try {
                deflater.setInput(map)
                deflater.finish()
                val buffer = ByteArray(16 * 1024)
                while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            } finally {
                deflater.end()
            }
            val tmp = File(dir, "$key$SUFFIX.part")
            tmp.writeBytes(out.toByteArray())
            if (!tmp.renameTo(File(dir, key + SUFFIX))) tmp.delete()
            trim()
        } catch (e: IOException) {
            // (a full disk: the map is worked out again next time)
        }
    }

    private fun trim() {
        val files = dir.listFiles { f -> f.name.endsWith(SUFFIX) }.orEmpty()
        val drop = toEvict(files.map { Entry(it.name, it.length(), it.lastModified()) }, maxBytes)
        for (name in drop) File(dir, name).delete()
    }

    data class Entry(val name: String, val bytes: Long, val lastUsed: Long)

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
        private const val SUFFIX = ".depth"
        private val MAGIC = "DMAP1".toByteArray(Charsets.US_ASCII)

        /** The least recently used entries to delete so the rest fit [maxBytes]. */
        fun toEvict(entries: List<Entry>, maxBytes: Long): List<String> {
            var total = entries.sumOf { it.bytes }
            val out = ArrayList<String>()
            for (e in entries.sortedBy { it.lastUsed }) {
                if (total <= maxBytes) break
                out += e.name
                total -= e.bytes
            }
            return out
        }
    }
}
