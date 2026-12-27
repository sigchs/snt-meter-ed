package ru.snt.meter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class Reading(
    val id: Long,
    val month: String,       // yyyy-MM
    val plot: Int,
    val tariff: Int,
    val t1: String?,
    val t2: String?,
    val sum: String?,
    val createdAt: Long,
    val photos: List<String> // имена файлов в filesDir/months/<month>/; кропы помечены "_crop."
)

object Repo {
    private const val PREFS = "snt_meter"
    private const val KEY_READINGS = "readings"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- тарифность ----------
    fun setTariff(c: Context, plot: Int, tariff: Int) {
        prefs(c).edit().putInt("tariff_$plot", tariff).apply()
    }

    fun tariffOf(c: Context, plot: Int): Int? {
        val v = prefs(c).getInt("tariff_$plot", 0)
        return if (v == 0) null else v
    }

    // ---------- показания ----------
    private fun readAll(c: Context): MutableList<Reading> {
        val raw = prefs(c).getString(KEY_READINGS, "[]") ?: "[]"
        val out = mutableListOf<Reading>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val photos = mutableListOf<String>()
                val pa = o.optJSONArray("photos")
                if (pa != null) for (j in 0 until pa.length()) photos.add(pa.getString(j))
                out.add(
                    Reading(
                        id = o.getLong("id"),
                        month = o.getString("month"),
                        plot = o.getInt("plot"),
                        tariff = o.getInt("tariff"),
                        t1 = if (o.isNull("t1")) null else o.getString("t1"),
                        t2 = if (o.isNull("t2")) null else o.getString("t2"),
                        sum = if (o.isNull("sum")) null else o.getString("sum"),
                        createdAt = o.getLong("createdAt"),
                        photos = photos
                    )
                )
            }
        }
        return out
    }

    private fun writeAll(c: Context, list: List<Reading>) {
        val arr = JSONArray()
        list.forEach { r ->
            val o = JSONObject()
            o.put("id", r.id)
            o.put("month", r.month)
            o.put("plot", r.plot)
            o.put("tariff", r.tariff)
            o.put("t1", r.t1 ?: JSONObject.NULL)
            o.put("t2", r.t2 ?: JSONObject.NULL)
            o.put("sum", r.sum ?: JSONObject.NULL)
            o.put("createdAt", r.createdAt)
            val pa = JSONArray()
            r.photos.forEach { pa.put(it) }
            o.put("photos", pa)
            arr.put(o)
        }
        prefs(c).edit().putString(KEY_READINGS, arr.toString()).apply()
    }

    /** Показания месяца, отсортированные по номеру участка по возрастанию. */
    fun readingsForMonth(c: Context, month: String): List<Reading> =
        readAll(c).filter { it.month == month }.sortedBy { it.plot }

    fun storedMonths(c: Context): List<String> = readAll(c).map { it.month }.distinct().sorted()

    /**
     * Добавляет запись месяца. photos — полные снимки шагов, crops — параллельный
     * список кропов (области показаний) или null: кроп сжимается до ~720px
     * и сохраняется рядом с именем "<id>_<i>_crop.jpg".
     */
    fun add(
        c: Context,
        plot: Int,
        tariff: Int,
        t1: String?,
        t2: String?,
        sum: String?,
        photos: List<File>,
        crops: List<android.graphics.Bitmap?> = emptyList()
    ): Reading {
        val month = Months.current()
        val id = System.currentTimeMillis()
        val dir = File(File(c.filesDir, "months"), month).apply { mkdirs() }
        val saved = mutableListOf<String>()
        photos.forEachIndexed { i, f ->
            val name = "${id}_$i.jpg"
            runCatching { f.copyTo(File(dir, name), overwrite = true) }
            saved.add(name)
            if (i < crops.size) crops[i]?.let { bmp ->
                saveCropBitmap(dir, id, i, bmp)?.let { cropName -> saved.add(cropName) }
            }
        }
        val r = Reading(id, month, plot, tariff, t1, t2, sum, id, saved)
        val all = readAll(c)
        // у участка одна запись на месяц: перезаписываем существующую
        all.removeAll { it.month == month && it.plot == plot }
        all.add(r)
        writeAll(c, all)
        return r
    }

    /** Уменьшенный JPEG кропа; имя содержит "_crop." — по нему журнал и Excel отличают кропы. */
    private fun saveCropBitmap(dir: File, id: Long, i: Int, bmp: android.graphics.Bitmap): String? =
        runCatching {
            // подрезка до зоны цифр: детектор запускается уже на обрезанном кадре и сжимает
            // кроп, если зона показаний занимает заметно меньше кадра (убирает поля и надписи)
            val tight = tightenToDigits(bmp)
            val maxSide = 720
            val k = maxSide.toFloat() / maxOf(tight.width, tight.height, 1)
            val scaled = if (k < 1f) android.graphics.Bitmap.createScaledBitmap(
                tight,
                (tight.width * k).roundToInt().coerceAtLeast(1),
                (tight.height * k).roundToInt().coerceAtLeast(1),
                true
            ) else tight
            val name = "${id}_${i}_crop.jpg"
            FileOutputStream(File(dir, name)).use { out ->
                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            }
            name
        }.getOrNull()

    /**
     * Подрезка кропа до зоны показаний. Автозона ищется на самом кропе; если найденная
     * зона заметно меньше кадра — кроп сжимается до неё с небольшими полями.
     * Защита от двух неверных срабатываний:
     *  - резерв детектора «верхние 2/3 кадра» игнорируется (он расширил бы обрезку вслепую);
     *  - зоны подозрительно малой площади не применяются.
     */
    private fun tightenToDigits(src: android.graphics.Bitmap): android.graphics.Bitmap =
        runCatching {
            val zone = kotlinx.coroutines.runBlocking { OcrEngine.detectZone(src) } ?: return src
            val w = src.width
            val h = src.height
            val fallbackBottom = (h * 0.66f).roundToInt()
            val isFallback = zone.left <= 0 && zone.top <= 0 &&
                zone.right >= w - 1 && zone.bottom >= fallbackBottom - 1
            if (isFallback) return src
            val area = zone.width().toFloat() * zone.height().toFloat()
            if (area >= w * h * 0.92f) return src            // почти весь кроп — подрезать нечего
            if (zone.width() < w * 0.35f) return src         // зона слишком узкая — недоверие
            if (zone.height() < h * 0.25f) return src        // зона слишком низкая — недоверие
            val mx = (zone.width() * 0.06f).roundToInt().coerceAtLeast(3)
            val my = (zone.height() * 0.12f).roundToInt().coerceAtLeast(3)
            val l = (zone.left - mx).coerceAtLeast(0)
            val t = (zone.top - my).coerceAtLeast(0)
            val r = (zone.right + mx).coerceAtMost(w)
            val b = (zone.bottom + my).coerceAtMost(h)
            if (r - l < 20 || b - t < 12) return src
            android.graphics.Bitmap.createBitmap(src, l, t, r - l, b - t)
        }.getOrDefault(src)

    fun update(c: Context, r: Reading) {
        val all = readAll(c)
        val idx = all.indexOfFirst { it.id == r.id }
        if (idx >= 0) {
            all[idx] = r
            writeAll(c, all)
        }
    }

    fun delete(c: Context, r: Reading) {
        val all = readAll(c)
        all.removeAll { it.id == r.id }
        writeAll(c, all)
        r.photos.forEach { name ->
            File(File(File(c.filesDir, "months"), r.month), name).delete()
        }
    }

    /** Удаляет всё старше текущего минус 2 месяцев (текущий + два предыдущих остаются). */
    fun cleanup(c: Context) {
        val oldest = Months.minus(2)
        val all = readAll(c)
        val stale = all.filter { it.month < oldest }
        if (stale.isEmpty()) return
        stale.forEach { r ->
            r.photos.forEach { name ->
                File(File(File(c.filesDir, "months"), r.month), name).delete()
            }
        }
        writeAll(c, all - stale.toSet())
    }
}
