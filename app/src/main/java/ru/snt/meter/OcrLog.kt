package ru.snt.meter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object OcrLog {
    private const val MAX_CROP_SIDE = 160

    fun append(
        c: Context,
        plot: Int,
        label: String,
        crop: android.graphics.Bitmap?,
        candidates: List<String>,
        scores: List<Double>,
        chosen: String?,
        origin: String?,
        displayType: String? = null,
        expected: String? = null,
        sibling: String? = null,
        blurScore: Float? = null,
        brightness: Float? = null,
        segDebug: String? = null
    ) {
        runCatching {
            val dir = File(c.filesDir, "ocr_dataset").apply { mkdirs() }
            val o = JSONObject()
            o.put("ts", System.currentTimeMillis())
            o.put("plot", plot)
            o.put("label", label)
            if (crop != null) {
                val k = MAX_CROP_SIDE.toFloat() / maxOf(crop.width, crop.height, 1)
                val small = if (k < 1f) android.graphics.Bitmap.createScaledBitmap(
                    crop, (crop.width * k).roundToInt().coerceAtLeast(1),
                    (crop.height * k).roundToInt().coerceAtLeast(1), true
                ) else crop
                val name = "c_" + System.currentTimeMillis() + ".jpg"
                FileOutputStream(File(dir, name)).use { out ->
                    small.compress(
