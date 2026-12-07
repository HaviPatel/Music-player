package com.havi.musiclink.core.library

import com.havi.musiclink.core.lyrics.MiniJson
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

// Pure JVM (java.net, no android.*): unit-tested against a local HTTP server.

/**
 * Talks to the display's Wi-Fi updater (C3Updater 2.0, PROTOCOL.md §10.3) once the phone is on its
 * hotspot. [open] makes the connections; on Android it's `network::openConnection` so they go over
 * the display's Wi-Fi even though it has no internet.
 *
 * Blocking calls: run them on an I/O thread. [cancel] aborts the one in progress from any thread.
 */
internal class UpdaterClient(
    private val open: (URL) -> HttpURLConnection,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    /** `GET /info`. */
    data class Info(
        val updater: String,
        val api: Int,
        val name: String,
        /** The largest program that fits; 0 if it didn't say. */
        val slotBytes: Long,
        /** The program installed now (project name), "" if none. */
        val program: String,
        /** The last program it installed didn't start properly (§10.4). */
        val failed: Boolean,
    )

    /** The updater answered with an error ([httpCode] 403: wrong secret). */
    class UpdaterException(message: String, val httpCode: Int) : IOException(message)

    @Volatile
    private var current: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
        current?.disconnect()
    }

    fun info(): Info {
        val connection = connect("/info")
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = INFO_TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val body = readBody(connection, code)
            if (code != 200) throw UpdaterException(errorOf(body) ?: "HTTP $code", code)
            val json = MiniJson.parse(body) as? Map<*, *> ?: throw IOException("not a JSON object")
            return Info(
                updater = json["updater"] as? String ?: "",
                api = (json["api"] as? Double)?.toInt() ?: 0,
                name = json["name"] as? String ?: "",
                slotBytes = (json["slotBytes"] as? Double)?.toLong() ?: 0L,
                program = json["program"] as? String ?: "",
                failed = json["failed"] as? Boolean ?: false,
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("unreadable answer: ${e.message}")
        } finally {
            done(connection)
        }
    }

    /**
     * `POST /update`: sends [image] (checked against [md5] by the device) with the [secret].
     * [onProgress] gets bytes handed to the network so far and the total. Returns when the device
     * accepted it (it then restarts into the new program); throws otherwise.
     */
    fun upload(image: ByteArray, md5: String, secret: String, onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> }) {
        val body = Multipart(image)
        val connection = connect("/update")
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = UPLOAD_TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.length)
            connection.setRequestProperty("Content-Type", body.contentType)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-Secret", secret)
            connection.setRequestProperty("X-Size", image.size.toString())
            connection.setRequestProperty("X-MD5", md5.lowercase())
            connection.outputStream.use { out ->
                body.writeTo(out) { sent ->
                    if (cancelled) throw IOException("cancelled")
                    onProgress(sent, image.size.toLong())
                }
            }
            val code = connection.responseCode
            val text = readBody(connection, code)
            val ok = runCatching { (MiniJson.parse(text) as? Map<*, *>)?.get("ok") == true }.getOrDefault(false)
            if (code != 200 || !ok) throw UpdaterException(errorOf(text) ?: "HTTP $code", code)
        } finally {
            done(connection)
        }
    }

    private fun connect(path: String): HttpURLConnection {
        if (cancelled) throw IOException("cancelled")
        val connection = open(URL(baseUrl + path))
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        current = connection
        if (cancelled) {
            connection.disconnect()
            throw IOException("cancelled")
        }
        return connection
    }

    private fun done(connection: HttpURLConnection) {
        if (current === connection) current = null
        connection.disconnect()
    }

    private fun readBody(connection: HttpURLConnection, code: Int): String {
        val stream = (if (code in 200..299) connection.inputStream else connection.errorStream) ?: return ""
        return stream.use { input ->
            val bytes = input.readNBytesCompat(MAX_ANSWER_BYTES)
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun errorOf(body: String): String? =
        runCatching { (MiniJson.parse(body) as? Map<*, *>)?.get("error") as? String }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * The request body: one file part, the way browsers and curl send a form upload (the ESP32
     * WebServer's parser expects exactly this shape).
     */
    internal class Multipart(private val image: ByteArray, boundary: String = newBoundary()) {
        val contentType = "multipart/form-data; boundary=$boundary"
        private val head = (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"firmware\"; filename=\"firmware.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "\r\n"
            ).toByteArray(Charsets.US_ASCII)
        private val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        val length: Long = head.size.toLong() + image.size + tail.size

        /** Writes the body; [progress] gets the image bytes written so far after each chunk. */
        fun writeTo(out: java.io.OutputStream, progress: (Long) -> Unit = {}) {
            out.write(head)
            var offset = 0
            while (offset < image.size) {
                val n = minOf(CHUNK_BYTES, image.size - offset)
                out.write(image, offset, n)
                offset += n
                progress(offset.toLong())
            }
            out.write(tail)
            out.flush()
        }

        fun toByteArray(): ByteArray = java.io.ByteArrayOutputStream(length.toInt()).also { writeTo(it) }.toByteArray()

        companion object {
            private val random = SecureRandom()

            fun newBoundary(): String {
                val digits = "0123456789abcdef"
                return "MusicLink" + buildString(24) { repeat(24) { append(digits[random.nextInt(16)]) } }
            }
        }
    }

    companion object {
        /** The updater's own hotspot puts it here (ESP32 soft AP default). */
        const val DEFAULT_BASE_URL = "http://192.168.4.1"
        const val CONNECT_TIMEOUT_MS = 8_000
        const val INFO_TIMEOUT_MS = 8_000

        /** After the last byte the device checks the image and its MD5 before answering. */
        const val UPLOAD_TIMEOUT_MS = 60_000
        private const val CHUNK_BYTES = 4096
        private const val MAX_ANSWER_BYTES = 16 * 1024
    }
}

/** InputStream.readNBytes is API 33 on Android: read up to [max] bytes by hand. */
internal fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (out.size() < max) {
        val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
