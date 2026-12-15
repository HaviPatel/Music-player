// tools/depth-covers: the app's DepthMap code + the real model (ONNX Runtime for the JVM, the same
// Java API as onnxruntime-android) on test covers. Writes <name>-depth.png next to each cover and
// prints how long the model took.

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.havi.musiclink.core.art.DepthMap
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.FloatBuffer
import javax.imageio.ImageIO

fun scaled(src: BufferedImage, side: Int): IntArray {
    val out = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(src, 0, 0, side, side, null)
    g.dispose()
    return out.getRGB(0, 0, side, side, null, 0, side)
}

fun main(args: Array<String>) {
    val model = File(args[0])
    val env = OrtEnvironment.getEnvironment()
    val options = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(2) // (the app uses 2 threads too)
    }
    val t0 = System.nanoTime()
    env.createSession(model.readBytes(), options).use { session ->
        println("model loaded in ${(System.nanoTime() - t0) / 1_000_000} ms; input ${session.inputNames}, output ${session.outputNames}")
        for (path in args.drop(1)) {
            val cover = ImageIO.read(File(path))
            val pixels = scaled(cover, DepthMap.INPUT)
            val key = DepthMap.key(scaled(cover, DepthMap.KEY_SIDE))
            val data = DepthMap.input(pixels)
            val shape = longArrayOf(1, 3, DepthMap.INPUT.toLong(), DepthMap.INPUT.toLong())
            repeat(2) { run -> // (the first run warms up)
                val start = System.nanoTime()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { tensor ->
                    session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                        val out = result[0] as OnnxTensor
                        val dims = out.info.shape
                        val h = dims[dims.size - 2].toInt()
                        val w = dims[dims.size - 1].toInt()
                        val raw = FloatArray(w * h).also { out.floatBuffer.get(it) }
                        val modelMs = (System.nanoTime() - start) / 1_000_000
                        val map = DepthMap.finish(raw, w, h)
                        val totalMs = (System.nanoTime() - start) / 1_000_000
                        if (run == 1) {
                            val img = BufferedImage(DepthMap.SIZE, DepthMap.SIZE, BufferedImage.TYPE_BYTE_GRAY)
                            img.raster.setDataElements(0, 0, DepthMap.SIZE, DepthMap.SIZE, map)
                            val outFile = File(path.removeSuffix(".png") + "-depth.png")
                            ImageIO.write(img, "png", outFile)
                            println("${File(path).name}: key $key, output ${w}x$h, model $modelMs ms, total $totalMs ms -> ${outFile.name}")
                        }
                    }
                }
            }
        }
    }
}
