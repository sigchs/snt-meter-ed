package ru.snt.meter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Журнал распознавания (этап 0): кандидаты со score, кроп, финальный выбор
 * пользователя и его источник.
 * ПАТЧ H: добавлены необязательные поля displayType, expected, sibling,
 * blurScore, brightness. Старые поля и формат строки сохранены — парсер,
 * который их не знает, просто игнорирует новые ключи.
 */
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
        // ПАТЧ H: новые необязательные поля
        displayType: String? = null,
        expected: String? = null,
        sibling: String? = null,
        blurScore: Float? = null,
        brightness: Float? = null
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
                    small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
                }
                o.put("crop", name)
            }
            val ca = JSONArray()
            candidates.forEachIndexed { i, v ->
                ca.put(JSONObject().put("v", v).put("score", scores.getOrElse(i) { 0.0 }))
            }
            o.put("candidates", ca)
            if (chosen != null) {
                o.put("chosen", chosen)
                o.put("origin", origin ?: "?")
            }
            // ПАТЧ H: новые поля (пишутся, только если переданы)
            if (displayType != null) o.put("displayType", displayType)
            if (expected != null) o.put("expected", expected)
            if (sibling != null) o.put("sibling", sibling)
            if (blurScore != null) o.put("blurScore", blurScore.toDouble())
            if (brightness != null) o.put("brightness", brightness.toDouble())
            File(dir, "log.jsonl").appendText(o.toString() + "\n")
        }
    }

    fun export(c: Context): String? {
        val dir = File(c.filesDir, "ocr_dataset")
        val log = File(dir, "log.jsonl")
        if (!log.exists() || log.length() == 0L) return null
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val name = "snt_meter_ocr_" + stamp + ".zip"
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(
                        android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    )
                }
                val uri = c.contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return null
                c.contentResolver.openOutputStream(uri)?.use { out -> zipDir(dir, out) }
            } else {
                val downloads = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS
                )
                downloads.mkdirs()
                FileOutputStream(File(downloads, name)).use { out -> zipDir(dir, out) }
            }
            "Загрузки/" + name
        }.getOrNull()
    }

    private fun zipDir(dir: File, out: java.io.OutputStream) {
        java.util.zip.ZipOutputStream(out).use { z ->
            dir.listFiles { f -> f.isFile }
                ?.sortedBy { it.name }
                ?.forEach { f ->
                    z.putNextEntry(java.util.zip.ZipEntry(f.name))
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
        }
    }
}
