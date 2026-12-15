package com.havi.musiclink.core.settings

import android.content.Context
import java.io.File

/**
 * Clears what features that were taken out left on the phone, so nothing of theirs stays behind.
 * Safe to run on every start: once it's gone there's nothing to do.
 *
 * Moving covers (Dec 2026): the saved AI answers (files/cover-motion), the daily counts
 * (shared_prefs/cover_motion.xml) and the Google AI Studio key in the AI key file.
 */
internal object RetiredData {
    fun clear(context: Context) {
        val app = context.applicationContext
        File(app.filesDir, "cover-motion").takeIf { it.exists() }?.deleteRecursively()
        app.deleteSharedPreferences("cover_motion")
        app.getSharedPreferences(AiKeyStore.FILE, Context.MODE_PRIVATE).let { prefs ->
            if (prefs.contains(GEMINI)) prefs.edit().remove(GEMINI).apply()
        }
    }

    private const val GEMINI = "gemini"
}
