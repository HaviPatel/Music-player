package com.havi.musiclink.core.art

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.system.ErrnoException
import android.system.Os
import com.havi.musiclink.core.CoreLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer

/**
 * Works out a cover's depth map on the phone (3D covers): Depth Anything V2 Small (int8 ONNX, from
 * the APK's assets, put there by tools/depth-covers/fetch_model.sh) on ONNX Runtime's CPU engine, 2
 * threads, about 0.3-1 s once per cover. The model is opened on first use and closed by [close]
 * (LiveCoverService does it a minute after Now Playing goes away), so it costs no memory otherwise.
 * A build without the model, or a phone where the engine won't load, gives null: covers drift flat.
 */
internal class DepthEstimator(private val context: Context, private val log: CoreLog) {
    private val lock = Mutex()
    private var session: OrtSession? = null

    @Volatile
    private var broken = false

    /** The model came with this build (a directory listing: the 27 MB file isn't opened). Not on the main thread. */
    val hasModel: Boolean by lazy {
        try {
            context.assets.list(ASSET.substringBeforeLast('/'))?.contains(ASSET.substringAfterLast('/')) == true
        } catch (e: IOException) {
            false
        }
    }

    /** [cover]'s depth map ([DepthMap.SIZE]² bytes, 255 = nearest), or null. */
    suspend fun estimate(cover: Bitmap): ByteArray? = lock.withLock {
        if (broken || !hasModel) return@withLock null
        withContext(Dispatchers.Default) {
            try {
                val pixels = pixelsOf(cover, DepthMap.INPUT) ?: return@withContext null
                val started = System.nanoTime()
                val s = session ?: open().also { session = it }
                val env = OrtEnvironment.getEnvironment()
                val shape = longArrayOf(1, 3, DepthMap.INPUT.toLong(), DepthMap.INPUT.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(DepthMap.input(pixels)), shape).use { input ->
                    s.run(mapOf(s.inputNames.first() to input)).use { result ->
                        val out = result[0] as OnnxTensor
                        val dims = out.info.shape
                        val h = dims[dims.size - 2].toInt()
                        val w = dims[dims.size - 1].toInt()
                        val raw = FloatArray(w * h).also { out.floatBuffer.get(it) }
                        val map = DepthMap.finish(raw, w, h)
                        log.d(TAG, "Depth map in ${(System.nanoTime() - started) / 1_000_000} ms")
                        map
                    }
                }
            } catch (e: OrtException) {
                log.w(TAG, "Depth model failed: ${e.message}")
                null
            } catch (e: LinkageError) {
                broken = true // (the engine can't load on this phone)
                log.w(TAG, "Depth engine unavailable: ${e.message}")
                null
            } catch (e: OutOfMemoryError) {
                closeLocked()
                log.w(TAG, "Not enough memory for the depth model")
                null
            } catch (e: IOException) {
                log.w(TAG, "Depth model unreadable: ${e.message}")
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // (an answer of an unexpected shape, a cover that can't be read: this cover stays flat)
                log.w(TAG, "Depth map failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }
    }

    /** Frees the model (it holds ~100 MB while open). */
    suspend fun close() = lock.withLock { closeLocked() }

    private fun closeLocked() {
        try {
            session?.close()
        } catch (e: OrtException) {
            // (closing anyway)
        }
        session = null
    }

    private fun open(): OrtSession {
        try {
            Os.setenv("ORT_DISABLE_TELEMETRY", "1", true) // (before the engine starts: no usage reports)
        } catch (e: ErrnoException) {
            // (the manifest already removes ONNX Runtime's telemetry hook)
        }
        val env = OrtEnvironment.getEnvironment()
        return OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(2)
            env.createSession(modelFile().path, options)
        }
    }

    /** The model as a file (the engine reads it natively, outside the Java heap); copied out of the APK once. */
    private fun modelFile(): File {
        val file = File(context.noBackupFilesDir, "depth/$MODEL_FILE")
        if (file.isFile && file.length() > 0) return file
        file.parentFile?.listFiles()?.forEach { if (it.name != MODEL_FILE) it.delete() } // (an older model)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".part")
        context.assets.open(ASSET).use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
        if (!tmp.renameTo(file)) throw IOException("couldn't save the depth model")
        return file
    }

    companion object {
        private const val TAG = "LiveCover"
        const val ASSET = "depth/depth_anything_v2_vits_int8.onnx"

        /** Named after the pinned model (fetch_model.sh): a new model gets a new file. */
        private const val MODEL_FILE = "depth-anything-v2-small-int8-01aa7a23.onnx"

        /** [cover] scaled to [side] x [side] ARGB pixels; the cover itself is never recycled. */
        fun pixelsOf(cover: Bitmap, side: Int): IntArray? {
            if (cover.isRecycled || cover.width <= 0 || cover.height <= 0) return null
            val src = if (cover.config == Bitmap.Config.HARDWARE) cover.copy(Bitmap.Config.ARGB_8888, false) ?: return null else cover
            val small = Bitmap.createScaledBitmap(src, side, side, true)
            val pixels = IntArray(side * side)
            small.getPixels(pixels, 0, side, 0, 0, side, side)
            if (small !== src && small !== cover) small.recycle()
            if (src !== cover) src.recycle()
            return pixels
        }
    }
}
