package com.havi.musiclink.core

import android.util.Log
import com.havi.musiclink.core.model.LogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/** In-app log (newest first, capped) mirrored to logcat. Thread-safe. */
internal class CoreLog(private val capacity: Int = 500) {
    private val nextId = AtomicLong(1)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun d(tag: String, message: String) = add(LogEntry.Level.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = add(LogEntry.Level.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = add(LogEntry.Level.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = add(LogEntry.Level.ERROR, tag, message, error)

    fun clear() {
        _entries.value = emptyList()
    }

    private fun add(level: LogEntry.Level, tag: String, message: String, error: Throwable?) {
        val logTag = "MusicLink.$tag"
        when (level) {
            LogEntry.Level.DEBUG -> Log.d(logTag, message, error)
            LogEntry.Level.INFO -> Log.i(logTag, message, error)
            LogEntry.Level.WARN -> Log.w(logTag, message, error)
            LogEntry.Level.ERROR -> Log.e(logTag, message, error)
        }
        val text = if (error == null) message else "$message: ${error.message ?: error.javaClass.simpleName}"
        val timestamp = System.currentTimeMillis()
        _entries.update { old ->
            // id taken inside the CAS loop so newest-first order always matches id order.
            val entry = LogEntry(timestamp, level, tag, text, id = nextId.getAndIncrement())
            ArrayList<LogEntry>(minOf(old.size + 1, capacity)).apply {
                add(entry)
                addAll(if (old.size >= capacity) old.subList(0, capacity - 1) else old)
            }
        }
    }
}
