package com.havi.musiclink.core.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's own AI key (OpenRouter "sk-or-..." or NVIDIA "nvapi-...") for AI lyrics. Kept apart
 * from the other settings in its own app-private file, which backups skip
 * (res/xml/backup_rules.xml, res/xml/data_extraction_rules.xml), and never logged.
 */
internal class AiKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _key = MutableStateFlow(prefs.getString(KEY, null).orEmpty())

    /** The key, or "" without one. */
    val key: StateFlow<String> = _key.asStateFlow()

    fun set(value: String?) {
        val v = value?.trim().orEmpty()
        prefs.edit().apply { if (v.isEmpty()) remove(KEY) else putString(KEY, v) }.apply()
        _key.value = v
    }

    private companion object {
        /** shared_prefs/ai_lyrics.xml: the name the backup rules exclude. */
        const val FILE = "ai_lyrics"
        const val KEY = "key"
    }
}
