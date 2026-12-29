package ru.snt.meter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

object OcrCnn {
    private const val IMG_H = 32
    private const val MAX_W = 192
    private const val ASSET_DIR = "ocr_cnn"

    @Volatile private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()
    private var inited = false

    @Synchronized
    fun init(context: Context) {
        if (inited) return
        try {
            val model = loadModel(context, "$ASSET_DIR/model.tflite")
            labels = context.assets.open("$ASSET_DIR/labels.txt").bufferedReader().readLines().filter { it.isNotBlank() }
            interpreter = Interpreter(model, Interpreter.Options().apply { setNumThreads(2) })
        } catch (e: Exception) { interpreter = null }
        inited = true
    }

    fun isReady(): Boolean = interpreter != null && labels.isNotEmpty()

    private fun loadModel(context: Context, asset: String): MappedByteBuffer {
        context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { ch ->
                return ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    fun recognize(crop: Bitmap): Pair<String, Float>? {
        val itp = interpreter ?: return null
        if (labels.isEmpty()) return null
        val w = crop.width; val h = crop.height
        val nw = ((w * IMG_H.toFloat() / h).toInt()).coerceAtLeast(1).coerceAtMost(MAX_W)
        val resized = Bitmap.createScaledBitmap(crop, nw, IMG_H, true)
        val buf = ByteBuffer.allocateDirect(1 * IMG_H * MAX_W * 4).order(ByteOrder.nativeOrder())
        val px = IntArray(nw * IMG_H); resized.getPixels(px, 0, nw, 0, 0, nw, IMG_H)
        for (y in 0 until IMG_H) for (x in 0 until MAX_W) {
            val v = if (x < nw) { val p = px[y * nw + x]; (Color.red(p)+Color.green(p)+Color.blue(p))/3f/255f } else 1f
            buf.putFloat((v - 0.5f) / 0.5f)
        }
        buf.rewind()
        val t = (MAX_W / 8).coerceAtLeast(1); val c = labels.size
        val out = Array(1) { Array(t) { FloatArray(c) } }
        itp.run(buf, out)
        val sb = StringBuilder(); var prev = -1; var confSum = 0f; var confN = 0
        for (ti in 0 until t) {
            val arr = out[0][ti]; var best = 0; var bestV = arr[0]
            for (j in 1 until arr.size) if (arr[j] > bestV) { bestV = arr[j]; best = j }
            val ch = labels.getOrNull(best) ?: ""
            if (best != c - 1 && best != prev) {
                if (ch != "_" && ch.isNotEmpty()) { sb.append(ch); confSum += bestV; confN++ }
            }
            prev = best
        }
        if (sb.isEmpty()) return null
        return sb.toString() to (if (confN == 0) 0f else confSum / confN)
    }
}
