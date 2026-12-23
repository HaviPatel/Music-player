package com.havi.musiclink.core.art

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.LiveCoverState
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackTempo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 3D covers on the phone's Now Playing screen (Android 13+; the display is not involved). For the
 * current cover it finds a saved depth map (cacheDir/depth_maps, 50 MB, [DepthMapCache]) or, while
 * the cover is on screen ([visible]), works one out with [DepthEstimator] once; [state] carries it
 * with the song's tempo (TempoService) for the shader (ui/screens/nowplaying/LiveCover.kt).
 *
 * Memory: only the current cover's map is held (256x256, 256 KB); the model is opened only to work
 * a map out and closed a minute after Now Playing goes away. Nothing runs in the background.
 */
internal class LiveCoverService(
    context: Context,
    scope: CoroutineScope,
    private val log: CoreLog,
    nowPlaying: StateFlow<NowPlaying?>,
    settings: StateFlow<AppSettings>,
    /** The Now Playing artwork is on screen and the app in front (set by the UI). */
    private val visible: StateFlow<Boolean>,
    tempo: StateFlow<TrackTempo?>,
) {
    private val estimator = DepthEstimator(context, log)
    private val cache = DepthMapCache(File(context.cacheDir, "depth_maps"))

    /** (artwork, its depth map) for the current cover, once known. */
    private val depth = MutableStateFlow<Pair<Bitmap, Bitmap>?>(null)

    val state: StateFlow<LiveCoverState>

    init {
        val on = settings.map { it.liveCovers && SUPPORTED }.distinctUntilChanged()
        val artwork = nowPlaying.map { it?.artwork }.distinctUntilChanged { a, b -> a === b }
        scope.launch {
            combine(artwork, visible, on, ::Triple).collectLatest { (art, shown, enabled) ->
                if (!enabled || art == null) {
                    depth.value = null
                    return@collectLatest
                }
                if (depth.value?.first === art) return@collectLatest
                depth.value = null // (the last cover's map goes now: one at a time)
                val map = withContext(Dispatchers.IO) { mapFor(art, shown) } ?: return@collectLatest
                depth.value = art to bitmapOf(map)
            }
        }
        // The model holds ~100 MB while open: closed a minute after Now Playing goes away.
        scope.launch {
            visible.collectLatest { shown ->
                if (!shown) {
                    delay(CLOSE_AFTER_MS)
                    estimator.close()
                }
            }
        }
        state = combine(on, depth, tempo, nowPlaying) { enabled, d, t, np ->
            val trackId = np?.let { TrackIds.of(it.title, it.artist, it.album) }
            LiveCoverState(
                enabled = enabled,
                artwork = d?.first,
                depth = d?.second,
                bpm = t?.takeIf { it.trackId == trackId }?.bpm ?: 0.0,
            )
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, LiveCoverState(enabled = SUPPORTED && settings.value.liveCovers))
    }

    private var warnedNoModel = false

    /**
     * [art]'s saved map, or (while it's on screen) a new one, saved for next time; null if neither.
     * Working one out finishes and is saved even when Now Playing goes away meanwhile (it's ~0.5 s
     * of work that would otherwise be thrown away and redone).
     */
    private suspend fun mapFor(art: Bitmap, shown: Boolean): ByteArray? = try {
        val key = DepthEstimator.pixelsOf(art, DepthMap.KEY_SIDE)?.let(DepthMap::key)
        when {
            key == null -> null
            else -> cache.read(key) ?: if (!shown) {
                null
            } else if (!estimator.hasModel) {
                if (!warnedNoModel) log.w(TAG, "3D covers: no depth model in this build, covers drift flat")
                warnedNoModel = true
                null
            } else {
                withContext(NonCancellable) { estimator.estimate(art)?.also { cache.write(key, it) } }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        log.w(TAG, "3D cover: ${e.javaClass.simpleName}: ${e.message}") // (this cover stays flat)
        null
    }

    private fun bitmapOf(map: ByteArray): Bitmap {
        val pixels = IntArray(map.size) {
            val v = map[it].toInt() and 0xFF
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(pixels, DepthMap.SIZE, DepthMap.SIZE, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val TAG = "LiveCover"
        private const val CLOSE_AFTER_MS = 60_000L

        /** The shader (android.graphics.RuntimeShader) needs Android 13. */
        val SUPPORTED: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}
