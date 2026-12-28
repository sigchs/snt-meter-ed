package ru.snt.meter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Автотюнер сегментного декодера: прогоняет ocr_dataset (crop + chosen),
 * перебирает параметры sevenSegmentReads, считает метрики, пишет tuner_report.json.
 * Запускается кнопкой «Автотюнинг» (см. OcrExport/TunerButton).
 */
object Tuner {

    data class Params(
        val deltaNormal: Int = 15,
        val deltaBright: Int = 25,
        val deltaDark: Int = 10,
        val otsuMax: Int = 160,
        val colDiv: Int = 4,        // colThr = ink / (w * colDiv), ограничено h/20
        val colMaxDiv: Int = 20,    // h / colMaxDiv
        val minWide: Int = 6,       // фильтр ширины для medW
        val isOn: Double = 0.15,
        val rule1W: Double = 0.45,  // cw < medW * rule1W
        val rule1H: Double = 2.5,   // ch/cw > rule1H
        val maxDist: Int = 3,
        val maxHDiv: Double = 0.99,
        val digitCellFrac: Double = 0.55
    )

    data class Result(
        val crop: String,
        val chosen: String?,
        val str: String?,
        val exact: Boolean,
        val runs: Int,
        val maxH: Int,
        val medW: Int,
        val thr: Int,
        val fail: String?
    )

    fun run(c: Context): String? {
        val dir = File(c.filesDir, "ocr_dataset")
        val log = File(dir, "log.jsonl")
        if (!log.exists()) return null
        val lines = log.readLines().filter { it.isNotBlank() }
        val cases = mutableListOf<Pair<String, String>>() // crop -> chosen
        lines.forEach { ln ->
            runCatching {
                val o = JSONObject(ln)
                val crop = o.optString("crop", "")
                val chosen = o.optString("chosen", "")
                if (crop.isNotEmpty() && chosen.isNotEmpty() && chosen != "null") {
                    cases.add(crop to chosen)
                }
            }
        }
        if (cases.isEmpty()) return null

        // Сетка параметров (компактная — чтобы уложиться в разумное время)
        val grid = mutableListOf<Params>()
        for (dn in listOf(10, 15, 20)) {
            for (db in listOf(20, 25)) {
                for (dd in listOf(5, 10)) {
                    for (om in listOf(140, 160, 180)) {
                        for (cd in listOf(4, 6, 8)) {
                            grid.add(Params(
                                deltaNormal = dn, deltaBright = db, deltaDark = dd,
                                otsuMax = om, colDiv = cd
                            ))
                        }
                    }
                }
            }
        }

        // Метрики по каждому набору
        data class Score(val p: Params, val exact: Int, val total: Int, val runsZero: Int, val maxHBad: Int, val medWBad: Int)
        val scores = mutableListOf<Score>()
        val bmpCache = HashMap<String, Bitmap?>()

        grid.forEach { p ->
            var exact = 0
            var runsZero = 0
            var maxHBad = 0
            var medWBad = 0
            cases.forEach { (cropName, chosen) ->
                val bmp = bmpCache.getOrPut(cropName) {
                    runCatching { BitmapFactory.decodeFile(File(dir, cropName).absolutePath) }.getOrNull()
                } ?: return@forEach
                val res = decode(bmp, p)
                val normChosen = chosen.takeWhile { it.isDigit() }.trimStart('0').ifEmpty { "0" }
                val normStr = res.str?.takeWhile { it.isDigit() }?.trimStart('0')?.ifEmpty { "0" }
                if (normStr == normChosen) exact++
                if (res.runs == 0) runsZero++
                if (res.fail == "maxH") maxHBad++
                if (res.medW <= 3) medWBad++
            }
            scores.add(Score(p, exact, cases.size, runsZero, maxHBad, medWBad))
        }

        // Лучший по exact (при равенстве — меньше runsZero/maxHBad/medWBad)
        val best = scores.sortedWith(
            compareByDescending<Score> { it.exact }
                .thenBy { it.runsZero }
                .thenBy { it.maxHBad }
                .thenBy { it.medWBad }
        ).firstOrNull() ?: return null

        // Отчёт
        val report = JSONObject()
        report.put("total", cases.size)
        report.put("best_params", JSONObject().apply {
            put("deltaNormal", best.p.deltaNormal)
            put("deltaBright", best.p.deltaBright)
            put("deltaDark", best.p.deltaDark)
            put("otsuMax", best.p.otsuMax)
            put("colDiv", best.p.colDiv)
            put("colMaxDiv", best.p.colMaxDiv)
            put("minWide", best.p.minWide)
            put("isOn", best.p.isOn)
            put("rule1W", best.p.rule1W)
            put("rule1H", best.p.rule1H)
            put("maxDist", best.p.maxDist)
            put("maxHDiv", best.p.maxHDiv)
            put("digitCellFrac", best.p.digitCellFrac)
        })
        report.put("best_exact", best.exact)
        report.put("best_runs_zero", best.runsZero)
        report.put("best_maxH_bad", best.maxHBad)
        report.put("best_medW_bad", best.medWBad)

        // Топ-5 наборов
        val top = JSONArray()
        scores.sortedWith(
            compareByDescending<Score> { it.exact }
                .thenBy { it.runsZero }
                .thenBy { it.maxHBad }
                .thenBy { it.medWBad }
        ).take(5).forEach { s ->
            top.put(JSONObject().apply {
                put("exact", s.exact)
                put("runs_zero", s.runsZero)
                put("maxH_bad", s.maxHBad)
                put("medW_bad", s.medWBad)
                put("params", JSONObject().apply {
                    put("deltaNormal", s.p.deltaNormal)
                    put("deltaBright", s.p.deltaBright)
                    put("deltaDark", s.p.deltaDark)
                    put("otsuMax", s.p.otsuMax)
                    put("colDiv", s.p.colDiv)
                })
            })
        }
        report.put("top", top)

        // По каждому кейсу — итог с лучшими параметрами
        val perCase = JSONArray()
        cases.forEach { (cropName, chosen) ->
            val bmp = bmpCache.getOrPut(cropName) {
                runCatching { BitmapFactory.decodeFile(File(dir, cropName).absolutePath) }.getOrNull()
            } ?: return@forEach
            val r = decode(bmp, best.p)
            perCase.put(JSONObject().apply {
                put("crop", cropName)
                put("chosen", chosen)
                put("str", r.str ?: "")
                put("exact", r.exact)
                put("runs", r.runs)
                put("maxH", r.maxH)
                put("medW", r.medW)
                put("thr", r.thr)
                put("fail", r.fail ?: "")
            })
        }
        report.put("per_case", perCase)

        val out = File(dir, "tuner_report.json")
        FileOutputStream(out).use { it.write(report.toString(2).toByteArray()) }
        return out.absolutePath
    }

    // ===== Копия sevenSegmentReads с параметрами =====

    private fun decode(src: Bitmap, p: Params): Result {
        // упрощённая копия — те же шаги, что в OcrEngine.sevenSegmentReads
        val dbg = StringBuilder()
        return try {
            val targetH = 150
            val bmp = if (src.height in 1 until targetH) {
                val k = targetH.toFloat() / src.height
                Bitmap.createScaledBitmap(src, (src.width * k).roundToInt().coerceAtLeast(src.width), targetH, true)
            } else src
            val w = bmp.width
            val h = bmp.height
            if (w < 40 || h < 30) return Result("", null, null, false, 0, 0, 0, 0, "size")
            val brightness = brightnessOf(bmp)
            val greenless = if (isWarm(bmp)) bmp else greenTrim(bmp)
            val norm = localNorm(greenless, 0.15f)
            val gray = toGrayscale(norm)
            val hist = histogram(gray)
            val otsu = otsuThreshold(hist).coerceAtMost(p.otsuMax)
            val delta = when {
                brightness > 160f -> p.deltaBright
                brightness < 60f -> p.deltaDark
                else -> p.deltaNormal
            }
            val thr = (otsu - delta).coerceIn(30, 160)
            val px = IntArray(w * h)
            gray.getPixels(px, 0, w, 0, 0, w, h)
            val ink = BooleanArray(w * h)
            var inkCount = 0
            for (i in px.indices) { ink[i] = Color.red(px[i]) <= thr; if (ink[i]) inkCount++ }
            if (inkCount * 2 > w * h) { for (i in ink.indices) ink[i] = !ink[i]; inkCount = w * h - inkCount }
            if (inkCount < 25) return Result("", null, null, false, 0, 0, 0, thr, "ink")
            val colInk = IntArray(w)
            for (x in 0 until w) for (y in 0 until h) if (ink[y * w + x]) colInk[x]++
            val colThr = max(1, min(inkCount / (w * p.colDiv), h / p.colMaxDiv))
            val runs = mutableListOf<Pair<Int, Int>>()
            var start = -1; var gap = 0
            for (x in 0 until w) {
                if (colInk[x] >= colThr) { if (start < 0) start = x; gap = 0 }
                else if (start >= 0) { gap++; if (gap > 2) { runs.add(start to (x - gap)); start = -1; gap = 0 } }
            }
            if (start >= 0) runs.add(start to (w - 1))
            if (runs.isEmpty()) return Result("", null, null, false, 0, 0, 0, thr, "runs")
            val cells = runs.mapNotNull { (x0, x1) ->
                var y0 = h; var y1 = -1
                for (x in x0..x1) for (y in 0 until h) if (ink[y * w + x]) { if (y < y0) y0 = y; if (y > y1) y1 = y }
                if (y1 > y0) Triple(x0, x1, y0 to y1) else null
            }
            if (cells.isEmpty()) return Result("", null, null, false, runs.size, 0, 0, thr, "cells")
            val widthFiltered = cells.filter { (it.second - it.first) < w * 0.4 }
            val maxH = (widthFiltered.ifEmpty { cells }).maxOf { it.third.second - it.third.first }
            if (maxH > h * p.maxHDiv) return Result("", null, null, false, runs.size, maxH, 0, thr, "maxH")
            val digitCells = cells.filter { (it.third.second - it.third.first) >= maxH * p.digitCellFrac }
            if (digitCells.isEmpty()) return Result("", null, null, false, runs.size, maxH, 0, thr, "digitCells")
            val wide = digitCells.filter { (it.second - it.first) >= p.minWide }
            val widths = (wide.ifEmpty { digitCells }).map { it.second - it.first }.sorted()
            val medW = widths[widths.size / 2].coerceAtLeast(3)
            val sb = StringBuilder()
            var fail: String? = null
            val maxBottom = digitCells.maxOf { it.third.second }
            digitCells.sortedBy { it.first }.forEach { (x0, x1, y) ->
                val ch = y.second - y.first
                if (ch < maxH * 0.5 && y.second >= maxBottom - maxH * 0.2) {
                    if (sb.isNotEmpty() && sb[sb.length - 1] != '.') sb.append('.')
                    return@forEach
                }
                if (ch < maxH * 0.55) return@forEach
                val cw = x1 - x0
                if ((cw < medW * p.rule1W || ch.toFloat() / cw.coerceAtLeast(1) > p.rule1H) && cw >= 3) {
                    sb.append('1'); return@forEach
                }
                val mask = maskOf(ink, w, h, x0, x1, y.first, y.second, p.isOn)
                if (OcrEngine.SEG_MASKS.containsKey(mask)) {
                    sb.append(OcrEngine.SEG_MASKS[mask]!!)
                } else {
                    val near = OcrEngine.nearestMask(mask)
                    val md = if (cw < medW * 0.6) p.maxDist else 2
                    if (near == null || near.second > md) { fail = "mask"; return@forEach }
                    sb.append(near.first)
                }
            }
            Result("", null, sb.toString(), false, runs.size, maxH, medW, thr, fail)
        } catch (e: Exception) {
            Result("", null, null, false, 0, 0, 0, 0, "exception")
        }
    }

    private fun maskOf(ink: BooleanArray, w: Int, h: Int, x0: Int, x1: Int, y0: Int, y1: Int, isOn: Double): String {
        fun frac(xa: Double, xb: Double, ya: Double, yb: Double): Double {
            val l = Math.round(x0 + (x1 - x0) * xa).toInt()
            val r2 = Math.round(x0 + (x1 - x0) * xb).toInt()
            val t = Math.round(y0 + (y1 - y0) * ya).toInt()
            val b = Math.round(y0 + (y1 - y0) * yb).toInt()
            var cnt = 0; var tot = 0
            for (y in t..b) { if (y < 0 || y >= h) continue
                for (x in l..r2) { if (x < 0 || x >= w) continue; tot++; if (ink[y * w + x]) cnt++ } }
            return if (tot == 0) 0.0 else cnt.toDouble() / tot
        }
        fun on(xa: Double, xb: Double, ya: Double, yb: Double) = frac(xa, xb, ya, yb) >= isOn
        return buildString {
            append(if (on(0.28, 0.72, 0.02, 0.26)) '1' else '0')
            append(if (on(0.66, 0.98, 0.10, 0.48)) '1' else '0')
            append(if (on(0.66, 0.98, 0.52, 0.90)) '1' else '0')
            append(if (on(0.28, 0.72, 0.74, 0.98)) '1' else '0')
            append(if (on(0.02, 0.34, 0.52, 0.90)) '1' else '0')
            append(if (on(0.02, 0.34, 0.10, 0.48)) '1' else '0')
            append(if (on(0.28, 0.72, 0.40, 0.60)) '1' else '0')
        }
    }

    // ===== Вспомогательные копии (из OcrEngine) =====
    private fun isWarm(src: Bitmap): Boolean = runCatching {
        val px = IntArray(src.width * src.height); src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        var r = 0L; var g = 0L; var n = 0
        for (i in 0 until px.size step max(1, px.size / 500)) { r += Color.red(px[i]); g += Color.green(px[i]); n++ }
        n > 0 && (r - g) / n > 20
    }.getOrDefault(false)

    private fun greenTrim(src: Bitmap): Bitmap = runCatching {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(src.width * src.height); src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        for (i in px.indices) { val p = px[i]; val v = ((Color.red(p) - Color.green(p)) * 3 + 255).coerceIn(0, 255); px[i] = Color.rgb(v, v, v) }
        out.setPixels(px, 0, src.width, 0, 0, src.width, src.height); out
    }.getOrDefault(src)

    private fun localNorm(src: Bitmap, r: Float): Bitmap = runCatching {
        val w = src.width; val h = src.height
        val k = r.coerceIn(0.02f, 0.5f); val sw = (w * k).roundToInt().coerceAtLeast(2); val sh = (h * k).roundToInt().coerceAtLeast(2)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true); val blur = Bitmap.createScaledBitmap(small, w, h, true)
        val bp = IntArray(w * h); blur.getPixels(bp, 0, w, 0, 0, w, h)
        val sp = IntArray(w * h); src.getPixels(sp, 0, w, 0, 0, w, h)
        for (i in sp.indices) { val p = sp[i]; val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3; val b = (Color.red(bp[i]) + Color.green(bp[i]) + Color.blue(bp[i])) / 3; val n = if (b < 8) 255 else (v * 255 / b).coerceIn(0, 255); sp[i] = Color.rgb(n, n, n) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); out.setPixels(sp, 0, w, 0, 0, w, h); out
    }.getOrDefault(src)

    private fun toGrayscale(src: Bitmap): Bitmap = runCatching {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(src.width * src.height); src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        val hist = IntArray(256); var sum = 0L
        for (p in px) { val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3; hist[v]++; sum += v }
        val mean = if (px.isEmpty()) 0 else (sum / px.size).toInt()
        val clipPct = if (mean < 90 || mean > 170) 1 else 2
        val clip = (px.size * clipPct) / 100
        var mn = 0; var acc = 0; while (mn < 255 && acc < clip) { acc += hist[mn]; mn++ }
        var mx = 255; acc = 0; while (mx > 0 && acc < clip) { acc += hist[mx]; mx-- }
        if (mx <= mn + 4) { mn = 0; mx = 255 }
        val range = max(1, mx - mn)
        for (i in px.indices) { val p = px[i]; var v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3; v = ((v - mn) * 255 / range).coerceIn(0, 255); px[i] = Color.rgb(v, v, v) }
        out.setPixels(px, 0, src.width, 0, 0, src.width, src.height); out
    }.getOrDefault(src)

    private fun histogram(src: Bitmap): IntArray {
        val hist = IntArray(256); val px = IntArray(src.width * src.height); src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        for (p in px) hist[(Color.red(p) + Color.green(p) + Color.blue(p)) / 3]++; return hist
    }

    private fun otsuThreshold(hist: IntArray): Int {
        val total = hist.sum(); var sum = 0.0; for (i in 0..255) sum += i * hist[i]
        var sumB = 0.0; var wB = 0; var best = 0.0; var thr = 127
        for (t in 0..255) { wB += hist[t]; if (wB == 0) continue; val wF = total - wB; if (wF == 0) break; sumB += t.toDouble() * hist[t]; val mB = sumB / wB; val mF = (sum - sumB) / wF; val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF); if (between > best) { best = between; thr = t } }
        return thr
    }

    private fun brightnessOf(crop: Bitmap): Float = runCatching {
        val px = IntArray(crop.width * crop.height); crop.getPixels(px, 0, crop.width, 0, 0, crop.width, crop.height)
        var s = 0L; for (p in px) s += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
        if (px.isEmpty()) 0f else s.toFloat() / px.size
    }.getOrDefault(0f)
}
