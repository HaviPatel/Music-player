package com.havi.musiclink.core.pictures

import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Pure Kotlin (no android.* imports), unit-tested on the JVM.

/**
 * A baseline JPEG encoder with full colour detail (4:4:4: no halved colour, unlike Android's
 * Bitmap.compress), for pictures and pixel art on the display (PROTOCOL.md §17). The display's
 * JPEGDEC reads baseline Huffman JPEGs; 4:4:4 keeps thin coloured edges and pixel art sharp.
 */
object JpegEncoder {
    /** [argb]: [width] x [height] pixels, 0xAARRGGBB (alpha ignored). [quality] 1..100. */
    fun encode(argb: IntArray, width: Int, height: Int, quality: Int): ByteArray {
        require(width in 1..0xFFFF && height in 1..0xFFFF && argb.size >= width * height) { "bad size" }
        val q = quality.coerceIn(1, 100)
        val lumaQ = scaledTable(LUMA_Q, q)
        val chromaQ = scaledTable(CHROMA_Q, q)
        val out = ByteArrayOutputStream(width * height / 4 + 1024)
        writeHeaders(out, width, height, lumaQ, chromaQ)
        val bits = BitWriter(out)
        val lumaDiv = divisors(lumaQ)
        val chromaDiv = divisors(chromaQ)
        val y = FloatArray(64)
        val cb = FloatArray(64)
        val cr = FloatArray(64)
        val coeffs = IntArray(64)
        var dcY = 0
        var dcCb = 0
        var dcCr = 0
        for (by in 0 until height step 8) {
            for (bx in 0 until width step 8) {
                for (j in 0 until 8) {
                    val py = minOf(by + j, height - 1)
                    for (i in 0 until 8) {
                        val px = minOf(bx + i, width - 1)
                        val p = argb[py * width + px]
                        val r = (p shr 16 and 0xFF).toFloat()
                        val g = (p shr 8 and 0xFF).toFloat()
                        val b = (p and 0xFF).toFloat()
                        val k = j * 8 + i
                        y[k] = 0.299f * r + 0.587f * g + 0.114f * b - 128f
                        cb[k] = -0.168736f * r - 0.331264f * g + 0.5f * b
                        cr[k] = 0.5f * r - 0.418688f * g - 0.081312f * b
                    }
                }
                dcY = block(y, lumaDiv, coeffs, dcY, bits, DC_LUMA, AC_LUMA)
                dcCb = block(cb, chromaDiv, coeffs, dcCb, bits, DC_CHROMA, AC_CHROMA)
                dcCr = block(cr, chromaDiv, coeffs, dcCr, bits, DC_CHROMA, AC_CHROMA)
            }
        }
        bits.flush()
        out.write(0xFF)
        out.write(0xD9)
        return out.toByteArray()
    }

    // ---- tables (ITU T.81 Annex K) ----------------------------------------------------------------

    private val LUMA_Q = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
    )
    private val CHROMA_Q = intArrayOf(
        17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99,
        24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
    )

    /** Natural order index of each zigzag position. */
    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
    )

    private class Huffman(val counts: IntArray, val values: IntArray) {
        val code = IntArray(256)
        val size = IntArray(256)

        init {
            var c = 0
            var k = 0
            for (len in 1..16) {
                repeat(counts[len - 1]) {
                    val v = values[k++]
                    code[v] = c
                    size[v] = len
                    c++
                }
                c = c shl 1
            }
        }
    }

    private val DC_LUMA = Huffman(
        intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
    )
    private val DC_CHROMA = Huffman(
        intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0),
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
    )
    private val AC_LUMA = Huffman(
        intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d),
        hex(
            "01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa",
        ),
    )
    private val AC_CHROMA = Huffman(
        intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77),
        hex(
            "000102031104052131061241510761711322328108144291a1b1c109233352f0156272d10a162434e125f11718191a262728292a35363738393a434445464748494a535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa",
        ),
    )

    private fun hex(s: String): IntArray = IntArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16) }

    /** The libjpeg quality scaling. */
    private fun scaledTable(base: IntArray, quality: Int): IntArray {
        val scale = if (quality < 50) 5000 / quality else 200 - quality * 2
        return IntArray(64) { ((base[it] * scale + 50) / 100).coerceIn(1, 255) }
    }

    // ---- DCT -------------------------------------------------------------------------------------

    private val COS = Array(8) { x -> FloatArray(8) { u -> cos((2 * x + 1) * u * Math.PI / 16).toFloat() } }
    private val C0 = (1.0 / sqrt(2.0)).toFloat()

    /** 1 / (quant * the DCT's scale) per natural-order position. */
    private fun divisors(q: IntArray): FloatArray = FloatArray(64) { 1f / q[it] }

    private val tmp = ThreadLocal.withInitial { FloatArray(64) }

    private fun block(
        data: FloatArray,
        div: FloatArray,
        coeffs: IntArray,
        prevDc: Int,
        bits: BitWriter,
        dcTable: Huffman,
        acTable: Huffman,
    ): Int {
        val t = tmp.get()
        // rows
        for (j in 0 until 8) {
            for (u in 0 until 8) {
                var s = 0f
                for (x in 0 until 8) s += data[j * 8 + x] * COS[x][u]
                t[j * 8 + u] = s * (if (u == 0) C0 else 1f) / 2f
            }
        }
        // columns + quantize
        for (u in 0 until 8) {
            for (v in 0 until 8) {
                var s = 0f
                for (yy in 0 until 8) s += t[yy * 8 + u] * COS[yy][v]
                val f = s * (if (v == 0) C0 else 1f) / 2f
                coeffs[v * 8 + u] = (f * div[v * 8 + u]).roundToInt()
            }
        }
        val dc = coeffs[0]
        val diff = dc - prevDc
        val dcCat = category(diff)
        bits.write(dcTable.code[dcCat], dcTable.size[dcCat])
        if (dcCat > 0) bits.write(amplitude(diff, dcCat), dcCat)
        var run = 0
        for (k in 1 until 64) {
            val c = coeffs[ZIGZAG[k]]
            if (c == 0) {
                run++
                continue
            }
            while (run > 15) {
                bits.write(acTable.code[0xF0], acTable.size[0xF0])
                run -= 16
            }
            val cat = category(c)
            val sym = (run shl 4) or cat
            bits.write(acTable.code[sym], acTable.size[sym])
            bits.write(amplitude(c, cat), cat)
            run = 0
        }
        if (run > 0) bits.write(acTable.code[0x00], acTable.size[0x00])
        return dc
    }

    private fun category(v: Int): Int {
        var a = if (v < 0) -v else v
        var n = 0
        while (a != 0) {
            n++
            a = a shr 1
        }
        return n
    }

    private fun amplitude(v: Int, cat: Int): Int = if (v >= 0) v else v + (1 shl cat) - 1

    // ---- file structure --------------------------------------------------------------------------

    private fun writeHeaders(out: ByteArrayOutputStream, w: Int, h: Int, lq: IntArray, cq: IntArray) {
        out.write(0xFF); out.write(0xD8) // SOI
        // JFIF APP0
        out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
        // DQT
        for ((id, table) in listOf(0 to lq, 1 to cq)) {
            out.write(0xFF); out.write(0xDB); out.write(0); out.write(67); out.write(id)
            for (k in 0 until 64) out.write(table[ZIGZAG[k]])
        }
        // SOF0, 3 components, 1x1 sampling each (4:4:4)
        out.write(0xFF); out.write(0xC0); out.write(0); out.write(17); out.write(8)
        out.write(h shr 8); out.write(h and 0xFF); out.write(w shr 8); out.write(w and 0xFF)
        out.write(3)
        out.write(1); out.write(0x11); out.write(0)
        out.write(2); out.write(0x11); out.write(1)
        out.write(3); out.write(0x11); out.write(1)
        // DHT
        writeHuffman(out, 0x00, DC_LUMA)
        writeHuffman(out, 0x10, AC_LUMA)
        writeHuffman(out, 0x01, DC_CHROMA)
        writeHuffman(out, 0x11, AC_CHROMA)
        // SOS
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 12, 3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0))
    }

    private fun writeHuffman(out: ByteArrayOutputStream, classId: Int, t: Huffman) {
        val len = 2 + 1 + 16 + t.values.size
        out.write(0xFF); out.write(0xC4); out.write(len shr 8); out.write(len and 0xFF); out.write(classId)
        for (c in t.counts) out.write(c)
        for (v in t.values) out.write(v)
    }

    private class BitWriter(private val out: ByteArrayOutputStream) {
        private var acc = 0
        private var n = 0

        fun write(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                acc = (acc shl 1) or ((value shr i) and 1)
                n++
                if (n == 8) emit()
            }
        }

        private fun emit() {
            out.write(acc)
            if (acc == 0xFF) out.write(0) // byte stuffing
            acc = 0
            n = 0
        }

        fun flush() {
            if (n > 0) {
                acc = (acc shl (8 - n)) or ((1 shl (8 - n)) - 1) // pad with 1s
                n = 8
                emit()
            }
        }
    }
}
