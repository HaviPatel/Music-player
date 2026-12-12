package com.havi.musiclink.core.lyrics

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

// Plain JVM (java.net, no android.*): the app and tools/lyrics-ai use it as is; tests fake [Transport].

/**
 * Asks the model about one song ([LyricsAi]): the request(s), one retry when the service is busy,
 * and the answer merged over the word-list version. Blocking: call it off the main thread.
 */
class LyricsAiClient(
    private val transport: Transport = UrlTransport(),
    /** Sees each raw answer text (tools/lyrics-ai prints them). */
    private val trace: ((String) -> Unit)? = null,
) {
    fun interface Transport {
        /** POSTs [body]; throws IOException when there's no answer (offline, timeout). */
        fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): Response
    }

    class Response(val code: Int, val body: String, val retryAfterSec: Int? = null)

    /** How a request went, for the log and Settings. */
    class Stats(
        val model: String,
        val requests: Int,
        val millis: Long,
        val promptTokens: Int,
        val completionTokens: Int,
        val asked: Int,
        val answered: Int,
        val romanized: Int,
        val servedBy: String?,
    )

    sealed interface Outcome {
        /** [lyrics]: the improved song, ready for the device. */
        class Done(val lyrics: LyricsBody, val answer: LyricsAi.Answer, val stats: Stats) : Outcome

        /**
         * [kind]: why; [message]: the service's words, if any. [retryAfterMs]: when asking again
         * (anything) makes sense; 0 = for another song right away.
         */
        class Failed(val kind: Failure, val message: String?, val retryAfterMs: Long) : Outcome
    }

    enum class Failure {
        /** No key, or not one we know. */
        NO_KEY,

        /** The service doesn't accept the key (401/403). */
        BAD_KEY,

        /** No credit left for the paid model (402). */
        NO_CREDIT,

        /** Too many requests (429): the free plan's per-minute or daily limit. */
        RATE_LIMITED,

        /** Offline, timed out, or the service had trouble. */
        UNREACHABLE,

        /** An answer, but too little of it usable. */
        BAD_ANSWER,
    }

    /**
     * Improves [original] (the lyrics as found, before romanizing) given its word-list version
     * [prepared]. [free]: OpenRouter's free copy of the model. [thinking]: let the model think first
     * (slower; tools/lyrics-ai compares).
     */
    fun improve(
        original: LyricsBody,
        prepared: LyricsBody,
        title: String,
        artist: String,
        key: String,
        free: Boolean = true,
        thinking: Boolean = false,
    ): Outcome {
        val provider = LyricsAi.providerFor(key)
        if (provider == null || !LyricsAi.looksLikeKey(key)) return Outcome.Failed(Failure.NO_KEY, null, Long.MAX_VALUE)
        val model = LyricsAi.model(provider, free)
        val plan = LyricsAi.plan(original.lines)
        val answer = LyricsAi.Answer(plan.size)
        val started = System.nanoTime()
        var requests = 0
        var promptTokens = 0
        var completionTokens = 0
        var servedBy: String? = null
        for (chunk in LyricsAi.chunks(plan)) {
            val body = LyricsAi.requestBody(provider, model, plan, chunk, title, artist, thinking)
            var attempt = 0
            while (true) {
                attempt++
                requests++
                val response = try {
                    transport.post(provider.url, LyricsAi.headers(provider, key), body, if (thinking) THINKING_TIMEOUT_MS else TIMEOUT_MS)
                } catch (e: IOException) {
                    if (attempt < 2) {
                        sleep(RETRY_PAUSE_MS)
                        continue
                    }
                    val what = if (e is SocketTimeoutException) "timed out" else e.message ?: e.javaClass.simpleName
                    return Outcome.Failed(Failure.UNREACHABLE, what, UNREACHABLE_PAUSE_MS)
                }
                val reply = LyricsAi.reply(response.body)
                when {
                    response.code == 200 && reply?.content != null -> {
                        promptTokens += reply.promptTokens
                        completionTokens += reply.completionTokens
                        servedBy = servedBy ?: reply.servedBy
                        trace?.invoke(reply.content)
                        LyricsAi.parse(reply.content, plan, chunk, answer)
                    }
                    response.code == 401 || response.code == 403 ->
                        return Outcome.Failed(Failure.BAD_KEY, reply?.error ?: "HTTP ${response.code}", Long.MAX_VALUE)
                    response.code == 402 ->
                        return Outcome.Failed(Failure.NO_CREDIT, reply?.error ?: "HTTP ${response.code}", Long.MAX_VALUE)
                    response.code == 429 -> {
                        val wait = (response.retryAfterSec ?: 0) * 1000L
                        if (attempt < 2 && wait in 1..MAX_RETRY_WAIT_MS) {
                            sleep(wait)
                            continue
                        }
                        return Outcome.Failed(Failure.RATE_LIMITED, reply?.error, maxOf(wait, RATE_LIMIT_PAUSE_MS))
                    }
                    response.code >= 500 || response.code == 408 || response.code == 200 -> { // (200: no usable text)
                        if (attempt < 2) {
                            sleep(RETRY_PAUSE_MS)
                            continue
                        }
                        return Outcome.Failed(Failure.UNREACHABLE, reply?.error ?: "HTTP ${response.code}", UNREACHABLE_PAUSE_MS)
                    }
                    else -> return Outcome.Failed(Failure.BAD_ANSWER, reply?.error ?: "HTTP ${response.code}", 0)
                }
                break
            }
        }
        if (!LyricsAi.goodEnough(plan, answer)) {
            return Outcome.Failed(Failure.BAD_ANSWER, "${answer.answered} of ${plan.size} lines answered", 0)
        }
        val stats = Stats(
            model = model,
            requests = requests,
            millis = (System.nanoTime() - started) / 1_000_000,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            asked = plan.size,
            answered = answer.answered,
            romanized = answer.romans.count { it != null },
            servedBy = servedBy,
        )
        return Outcome.Done(LyricsAi.merge(original, prepared, plan, answer), answer, stats)
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** java.net.HttpURLConnection, reading at most [MAX_RESPONSE_BYTES]. */
    class UrlTransport : Transport {
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): Response {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = timeoutMs
                for ((k, v) in headers) connection.setRequestProperty(k, v)
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.use { read(it) } ?: ""
                val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull()
                return Response(code, text, retryAfter)
            } finally {
                connection.disconnect()
            }
        }

        private fun read(input: InputStream): String {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_RESPONSE_BYTES) throw IOException("answer too large")
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val TIMEOUT_MS = 90_000
        const val THINKING_TIMEOUT_MS = 180_000
        const val RETRY_PAUSE_MS = 3_000L
        const val MAX_RETRY_WAIT_MS = 20_000L

        /** After a 429 without a usable Retry-After: leave the service alone this long. */
        const val RATE_LIMIT_PAUSE_MS = 10L * 60 * 1000

        /** After being unreachable twice: try again for the next song after this long. */
        const val UNREACHABLE_PAUSE_MS = 2L * 60 * 1000
        const val MAX_RESPONSE_BYTES = 1024 * 1024
    }
}
