package com.havi.musiclink.core.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's own AI keys: the OpenRouter "sk-or-..." or NVIDIA "nvapi-..." key for AI lyrics and
 * moving covers, and a Google AI Studio key ("AQ...", or "AIza..." on older ones) as the moving covers' backup. Kept apart from
 * the other settings in their own app-private file, which backups skip (res/xml/backup_rules.xml,
 * res/xml/data_extraction_rules.xml), locked with the phone's Keystore ([KeyLock]), never logged.
 * A key saved before the lock is locked the first time it's read.
 */
internal class AiKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _key = MutableStateFlow(read(KEY))
    private val _gemini = MutableStateFlow(read(GEMINI))

    /** The AI lyrics key, or "" without one. */
    val key: StateFlow<String> = _key.asStateFlow()

    /** The Google AI Studio key, or "" without one. */
    val gemini: StateFlow<String> = _gemini.asStateFlow()

    fun set(value: String?) {
        _key.value = write(KEY, value)
    }

    fun setGemini(value: String?) {
        _gemini.value = write(GEMINI, value)
    }

    private fun read(name: String): String {
        val stored = prefs.getString(name, null) ?: return ""
        if (!KeyLock.isLocked(stored)) {
            write(name, stored) // saved before the lock: lock it now
            return stored.trim()
        }
        // null: the Keystore lost its key (a restore to a new phone): the key has to be pasted again
        return KeyLock.unlock(stored).orEmpty()
    }

    private fun write(name: String, value: String?): String {
        val v = value?.trim().orEmpty()
        prefs.edit().apply {
            // Without a working Keystore the key is still kept, as before the lock.
            if (v.isEmpty()) remove(name) else putString(name, KeyLock.lock(v) ?: v)
        }.apply()
        return v
    }

    private companion object {
        /** shared_prefs/ai_lyrics.xml: the name the backup rules exclude. */
        const val FILE = "ai_lyrics"
        const val KEY = "key"
        const val GEMINI = "gemini"
    }
}
