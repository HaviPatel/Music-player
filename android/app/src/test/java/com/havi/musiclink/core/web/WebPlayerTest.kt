package com.havi.musiclink.core.web

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPlayerTest {
    // ---- pairing ------------------------------------------------------------------------------

    @Test
    fun theRightCodePairsAndTheKeyWorks() {
        val auth = WebPlayerAuth()
        val r = auth.pair(auth.code, null)
        assertTrue(r is WebPlayerAuth.Pairing.Ok)
        val key = (r as WebPlayerAuth.Pairing.Ok).key
        assertEquals(WebPlayerAuth.KEY_CHARS, key.length)
        assertTrue(auth.allowed(key))
        assertFalse(auth.allowed(key.reversed()))
        assertFalse(auth.allowed(null))
        assertEquals(1, auth.pairedCount)
    }

    @Test
    fun fiveWrongCodesLockPairingAndChangeTheCode() {
        var t = 1_000L
        val auth = WebPlayerAuth(now = { t })
        val code = auth.code
        val wrong = if (code == "123456") "654321" else "123456"
        repeat(WebPlayerAuth.MAX_FAILURES) { assertEquals(WebPlayerAuth.Pairing.WrongCode, auth.pair(wrong, null)) }
        assertNotEquals(code, auth.code)
        assertTrue(auth.pair(auth.code, null) is WebPlayerAuth.Pairing.Locked)
        t += WebPlayerAuth.LOCK_MS + 1
        assertTrue(auth.pair(auth.code, null) is WebPlayerAuth.Pairing.Ok)
    }

    @Test
    fun aLinkPairsOnceAndExpires() {
        var t = 0L
        val auth = WebPlayerAuth(now = { t })
        val link = auth.newLink()
        assertTrue(auth.pair(null, link) is WebPlayerAuth.Pairing.Ok)
        assertEquals(WebPlayerAuth.Pairing.WrongCode, auth.pair(null, link))
        val old = auth.newLink()
        t += WebPlayerAuth.LINK_MS + 1
        assertEquals(WebPlayerAuth.Pairing.WrongCode, auth.pair(null, old))
    }

    @Test
    fun forgettingAllKeysAndSavingThem() {
        val saved = CopyOnWriteArrayList<Set<String>>()
        val auth = WebPlayerAuth(initialKeys = listOf("a".repeat(32), "short"), onChanged = { saved += it })
        assertTrue(auth.allowed("a".repeat(32)))
        assertFalse(auth.allowed("short"))
        val key = (auth.pair(auth.code, null) as WebPlayerAuth.Pairing.Ok).key
        assertEquals(setOf("a".repeat(32), key), saved.last())
        auth.forgetAll()
        assertFalse(auth.allowed(key))
        assertEquals(emptySet<String>(), saved.last())
    }

    // ---- JSON ---------------------------------------------------------------------------------

    @Test
    fun stateJsonEscapesAndCarriesTheFields() {
        val json = WebPlayerJson.state(
            WebTrack("Say \"Hi\"\n", "Mehr & co", "", "Apple Music", 200_000, 61_500, true, 1f, "c1", true, true, false),
            "l1", "synced", -500, 92.0,
        )
        assertTrue(json, json.contains("\"title\":\"Say \\\"Hi\\\"\\n\""))
        assertTrue(json.contains("\"pos\":61500"))
        assertTrue(json.contains("\"playing\":true"))
        assertTrue(json.contains("\"speed\":1,"))
        assertTrue(json.contains("\"canNext\":false"))
        assertTrue(json.contains("\"nudge\":-500"))
        assertTrue(json.contains("\"bpm\":92,"))
        assertTrue(WebPlayerJson.state(null, "", "none", null, Double.NaN).contains("\"track\":null"))
    }

    @Test
    fun stateCarriesTheQueueAndTheCoverColours() {
        val json = WebPlayerJson.state(null, "", "none", null, 0.0, "q9", intArrayOf(0xFF2D55, 0x00110A))
        assertTrue(json, json.contains("\"queue\":\"q9\""))
        assertTrue(json.contains("\"colors\":[\"#ff2d55\",\"#00110a\"]"))
        assertTrue(WebPlayerJson.state(null, "", "none", null, 0.0).contains("\"colors\":null"))
        val q = WebPlayerJson.queue("x", listOf(WebQueueItem(42, "A \"B\"", "C", 1000, "https://e.x/1.jpg")))
        assertTrue(q, q.contains("{\"id\":42,\"t\":\"A \\\"B\\\"\",\"a\":\"C\",\"d\":1000,\"art\":\"https://e.x/1.jpg\"}"))
    }

    @Test
    fun lyricsJsonCarriesFeelings() {
        val json = WebPlayerJson.lyrics("x", true, listOf(WebLine(0, listOf("hi"), intArrayOf(0), mood = 1), WebLine(900, listOf("yo"), intArrayOf(0))))
        assertTrue(json, json.contains("{\"t\":0,\"w\":[\"hi\"],\"a\":[0],\"m\":1}"))
        assertTrue(json.contains("{\"t\":900,\"w\":[\"yo\"],\"a\":[0]}"))
    }

    @Test
    fun lyricsJsonKeepsWordTimesOnlyWhenTheyMatch() {
        val json = WebPlayerJson.lyrics(
            "x", true,
            listOf(WebLine(1000, listOf("चाँद", "सा"), intArrayOf(0, 400)), WebLine(5000, listOf("a", "b"), intArrayOf(0))),
        )
        assertTrue(json, json.contains("{\"t\":1000,\"w\":[\"चाँद\",\"सा\"],\"a\":[0,400]}"))
        assertTrue(json.contains("{\"t\":5000,\"w\":[\"a\",\"b\"]}"))
    }

    // ---- the server ---------------------------------------------------------------------------

    private val commands = CopyOnWriteArrayList<String>()
    private val auth = WebPlayerAuth()
    private val server = WebPlayerServer(
        auth = auth,
        source = object : WebPlayerServer.Source {
            override fun state() = WebPlayerJson.state(null, "", "none", null, 0.0)
            override fun lyrics() = WebPlayerJson.lyrics("", false, emptyList())
            override fun cover(id: String) = if (id == "c1") byteArrayOf(1, 2, 3) else null
            override fun queue() = WebPlayerJson.queue("q1", listOf(WebQueueItem(7, "Next One", "Someone", 180_000, "q")))
            override fun queueCover(id: Long) = if (id == 7L) byteArrayOf(9) else null
            override fun command(name: String, value: Long): Boolean { commands += "$name $value"; return true }
        },
        files = { name -> if (name == "index.html") "<!doctype html>hi".toByteArray() else null },
    )
    private var port = 0

    @After
    fun stop() = server.stop()

    private data class Reply(val status: Int, val headers: Map<String, String>, val body: String)

    private fun http(method: String, path: String, body: String = "", headers: Map<String, String> = emptyMap(), host: String = "127.0.0.1:$port"): Reply {
        Socket("127.0.0.1", port).use { s ->
            val req = StringBuilder("$method $path HTTP/1.1\r\nHost: $host\r\n")
            headers.forEach { (k, v) -> req.append("$k: $v\r\n") }
            val bytes = body.toByteArray()
            req.append("Content-Length: ${bytes.size}\r\n\r\n")
            s.getOutputStream().write(req.toString().toByteArray() + bytes)
            val text = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            val head = text.substringBefore("\r\n\r\n").split("\r\n")
            val hs = head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            return Reply(head.first().split(' ')[1].toInt(), hs, text.substringAfter("\r\n\r\n"))
        }
    }

    private fun start() {
        port = server.start(18_765 + (System.nanoTime() % 500).toInt(), lan = false)
    }

    @Test
    fun servesThePageAndKeepsTheApiLocked() {
        start()
        val page = http("GET", "/")
        assertEquals(200, page.status)
        assertTrue(page.headers["content-type"]!!.startsWith("text/html"))
        assertEquals(404, http("GET", "/../secret.html").status)
        assertEquals(404, http("GET", "/missing.png").status)
        assertEquals(401, http("GET", "/api/state").status)
        assertTrue(http("GET", "/api/hello").body.contains("\"paired\":false"))
        assertEquals(403, http("POST", "/api/pair", "{\"code\":\"000000\"}").status) // (codes are 100000..999999)
        val paired = http("POST", "/api/pair", "{\"code\":\"${auth.code}\"}")
        assertEquals(200, paired.status)
        val key = WebPlayerServer.field(paired.body, "key")!!
        assertEquals(200, http("GET", "/api/state?k=$key").status)
        assertTrue(http("GET", "/api/hello?k=$key").body.contains("\"paired\":true"))
        val cover = http("GET", "/api/cover?k=$key&id=c1")
        assertEquals(200, cover.status)
        assertEquals("image/jpeg", cover.headers["content-type"])
        assertEquals(404, http("GET", "/api/cover?k=$key&id=old").status)
    }

    @Test
    fun refusesOtherSitesAndDomainNames() {
        start()
        assertEquals(403, http("GET", "/", host = "evil.example:$port").status)
        assertEquals(403, http("GET", "/api/hello", headers = mapOf("Origin" to "https://evil.example")).status)
        val pages = http("GET", "/api/hello", headers = mapOf("Origin" to WebPlayerServer.PAGES_ORIGIN))
        assertEquals(200, pages.status)
        assertEquals(WebPlayerServer.PAGES_ORIGIN, pages.headers["access-control-allow-origin"])
        val pre = http("OPTIONS", "/api/cmd", headers = mapOf("Origin" to WebPlayerServer.PAGES_ORIGIN))
        assertEquals(204, pre.status)
        assertEquals("true", pre.headers["access-control-allow-private-network"])
        assertEquals(200, http("GET", "/api/hello", headers = mapOf("Origin" to "http://127.0.0.1:$port")).status)
        assertTrue(WebPlayerServer.hostOk("[::1]:8765"))
        assertTrue(WebPlayerServer.hostOk("localhost"))
        assertFalse(WebPlayerServer.hostOk("192.168.1.300"))
        assertFalse(WebPlayerServer.hostOk("127.0.0.1.nip.io"))
    }

    @Test
    fun commandsReachThePhone() {
        start()
        val key = (auth.pair(auth.code, null) as WebPlayerAuth.Pairing.Ok).key
        assertEquals(204, http("POST", "/api/cmd?k=$key", "{\"cmd\":\"seek\",\"ms\":61500}").status)
        assertEquals(204, http("POST", "/api/cmd?k=$key", "{\"cmd\":\"toggle\"}").status)
        assertEquals(204, http("POST", "/api/cmd?k=$key", "{\"cmd\":\"queue\",\"ms\":7}").status)
        assertEquals(400, http("POST", "/api/cmd?k=$key", "{\"cmd\":\"format\"}").status)
        assertEquals(listOf("seek 61500", "toggle 0", "queue 7"), commands.toList())
        assertTrue(http("GET", "/api/queue?k=$key").body.contains("\"Next One\""))
        assertEquals(200, http("GET", "/api/qcover?k=$key&id=7").status)
        assertEquals(404, http("GET", "/api/qcover?k=$key&id=8").status)
        assertEquals(401, http("GET", "/api/queue").status)
    }

    @Test
    fun liveEventsComeAtOnceAndOnChanges() {
        val watchers = CopyOnWriteArrayList<Int>()
        server.onWatchers = { watchers += it }
        start()
        val key = (auth.pair(auth.code, null) as WebPlayerAuth.Pairing.Ok).key
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write("GET /api/events?k=$key HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
            val r = BufferedReader(InputStreamReader(s.getInputStream()))
            assertTrue(r.readLine().startsWith("HTTP/1.1 200"))
            var data = 0
            val t0 = System.currentTimeMillis()
            while (data < 2) {
                val line = r.readLine() ?: break
                if (line.startsWith("data: ")) {
                    data++
                    if (data == 1) server.changed()
                }
            }
            assertEquals(2, data)
            assertTrue("the change came at once, not on the 5 s tick", System.currentTimeMillis() - t0 < 2000)
            assertEquals(1, watchers.last())
        }
        val t1 = System.currentTimeMillis()
        while (watchers.last() != 0 && System.currentTimeMillis() - t1 < 7000) { server.changed(); Thread.sleep(50) }
        assertEquals("the stream closing is noticed", 0, watchers.last())
    }

    @Test
    fun requestParsing() {
        val req = WebPlayerServer.read("POST /api/cmd?k=ab%20c&x HTTP/1.1\r\nHost: a\r\nContent-Length: 5\r\n\r\nhello".byteInputStream())!!
        assertEquals("POST", req.method)
        assertEquals("/api/cmd", req.path)
        assertEquals("ab c", req.query["k"])
        assertEquals("", req.query["x"])
        assertEquals("hello", req.body)
        assertEquals(null, WebPlayerServer.read("GET / HTTP/1.1\r\nContent-Length: 999999\r\n\r\n".byteInputStream()))
        assertEquals(null, WebPlayerServer.read("NONSENSE\r\n\r\n".byteInputStream()))
        assertEquals("12\"3", WebPlayerServer.field("{\"code\": \"12\\\"3\"}", "code"))
        assertEquals(-500L, WebPlayerServer.numberField("{\"cmd\":\"nudge\",\"ms\":-500}", "ms"))
    }
}
