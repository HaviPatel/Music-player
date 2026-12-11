package com.havi.musiclink.core.lyrics

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AiLyricsFailure
import com.havi.musiclink.core.model.AiLyricsStatus
import com.havi.musiclink.core.protocol.LyricLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * AI lyrics for LyricsService: asks [LyricsAiClient] about a song once and keeps the answer (memory +
 * disk, "lyrics-ai"), one request at a time, and leaves the service alone for a while after it
 * refused (rate limit, bad key) or was unreachable. [status] is what Settings shows.
 */
internal class LyricsAiService(
    context: Context,
    private val log: CoreLog,
    private val client: LyricsAiClient = LyricsAiClient(),
) {
    private val dir = File(context.applicationContext.filesDir, "lyrics-ai")
    private val memory = object : LinkedHashMap<String, LyricsBody>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsBody>?): Boolean = size > MEMORY_ENTRIES
    }
    private val oneAtATime = ReentrantLock(true)

    @Volatile
    private var pausedUntil = 0L

    private val _status = MutableStateFlow<AiLyricsStatus>(AiLyricsStatus.Idle)
    val status: StateFlow<AiLyricsStatus> = _status.asStateFlow()

    /** The saved answer for the song [key] (LyricsQuery.key), if any. Reads the disk: not on the main thread. */
    fun cached(key: String): LyricsBody? {
        synchronized(memory) { memory[key] }?.let { return it }
        val file = fileFor(key)
        if (!file.isFile) return null
        val body = try {
            LyricsCacheFile.decode(file.readLines(Charsets.UTF_8), System.currentTimeMillis(), 0)
        } catch (e: IOException) {
            null
        } ?: return null
        synchronized(memory) { memory[key] = body }
        return body
    }

    /**
     * The improved song (saved for next time), or null (paused, no longer wanted, or it failed:
     * [status] says why). Blocks for the request: call it on Dispatchers.IO. [stillWanted] is asked
     * again once it's this song's turn, and so is [reuse]: an answer for the same song kept
     * under another key (fetched ahead from the queue), which is saved under [key] instead of
     * asking again.
     */
    fun improve(
        key: String,
        original: LyricsBody,
        prepared: LyricsBody,
        title: String,
        artist: String,
        apiKey: String,
        free: Boolean,
        reuse: () -> LyricsBody? = { null },
        stillWanted: () -> Boolean,
    ): LyricsBody? = oneAtATime.withLock {
        if (!stillWanted()) return null
        cached(key)?.let { return it } // (answered while this one waited)
        reuse()?.takeIf { it.found }?.let {
            save(key, it)
            return it
        }
        if (System.currentTimeMillis() < pausedUntil) return null
        _status.value = AiLyricsStatus.Working(title)
        when (val outcome = client.improve(original, prepared, title, artist, apiKey, free)) {
            is LyricsAiClient.Outcome.Done -> {
                val s = outcome.stats
                log.i(
                    TAG,
                    "AI lyrics for “$title”: ${s.answered}/${s.asked} lines (${s.romanized} romanized) in " +
                        "${"%.1f".format(s.millis / 1000.0)} s, ${s.promptTokens}+${s.completionTokens} tokens, ${s.model}",
                )
                save(key, outcome.lyrics)
                _status.value = AiLyricsStatus.Done(title, s.millis / 1000.0, s.answered, s.romanized)
                outcome.lyrics
            }
            is LyricsAiClient.Outcome.Failed -> {
                fail(outcome, title)
                null
            }
        }
    }

    /** Keeps [body] (an answer fetched ahead for this song) as the saved answer for [key]. */
    fun adopt(key: String, body: LyricsBody) {
        if (body.found) save(key, body)
    }

    /** A one-line request to check the key and the model (Settings ▸ Test). Blocking. */
    fun test(apiKey: String, free: Boolean): Boolean = oneAtATime.withLock {
        pausedUntil = 0
        _status.value = AiLyricsStatus.Working(TEST_TITLE)
        val song = LyricsBody(synced = false, lines = listOf(LyricLine(LyricLine.UNSYNCED, "तेरे बिना जिया जाए ना")))
        when (val outcome = client.improve(song, LyricsBody.NONE, TEST_TITLE, "", apiKey, free)) {
            is LyricsAiClient.Outcome.Done -> {
                val s = outcome.stats
                log.i(TAG, "AI lyrics test: “${outcome.lyrics.lines.firstOrNull()?.text}” in ${s.millis} ms (${s.model})")
                _status.value = AiLyricsStatus.Done(outcome.lyrics.lines.firstOrNull()?.text.orEmpty(), s.millis / 1000.0, s.answered, s.romanized, test = true)
                true
            }
            is LyricsAiClient.Outcome.Failed -> {
                fail(outcome, TEST_TITLE)
                false
            }
        }
    }

    /** A new key or new settings: try again right away. */
    fun reset(status: AiLyricsStatus = AiLyricsStatus.Idle) {
        pausedUntil = 0
        _status.value = status
    }

    private fun fail(outcome: LyricsAiClient.Outcome.Failed, title: String) {
        val now = System.currentTimeMillis()
        pausedUntil = if (outcome.retryAfterMs == Long.MAX_VALUE) Long.MAX_VALUE else now + outcome.retryAfterMs
        val reason = when (outcome.kind) {
            LyricsAiClient.Failure.NO_KEY -> AiLyricsFailure.NO_KEY
            LyricsAiClient.Failure.BAD_KEY -> AiLyricsFailure.BAD_KEY
            LyricsAiClient.Failure.NO_CREDIT -> AiLyricsFailure.NO_CREDIT
            LyricsAiClient.Failure.RATE_LIMITED -> AiLyricsFailure.RATE_LIMITED
            LyricsAiClient.Failure.UNREACHABLE -> AiLyricsFailure.UNREACHABLE
            LyricsAiClient.Failure.BAD_ANSWER -> AiLyricsFailure.BAD_ANSWER
        }
        log.w(TAG, "AI lyrics for “$title” failed: ${outcome.kind}${outcome.message?.let { " ($it)" } ?: ""}")
        _status.value = AiLyricsStatus.Failed(reason, outcome.message)
    }

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest("v${LyricsAi.PROMPT_VERSION}\n$key".toByteArray(Charsets.UTF_8))
        return File(dir, digest.joinToString("") { "%02x".format(it) })
    }

    private fun save(key: String, body: LyricsBody) {
        synchronized(memory) { memory[key] = body }
        try {
            dir.mkdirs()
            fileFor(key).writeText(LyricsCacheFile.encode(body, System.currentTimeMillis()), Charsets.UTF_8)
            val files = dir.listFiles().orEmpty()
            if (files.size > DISK_ENTRIES) {
                files.sortedBy { it.lastModified() }.take(files.size - DISK_ENTRIES).forEach { it.delete() }
            }
        } catch (e: IOException) {
            log.w(TAG, "Couldn't save AI lyrics: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "LyricsAI"
        const val MEMORY_ENTRIES = 32
        const val DISK_ENTRIES = 500
        const val TEST_TITLE = "Test"
    }
}
