package com.havi.musiclink.core.library

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread
import java.security.MessageDigest
import kotlin.random.Random

/**
 * UpdaterClient against a stand-in for C3Updater's HTTP side (PROTOCOL.md §10.3). The stand-in
 * reads the upload the strict way the ESP32 WebServer does: the boundary from Content-Type, a
 * part with Content-Disposition (name + filename) and Content-Type, the bytes, the closing
 * boundary.
 */
class UpdaterClientTest {
    private lateinit var server: ServerSocket
    private lateinit var client: UpdaterClient
    private val secret = "Zt8sQ2mN4vXc7LpA"
    private var received: ByteArray? = null
    private var headers: Map<String, String> = emptyMap()
    private var slotBytes = 1_310_720L

    /** One HTTP/1.1 request as a tiny server sees it (the ESP32 WebServer reads it the same way). */
    private class Exchange(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
        var code = 500
        var answer = ""
    }

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true, name = "fake-updater") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { serve(it) }
            }
        }
        val base = "http://127.0.0.1:${server.localPort}"
        client = UpdaterClient({ url -> url.openConnection() as HttpURLConnection }, base)
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream()
        val head = readHead(input) ?: return
        val lines = head.split("\r\n")
        val (method, path) = lines.first().split(" ").let { it[0] to it[1] }
        val hdrs = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        val length = hdrs.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.toIntOrNull() ?: 0
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val n = input.read(body, got, length - got)
            if (n < 0) break
            got += n
        }
        val ex = Exchange(method, path, hdrs, body.copyOf(got))
        when (path) {
            "/info" -> reply(ex, 200, """{"updater":"C3Updater 2.0","api":2,"name":"MusicLink-1A2B","slotBytes":$slotBytes,"program":"NowPlayingC3","failed":false}""")
            "/update" -> handleUpdate(ex)
            else -> reply(ex, 404, """{"ok":false,"error":"not found"}""")
        }
        val bytes = ex.answer.toByteArray()
        val out = socket.getOutputStream()
        out.write(
            ("HTTP/1.1 ${ex.code} X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(),
        )
        out.write(bytes)
        out.flush()
    }

    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return String(out.toByteArray(), Charsets.ISO_8859_1).trimEnd()
        }
    }

    private fun reply(ex: Exchange, code: Int, body: String) {
        ex.code = code
        ex.answer = body
    }

    private fun handleUpdate(ex: Exchange) {
        if (ex.method != "POST") return reply(ex, 405, """{"ok":false,"error":"POST only"}""")
        headers = listOf("X-Secret", "X-Size", "X-MD5", "Content-Type", "Content-Length")
            .associateWith { key -> ex.headers.entries.firstOrNull { it.key.equals(key, true) }?.value.orEmpty() }
        val body = ex.body
        if (headers["Content-Length"] != body.size.toString()) return reply(ex, 400, """{"ok":false,"error":"length"}""")
        if (headers["X-Secret"] != secret) return reply(ex, 403, """{"ok":false,"error":"wrong secret"}""")
        val contentType = headers.getValue("Content-Type")
        val boundary = contentType.substringAfter("multipart/form-data; boundary=", "")
        if (boundary.isEmpty() || !boundary.all { it.isLetterOrDigit() }) return reply(ex, 400, """{"ok":false,"error":"content type"}""")
        val text = String(body, Charsets.ISO_8859_1)
        val start = "--$boundary\r\n"
        if (!text.startsWith(start)) return reply(ex, 400, """{"ok":false,"error":"no first boundary"}""")
        val headerEnd = text.indexOf("\r\n\r\n", start.length)
        val partHeaders = text.substring(start.length, headerEnd).split("\r\n")
        val disposition = partHeaders.firstOrNull { it.startsWith("Content-Disposition: form-data;") }
        if (disposition == null || !disposition.contains("name=\"") || !disposition.contains("filename=\"")) {
            return reply(ex, 400, """{"ok":false,"error":"no file part"}""")
        }
        if (partHeaders.none { it.startsWith("Content-Type: ") }) return reply(ex, 400, """{"ok":false,"error":"no part type"}""")
        val end = "\r\n--$boundary--\r\n"
        if (!text.endsWith(end)) return reply(ex, 400, """{"ok":false,"error":"no closing boundary"}""")
        val data = body.copyOfRange(headerEnd + 4, body.size - end.length)
        if (headers["X-Size"] != data.size.toString()) return reply(ex, 400, """{"ok":false,"error":"size mismatch"}""")
        if (data.size > slotBytes) return reply(ex, 400, """{"ok":false,"error":"too big for this board"}""")
        if (headers["X-MD5"] != md5(data)) return reply(ex, 400, """{"ok":false,"error":"MD5 Check Failed"}""")
        received = data
        reply(ex, 200, """{"ok":true}""")
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun readsInfo() {
        val info = client.info()
        assertEquals("C3Updater 2.0", info.updater)
        assertEquals(2, info.api)
        assertEquals("MusicLink-1A2B", info.name)
        assertEquals(1_310_720L, info.slotBytes)
        assertEquals("NowPlayingC3", info.program)
        assertEquals(false, info.failed)
    }

    @Test
    fun uploadsTheImageExactly() {
        val image = Random(7).nextBytes(300_123).also { it[0] = 0xE9.toByte() }
        val progress = mutableListOf<Long>()
        client.upload(image, md5(image), secret) { sent, total ->
            assertEquals(image.size.toLong(), total)
            progress += sent
        }
        assertArrayEquals(image, received)
        assertEquals(secret, headers["X-Secret"])
        assertEquals(image.size.toString(), headers["X-Size"])
        assertTrue("progress only goes up", progress.zipWithNext().all { (a, b) -> b > a })
        assertEquals(image.size.toLong(), progress.last())
    }

    @Test
    fun wrongSecretIsReportedAs403() {
        val image = ByteArray(1000) { it.toByte() }
        try {
            client.upload(image, md5(image), "WrongSecret123")
            fail("expected an error")
        } catch (e: UpdaterClient.UpdaterException) {
            assertEquals(403, e.httpCode)
            assertEquals("wrong secret", e.message)
        }
    }

    @Test
    fun deviceErrorsComeThroughWithTheirReason() {
        val image = ByteArray(5000) { 1 }
        try {
            client.upload(image, "0".repeat(32), secret)
            fail("expected an error")
        } catch (e: UpdaterClient.UpdaterException) {
            assertEquals(400, e.httpCode)
            assertEquals("MD5 Check Failed", e.message)
        }
        slotBytes = 100
        try {
            client.upload(image, md5(image), secret)
            fail("expected an error")
        } catch (e: UpdaterClient.UpdaterException) {
            assertEquals("too big for this board", e.message)
        }
    }

    @Test
    fun cancelStopsIt() {
        client.cancel()
        try {
            client.info()
            fail("expected cancelled")
        } catch (e: java.io.IOException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test
    fun multipartLooksLikeABrowserUpload() {
        val body = UpdaterClient.Multipart(byteArrayOf(1, 2, 3), boundary = "MusicLinkabc123")
        assertEquals("multipart/form-data; boundary=MusicLinkabc123", body.contentType)
        val expected = "--MusicLinkabc123\r\n" +
            "Content-Disposition: form-data; name=\"firmware\"; filename=\"firmware.bin\"\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "\r\n" +
            "\u0001\u0002\u0003" +
            "\r\n--MusicLinkabc123--\r\n"
        assertEquals(expected, String(body.toByteArray(), Charsets.ISO_8859_1))
        assertEquals(expected.length.toLong(), body.length)
        assertTrue(UpdaterClient.Multipart.newBoundary().matches(Regex("MusicLink[0-9a-f]{24}")))
    }

    @Test
    fun unusedUrlHelperStaysOnTheUpdater() {
        assertEquals("http://192.168.4.1", UpdaterClient.DEFAULT_BASE_URL)
        assertEquals("http://192.168.4.1/info", URL(UpdaterClient.DEFAULT_BASE_URL + "/info").toString())
    }
}
