package com.havi.musiclink.core.web

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The Web Player's tiny web server (docs/WEB-PLAYER.md): it serves the player page itself and a
 * small API with what the phone is playing, so a browser on this phone or on the same Wi-Fi shows
 * the real song, its cover and its lyrics, and its buttons control the phone. Plain HTTP/1.1, one
 * request per connection, plus a Server-Sent Events stream for live updates.
 *
 * Safety: everything but the page and /api/hello needs a key from pairing ([WebPlayerAuth]); the
 * Host header must be an IP address or "localhost" (a web page on some other site can't reach
 * the server through DNS rebinding); cross-site requests are only answered for the published
 * site ([allowedOrigins]). Pure JVM (java.net), so it can be run and tested off Android.
 */
class WebPlayerServer(
    private val auth: WebPlayerAuth,
    private val source: Source,
    /** The page's files by name ("index.html", "icon.svg"...), or null. */
    private val files: (String) -> ByteArray?,
    private val log: (String) -> Unit = {},
    private val allowedOrigins: Set<String> = setOf(PAGES_ORIGIN),
) {
    interface Source {
        /** [WebPlayerJson.state] for now. */
        fun state(): String

        /** [WebPlayerJson.lyrics] for the current song. */
        fun lyrics(): String

        /** The cover JPEG with this id, or null once it has changed. */
        fun cover(id: String): ByteArray?

        /** [WebPlayerJson.queue]: the songs after the current one. */
        fun queue(): String

        /** The small JPEG of Up Next entry [id] (its art was "q"), or null. */
        fun queueCover(id: Long): ByteArray?

        /**
         * "play", "pause", "toggle", "next", "previous", "seek" (value = ms), "nudge" (value = ms),
         * "queue" (value = the Up Next entry's id).
         */
        fun command(name: String, value: Long): Boolean
    }

    @Volatile private var socket: ServerSocket? = null
    @Volatile private var pool: ExecutorService? = null
    private val open = AtomicInteger()
    private val streams = Collections.synchronizedSet(HashSet<Socket>())
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    @Volatile private var version = 0L

    /** Called with the number of open live streams whenever it changes (a browser is watching while > 0). */
    @Volatile var onWatchers: (Int) -> Unit = {}

    val port: Int get() = socket?.localPort ?: 0
    val running: Boolean get() = socket?.isClosed == false

    /**
     * Starts listening on [port] (or the next free one of a few); on all networks when [lan], else
     * only for this phone. Returns the port. Throws [IOException] when none is free.
     */
    @Synchronized
    fun start(port: Int, lan: Boolean): Int {
        stop()
        val bind = if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress()
        var last: IOException? = null
        for (p in port until port + PORT_TRIES) {
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(bind, p), BACKLOG)
            } catch (e: IOException) {
                s.close()
                last = e
                continue
            }
            socket = s
            val workers = Executors.newCachedThreadPool { r -> Thread(r, "web-player").apply { isDaemon = true } }
            pool = workers
            Thread({ acceptLoop(s, workers) }, "web-player-accept").apply { isDaemon = true }.start()
            log("Web Player on port $p (${if (lan) "this phone and Wi-Fi" else "this phone only"})")
            return p
        }
        throw last ?: IOException("no free port")
    }

    @Synchronized
    fun stop() {
        val s = socket ?: return
        socket = null
        try { s.close() } catch (_: IOException) {}
        synchronized(streams) { streams.forEach { try { it.close() } catch (_: IOException) {} }; streams.clear() }
        onWatchers(0)
        pool?.shutdownNow()
        pool = null
        changed()
        log("Web Player stopped")
    }

    /** Something the page shows changed: live streams send the new state now. */
    fun changed() {
        lock.withLock {
            version++
            wake.signalAll()
        }
    }

    private fun acceptLoop(server: ServerSocket, workers: ExecutorService) {
        while (!server.isClosed) {
            val client = try { server.accept() } catch (_: IOException) { break }
            if (open.incrementAndGet() > MAX_OPEN) {
                open.decrementAndGet()
                try { client.close() } catch (_: IOException) {}
                continue
            }
            try {
                workers.execute {
                    try { handle(client) } finally {
                        open.decrementAndGet()
                        try { client.close() } catch (_: IOException) {}
                    }
                }
            } catch (_: Exception) {
                open.decrementAndGet()
                try { client.close() } catch (_: IOException) {}
            }
        }
    }

    // ---- one request --------------------------------------------------------------------------

    internal class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)

    private fun handle(client: Socket) {
        client.soTimeout = READ_TIMEOUT_MS
        client.tcpNoDelay = true
        val input = client.getInputStream()
        val out = client.getOutputStream()
        val req = try { read(input) } catch (_: IOException) { return } ?: return reply(out, 400, emptyMap(), JSON, WebPlayerJson.error("bad-request"))
        val host = req.headers["host"].orEmpty()
        if (!hostOk(host)) return reply(out, 403, emptyMap(), JSON, WebPlayerJson.error("host"))
        val origin = req.headers["origin"]
        val cors = LinkedHashMap<String, String>()
        if (origin != null && origin != "http://$host") {
            if (origin !in allowedOrigins) return reply(out, 403, emptyMap(), JSON, WebPlayerJson.error("origin"))
            cors["Access-Control-Allow-Origin"] = origin
            cors["Vary"] = "Origin"
        }
        if (req.method == "OPTIONS") {
            cors["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS"
            cors["Access-Control-Allow-Headers"] = "Content-Type"
            cors["Access-Control-Allow-Private-Network"] = "true"
            cors["Access-Control-Max-Age"] = "600"
            return reply(out, 204, cors, null, null)
        }
        try {
            route(req, out, cors, client)
        } catch (_: SocketException) {
        } catch (e: IOException) {
            log("Web Player: ${e.message}")
        } catch (e: RuntimeException) {
            log("Web Player: ${e.javaClass.simpleName} ${e.message}")
            try { reply(out, 500, cors, JSON, WebPlayerJson.error("server")) } catch (_: IOException) {}
        }
    }

    private fun route(req: Request, out: OutputStream, cors: Map<String, String>, client: Socket) {
        val key = req.query["k"]
        val api = req.path.startsWith("/api/")
        if (api && req.path != "/api/hello" && req.path != "/api/pair" && !auth.allowed(key)) {
            return reply(out, 401, cors, JSON, WebPlayerJson.error("pair"))
        }
        when {
            req.method == "GET" && req.path == "/api/hello" ->
                reply(out, 200, cors, JSON, "{\"app\":\"Music Link\",\"api\":${WebPlayerJson.API},\"paired\":${auth.allowed(key)}}")
            req.method == "POST" && req.path == "/api/pair" -> pair(req, out, cors)
            req.method == "GET" && req.path == "/api/state" -> reply(out, 200, cors, JSON, source.state())
            req.method == "GET" && req.path == "/api/lyrics" -> reply(out, 200, cors, JSON, source.lyrics())
            req.method == "GET" && req.path == "/api/cover" -> {
                val bytes = source.cover(req.query["id"].orEmpty()) ?: return reply(out, 404, cors, JSON, WebPlayerJson.error("cover"))
                reply(out, 200, cors + ("Cache-Control" to "private, max-age=86400"), "image/jpeg", bytes)
            }
            req.method == "GET" && req.path == "/api/queue" -> reply(out, 200, cors, JSON, source.queue())
            req.method == "GET" && req.path == "/api/qcover" -> {
                val bytes = req.query["id"]?.toLongOrNull()?.let(source::queueCover) ?: return reply(out, 404, cors, JSON, WebPlayerJson.error("cover"))
                reply(out, 200, cors + ("Cache-Control" to "private, max-age=3600"), "image/jpeg", bytes)
            }
            req.method == "GET" && req.path == "/api/events" -> events(out, cors, client)
            req.method == "POST" && req.path == "/api/cmd" -> {
                val cmd = field(req.body, "cmd")
                val value = numberField(req.body, "ms") ?: 0L
                if (cmd == null || cmd !in COMMANDS) return reply(out, 400, cors, JSON, WebPlayerJson.error("command"))
                if (source.command(cmd, value)) reply(out, 204, cors, null, null) else reply(out, 409, cors, JSON, WebPlayerJson.error("unavailable"))
            }
            api -> reply(out, 404, cors, JSON, WebPlayerJson.error("not-found"))
            req.method == "GET" -> page(req.path, out, cors)
            else -> reply(out, 405, cors, JSON, WebPlayerJson.error("method"))
        }
    }

    private fun pair(req: Request, out: OutputStream, cors: Map<String, String>) {
        when (val r = auth.pair(field(req.body, "code"), field(req.body, "link"))) {
            is WebPlayerAuth.Pairing.Ok -> reply(out, 200, cors, JSON, "{\"key\":\"${r.key}\"}")
            WebPlayerAuth.Pairing.WrongCode -> reply(out, 403, cors, JSON, WebPlayerJson.error("wrong-code"))
            is WebPlayerAuth.Pairing.Locked -> reply(out, 429, cors, JSON, "{\"error\":\"locked\",\"retryMs\":${r.retryInMs}}")
        }
    }

    private fun page(path: String, out: OutputStream, cors: Map<String, String>) {
        val name = if (path == "/" || path == "/index.html") "index.html" else path.removePrefix("/")
        val type = when (name.substringAfterLast('.', "")) {
            "html" -> "text/html; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "webmanifest" -> "application/manifest+json"
            else -> null
        }
        val bytes = if (type != null && FILE_NAME.matches(name)) files(name) else null
        if (bytes == null) return reply(out, 404, cors, "text/plain; charset=utf-8", "Not found")
        val cache = if (name == "index.html") "no-cache" else "max-age=86400"
        reply(out, 200, cors + mapOf("Cache-Control" to cache, "Referrer-Policy" to "no-referrer"), type, bytes)
    }

    /** Server-Sent Events: the state now, then again whenever it changes, and every few seconds. */
    private fun events(out: OutputStream, cors: Map<String, String>, client: Socket) {
        if (streams.size >= MAX_STREAMS) return reply(out, 503, cors, JSON, WebPlayerJson.error("busy"))
        client.soTimeout = 0
        streams += client
        onWatchers(streams.size)
        try {
            val head = StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nX-Accel-Buffering: no\r\nConnection: close\r\n")
            cors.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
            out.write(head.append("\r\n").toString().toByteArray())
            out.write("retry: 2000\n\n".toByteArray())
            while (running && !client.isClosed) {
                val seen = version
                out.write(("data: " + source.state() + "\n\n").toByteArray(Charsets.UTF_8))
                out.flush()
                lock.withLock { if (version == seen && running) wake.await(TICK_MS, TimeUnit.MILLISECONDS) }
            }
        } catch (_: InterruptedException) {
        } finally {
            streams -= client
            onWatchers(streams.size)
        }
    }

    // ---- HTTP bits ----------------------------------------------------------------------------

    private fun reply(out: OutputStream, status: Int, headers: Map<String, String>, type: String?, body: Any?) {
        val bytes = when (body) {
            null -> ByteArray(0)
            is ByteArray -> body
            else -> body.toString().toByteArray(Charsets.UTF_8)
        }
        val head = StringBuilder("HTTP/1.1 ").append(status).append(' ').append(REASONS[status] ?: "Status").append("\r\n")
        if (type != null) head.append("Content-Type: ").append(type).append("\r\n")
        head.append("Content-Length: ").append(bytes.size).append("\r\n")
        head.append("Connection: close\r\nX-Content-Type-Options: nosniff\r\n")
        if (headers["Cache-Control"] == null) head.append("Cache-Control: no-store\r\n")
        headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
        out.write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val PAGES_ORIGIN = "https://havipatel.github.io"
        private const val PORT_TRIES = 10
        private const val BACKLOG = 16
        private const val MAX_OPEN = 24
        private const val MAX_STREAMS = 4
        private const val READ_TIMEOUT_MS = 10_000
        private const val TICK_MS = 5_000L
        private const val MAX_HEAD = 8192
        private const val MAX_BODY = 2048
        private const val JSON = "application/json; charset=utf-8"
        private val COMMANDS = setOf("play", "pause", "toggle", "next", "previous", "seek", "nudge", "queue")
        private val FILE_NAME = Regex("[a-z0-9][a-z0-9-]*\\.(html|svg|png|webmanifest)")
        private val REASONS = mapOf(
            200 to "OK", 204 to "No Content", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden",
            404 to "Not Found", 405 to "Method Not Allowed", 409 to "Conflict", 429 to "Too Many Requests",
            500 to "Internal Server Error", 503 to "Service Unavailable",
        )

        /** Reads one request (head up to 8 KB, body up to 2 KB); null if it isn't one. */
        internal fun read(input: InputStream): Request? {
            val head = ByteArrayOutputStream()
            var matched = 0
            while (matched < 4) {
                val c = input.read()
                if (c < 0) return null
                head.write(c)
                if (head.size() > MAX_HEAD) return null
                matched = when {
                    c == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                    c == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                    c == '\r'.code -> 1
                    else -> 0
                }
            }
            val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
            val headers = HashMap<String, String>()
            for (line in lines.drop(1)) {
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val target = parts[1]
            if (!target.startsWith("/")) return null
            val path = target.substringBefore('?')
            val query = HashMap<String, String>()
            target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.forEach { kv ->
                val k = decode(kv.substringBefore('='))
                if (k != null) query[k] = decode(kv.substringAfter('=', "")) ?: ""
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length < 0 || length > MAX_BODY) return null
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(body, got, length - got)
                if (n < 0) return null
                got += n
            }
            return Request(parts[0], path, query, headers, String(body, Charsets.UTF_8))
        }

        private fun decode(s: String): String? = try { URLDecoder.decode(s, "UTF-8") } catch (_: IllegalArgumentException) { null }

        /** An IP address (v4 or [v6]) or localhost, with an optional port: never a domain name. */
        internal fun hostOk(host: String): Boolean {
            val h = if (host.startsWith("[")) host.substringBefore(']').removePrefix("[") else host.substringBefore(':')
            if (h == "localhost") return true
            if (host.startsWith("[")) return h.isNotEmpty() && h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
            val octets = h.split('.')
            return octets.size == 4 && octets.all { o -> o.isNotEmpty() && o.length <= 3 && o.all(Char::isDigit) && o.toInt() <= 255 }
        }

        /** A string field from a small flat JSON object, e.g. {"code":"123456"}. */
        internal fun field(json: String, name: String): String? =
            Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.){0,200})\"").find(json)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\")

        internal fun numberField(json: String, name: String): Long? =
            Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(-?\\d{1,12})").find(json)?.groupValues?.get(1)?.toLongOrNull()
    }
}
