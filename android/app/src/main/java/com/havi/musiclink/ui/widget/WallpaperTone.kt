package com.havi.musiclink.ui.widget

import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Is the home-screen wallpaper light? Then the widgets switch to dark text and glyphs, like
 * Apple's. Read from `WallpaperManager.getWallpaperColors` (Android 8.1+, no permission needed),
 * cached until the wallpaper's colours change. Android 8.0 always gets white content.
 */
internal class WallpaperTone(private val context: Context) {

    @Volatile
    private var cached: Boolean? = null

    @Volatile
    private var listening = false

    /** True when the wallpaper wants dark content. Reading may be slow: call off the main thread. */
    fun isLight(): Boolean = cached ?: read().also { cached = it }

    /** Calls [onChange] (on the main thread) whenever the system wallpaper's colours change. */
    fun listen(onChange: () -> Unit) {
        if (listening || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        listening = true
        try {
            WallpaperManager.getInstance(context).addOnColorsChangedListener(
                { _, which ->
                    if (which and WallpaperManager.FLAG_SYSTEM != 0) {
                        cached = null
                        onChange()
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Can't follow wallpaper colours", e)
        }
    }

    private fun read(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return false
        return try {
            val colors = WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?: return false
            val hints = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) colors.colorHints else null
            WidgetMath.prefersDarkContent(hints, colors.primaryColor.luminance())
        } catch (e: RuntimeException) {
            // Some OEM builds throw (SecurityException, missing service): keep white content.
            Log.w(TAG, "Can't read wallpaper colours", e)
            false
        }
    }

    private companion object {
        const val TAG = "MusicLinkWidget"
    }
}
