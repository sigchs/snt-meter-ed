package ru.snt.meter

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object OcrEngine {

    data class OcrOutput(
        val best: String?,
        val candidates: List<String>,
        val scores: List<Double>
    )

    @Volatile
    var lastSegDebug: String? = null

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val charMap = mapOf(
        'O' to "0", 'o' to "0", 'О' to "0", 'о' to "0", 'D' to "0", 'Q' to "0",
        'I' to "1", 'l' to "1", 'i' to "1", 'L' to "1", 'Ь' to "1", 'Г' to "1",
        'Z' to "2", 'z' to "2",
        'З' to "3", 'з' to "3", 'E' to "3",
        'Ч' to "4", 'ч' to "4", 'A' to "4", 'У' to "4",
        'S' to "5", 's' to "5", '$' to "5",
        'G' to "6", 'б' to "6", 'b' to "6",
        'T' to "7", '?' to "7",
        'B' to "8", '&' to "8", 'В' to "8",
        'g' to "9", 'q' to "9", 'Р' to "9"
    )

    private fun digitsOf(s: String): String {
        val sb = StringBuilder()
        s.uppercase().forEach { ch ->
            when {
                ch.isDigit() -> sb.append(ch)
                charMap.containsKey(ch) -> sb.append(charMap[ch])
            }
        }
        return sb.toString()
    }

    const val MAX_READING = 999999L

    private fun isValidReading(s: String): Boolean {
        if (s.isEmpty() || s.length > 6 || s.any { !it.isDigit() }) return false
        val v = s.toLongOrNull() ?: return false
        return v in 1..MAX_READING
    }

    private fun validNumbers(line: String): List<String> {
        val out = LinkedHashSet<String>()
        val fraction = Regex("(\\d{1,6})\\s*[,.;:]\\s*\\d{1,3}(?!\\d)")
        fraction.findAll(line).forEach { m ->
            val ip = m.groupValues[1]
            if (isValidReading(ip)) out.add(ip)
        }
        val glued = Regex("\\d{2,5}\\s+(\\d{1,2})\\s*[,.;:]\\s*(\\d{1,3})(?!\\d)")
        glued.findAll(line).forEach { m ->
            val g = m.groupValues[1] + m.groupValues[2]
            if (g.length in 4..6 && isValidReading(g)) out.add(g)
        }
        val work = line.replace(Regex("\\d{1,6}\\s*[,.;:]\\s*\\d{1,3}(?!\\d)"), " ")
        val tokens = Regex("\\d+").findAll(work).map { it.value to it.range }.toList()
        tokens.forEachIndexed { i, (v, rg) ->
            val d = digitsOf(v)
            if (!isValidReading(d)) return@forEachIndexed
            if (d.length <= 3) {
                val afterLong = tokens.any { j ->
                    j.second.last < rg.first && rg.first - j.second.last <= 2 &&
                        digitsOf(j.first).length >= 4
                }
                if (afterLong) return@forEachIndexed
            }
            out.add(d)
        }
        val joined = digitsOf(work)
        if (isValidReading(joined)) out.add(joined)
        return out.map { it.trimStart('0') }.filter { it.isNotEmpty() }.distinct()
    }

    private class OcrLine(
        val text: String,
        val lFrac: Float, val tFrac: Float, val rFrac: Float, val bFrac: Float
    ) {
        val cyFrac: Float get() = (tFrac + bFrac) / 2f
        val hFrac: Float get() = bFrac - tFrac
    }

    private suspend fun recognizeLines(bmp: Bitmap): List<OcrLine> {
        val image = InputImage.fromBitmap(bmp, 0)
        return withContext(Dispatchers.IO) {
            try {
                val res = recognizer.process(image).await()
                res.textBlocks.flatMap { it.lines }.mapNotNull { ln ->
                    val t = ln.text
                    if (t.isBlank()) return@mapNotNull null
                    val bb = ln.boundingBox
                    if (bb == null) OcrLine(t, 0f, 0.45f, 1f, 0.55f)
                    else OcrLine(
                        t,
                        bb.left.toFloat() / bmp.width,
                        bb.top.toFloat() / bmp.height,
                        bb.right.toFloat() / bmp.width,
                        bb.bottom.toFloat() / bmp.height
                    )
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    /** ПАТЧ 11: не применять greenBgTrim, если фон тёплый (Меркурий 231 AT-01). */
    private fun isWarmBackground(src: Bitmap): Boolean {
        return try {
            val w = src.width; val h = src.height
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            var r = 0L; var g = 0L; var n = 0
            for (i in 0 until px.size step max(1, px.size / 500)) {
                val p = px[i]
                r += Color.red(p); g += Color.green(p); n++
            }
            if (n == 0) return false
            (r - g) / n > 20
        } catch (e: Exception) { false }
    }

    private fun greenBgTrim(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            val r = Color.red(p)
            val g = Color.green(p)
            val v = ((r - g) * 3 + 255).coerceIn(0, 255)
            px[i] = Color.rgb(v, v, v)
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun redTrim(src: Bitmap): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 30 || h < 20) return null
        return try {
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            val colCounts = IntArray(w)
            var redCount = 0
            for (y in 0 until h) {
                val rowOff = y * w
                for (x in 0 until w) {
                    val p = px[rowOff + x]
                    val r = Color.red(p)
                    if (r > 120 && r - Color.green(p) > 50 && r - Color.blue(p) > 50) {
                        redCount++
                        colCounts[x]++
                    }
                }
            }
            if (redCount.toDouble() / (w * h) < 0.015) return null
            val colThr = max(1, h / 40)
            var firstRed = -1
            for (x in 0 until w) {
                if (colCounts[x] >= colThr) { firstRed = x; break }
            }
            if (firstRed <= 0) return null
            if (firstRed < w * 0.65) return null
            val cut = (firstRed - w * 0.02).roundToInt().coerceAtLeast(w / 4)
            if (cut >= w - 4) return null
            Bitmap.createBitmap(src, 0, 0, cut, h)
        } catch (e: Exception) {
            null
        }
    }

    private fun localNorm(src: Bitmap, radiusFrac: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 24 || h < 16) return src
        return try {
            val k = radiusFrac.coerceIn(0.02f, 0.5f)
            val sw = (w * k).roundToInt().coerceAtLeast(2)
            val sh = (h * k).roundToInt().coerceAtLeast(2)
            val small = Bitmap.createScaledBitmap(src, sw, sh, true)
            val blur = Bitmap.createScaledBitmap(small, w, h, true)
            val bp = IntArray(w * h)
            blur.getPixels(bp, 0, w, 0, 0, w, h)
            val sp = IntArray(w * h)
            src.getPixels(sp, 0, w, 0, 0, w, h)
            for (i in sp.indices) {
                val p = sp[i]
                val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
                val b = (Color.red(bp[i]) + Color.green(bp[i]) + Color.blue(bp[i])) / 3
                val n = if (b < 8) 255 else (v * 255 / b).coerceIn(0, 255)
                sp[i] = Color.rgb(n, n, n)
            }
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.setPixels(sp, 0, w, 0, 0, w, h)
            out
        } catch (e: Exception) {
            src
        }
    }

    private fun passes(src: Bitmap): List<Bitmap> {
        val out = mutableListOf(src)
        val scaled = scaleUp(src)
        out.add(toGrayscale(scaled, invert = false))
        out.add(toGrayscale(scaled, invert = true))
        out.add(toBinary(scaled))
        out.add(toBinaryInverted(scaled))
        val coarse = localNorm(scaled, 0.25f)
        val fine = localNorm(scaled, 0.08f)
        out.add(toGrayscale(coarse, invert = false))
        out.add(toGrayscale(fine, invert = false))
        out.add(toGrayscale(fine, invert = true))
        out.add(toBinary(fine))
        out.add(toBinaryInverted(fine))
        redTrim(src)?.let { trimmed ->
            if (trimmed.width < src.width) {
                val ts = scaleUp(trimmed)
                out.add(toGrayscale(ts, invert = false))
                out.add(toGrayscale(ts, invert = true))
                out.add(toBinary(ts))
                out.add(toBinaryInverted(ts))
            }
        }
        return out
    }

    fun glareRatio(src: Bitmap): Float {
        val w = src.width
        val h = src.height
        if (w < 40 || h < 40) return 0f
        val cw = w / 2
        val ch = h / 2
        val x0 = w / 4
        val y0 = h / 4
        val px = IntArray(cw * ch)
        src.getPixels(px, 0, cw, x0, y0, cw, ch)
        var white = 0
        for (p in px) {
            val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            if (v >= 250) white++
        }
        return white.toFloat() / px.size
    }

    fun glareHint(src: Bitmap): String? =
        if (glareRatio(src) > 0.25f)
            "Сильный блик на стекле — снимите чуть сбоку, чтобы цифры читались"
        else null

    private fun scaleUp(src: Bitmap): Bitmap {
        val target = 320
        if (src.height >= target) return src
        val k = target.toFloat() / src.height
        return Bitmap.createScaledBitmap(
            src,
            (src.width * k).roundToInt().coerceAtLeast(src.width),
            target, true
        )
    }

    /** ПАТЧ 2: адаптивный клип + гамма при пересвете. */
    private fun toGrayscale(src: Bitmap, invert: Boolean): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        val hist = IntArray(256)
        var sum = 0L
        for (p in pixels) {
            val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            hist[v]++
            sum += v
        }
        val mean = if (pixels.isEmpty()) 0 else (sum / pixels.size).toInt()
        val clipPct = if (mean < 90 || mean > 170) 1 else 2
        val clip = (pixels.size * clipPct) / 100
        var mn = 0
        var acc = 0
        while (mn < 255 && acc < clip) { acc += hist[mn]; mn++ }
        var mx = 255
        acc = 0
        while (mx > 0 && acc < clip) { acc += hist[mx]; mx-- }
        if (mx <= mn + 4) { mn = 0; mx = 255 }
        val range = max(1, mx - mn)
        for (i in pixels.indices) {
            val p = pixels[i]
            var v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            v = ((v - mn) * 255 / range).coerceIn(0, 255)
            if (mean > 160) {
                v = (255.0 * Math.pow(v / 255.0, 0.7)).roundToInt().coerceIn(0, 255)
            }
            if (invert) v = 255 - v
            pixels[i] = Color.rgb(v, v, v)
        }
        out.setPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    private fun histogramOf(src: Bitmap): IntArray {
        val hist = IntArray(256)
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        for (p in px) {
            val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            hist[v]++
        }
        return hist
    }

    private fun otsuThreshold(hist: IntArray): Int {
        val total = hist.sum()
        var sum = 0.0
        for (i in 0..255) sum += i * hist[i]
        var sumB = 0.0
        var wB = 0
        var best = 0.0
        var thr = 127
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (between > best) { best = between; thr = t }
        }
        return thr
    }

    /** ПАТЧ 1: Otsu − 15, с поправкой на пересвет/тёмный. */
    private fun segmentThreshold(hist: IntArray, brightness: Float): Int {
        val total = hist.sum()
        if (total == 0) return 127
        val otsu = otsuThreshold(hist)
        val delta = when {
            brightness > 160f -> 25
            brightness < 60f -> 10
            else -> 15
        }
        return (otsu - delta).coerceIn(30, 200)
    }

    private fun toBinary(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        val hist = histogramOf(src)
        val thr = otsuThreshold(hist)
        val total = pixels.size
        var mean = 0L
        for (p in pixels) mean += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
        val dark = mean / max(1, total) < 110
        for (i in pixels.indices) {
            val p = pixels[i]
            val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            var b = if (v > thr) 255 else 0
            if (dark) b = 255 - b
            pixels[i] = Color.rgb(b, b, b)
        }
        out.setPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    private fun toBinaryInverted(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        val hist = histogramOf(src)
        val thr = otsuThreshold(hist)
        for (i in pixels.indices) {
            val p = pixels[i]
            val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            val b = if (v > thr) 0 else 255
            pixels[i] = Color.rgb(b, b, b)
        }
        out.setPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    private val SEG_MASKS: Map<String, Char> = mapOf(
        "1111110" to '0',
        "0110000" to '1',
        "1101101" to '2',
        "1111001" to '3',
        "0110011" to '4',
        "1011011" to '5',
        "1011111" to '6',
        "1110000" to '7',
        "1111111" to '8',
        "1111011" to '9'
    )

    private fun nearestMask(mask: String): Pair<Char, Int>? {
        var best: Pair<Char, Int>? = null
        var bestOnes = -1
        for ((m, d) in SEG_MASKS) {
            val dist = mask.zip(m).count { (a, b) -> a != b }
            val ones = m.count { it == '1' }
            if (best == null || dist < best.second || (dist == best.second && ones > bestOnes)) {
                best = d to dist
                bestOnes = ones
            }
        }
        return best
    }

    private class SegRun(val x0: Int, val x1: Int)
    private class SegCell(val x0: Int, val x1: Int, val y0: Int, val y1: Int)

    private fun sevenSegmentReads(src: Bitmap): List<Pair<String, Int>> {
        val dbg = StringBuilder()
        return try {
            val targetH = 150
            val bmp = if (src.height in 1 until targetH) {
                val k = targetH.toFloat() / src.height
                Bitmap.createScaledBitmap(
                    src,
                    (src.width * k).roundToInt().coerceAtLeast(src.width),
                    targetH, true
                )
            } else src
            val w = bmp.width
            val h = bmp.height
            dbg.append("size=${w}x$h;")
            if (w < 40 || h < 30) { dbg.append("fail=size;"); lastSegDebug = dbg.toString(); return emptyList() }
            val brightness = brightnessOf(bmp)
            val greenless = if (isWarmBackground(bmp)) bmp else try { greenBgTrim(bmp) } catch (e: Exception) { bmp }
            val norm = try { localNorm(greenless, 0.15f) } catch (e: Exception) { greenless }
            val gray = toGrayscale(norm, invert = false)
            val hist = histogramOf(gray)
            val thr = segmentThreshold(hist, brightness)
            dbg.append("thr=$thr;")
            val px = IntArray(w * h)
            gray.getPixels(px, 0, w, 0, 0, w, h)
            val ink = BooleanArray(w * h)
            var inkCount = 0
            for (i in px.indices) {
                ink[i] = Color.red(px[i]) <= thr
                if (ink[i]) inkCount++
            }
            if (inkCount * 2 > w * h) {
                for (i in ink.indices) ink[i] = !ink[i]
                inkCount = w * h - inkCount
            }
            dbg.append("ink=$inkCount;")
            if (inkCount < 25) { dbg.append("fail=ink;"); lastSegDebug = dbg.toString(); return emptyList() }
            val colInk = IntArray(w)
            for (x in 0 until w) {
                for (y in 0 until h) {
                    if (ink[y * w + x]) colInk[x]++
                }
            }
            // ПАТЧ 4: colThr = h/10
            val colThr = max(1, h / 10)
            val runs = mutableListOf<SegRun>()
            var start = -1
            var gap = 0
            for (x in 0 until w) {
                if (colInk[x] >= colThr) {
                    if (start < 0) start = x
                    gap = 0
                } else if (start >= 0) {
                    gap++
                    if (gap > 2) {
                        runs.add(SegRun(start, x - gap))
                        start = -1
                        gap = 0
                    }
                }
            }
            if (start >= 0) runs.add(SegRun(start, w - 1))
            dbg.append("runs=${runs.size};")
            if (runs.isEmpty()) { dbg.append("fail=runs;"); lastSegDebug = dbg.toString(); return emptyList() }
            val cells = mutableListOf<SegCell>()
            for (r in runs) {
                var y0 = h
                var y1 = -1
                for (x in r.x0..r.x1) {
                    for (y in 0 until h) {
                        if (ink[y * w + x]) {
                            if (y < y0) y0 = y
                            if (y > y1) y1 = y
                        }
                    }
                }
                if (y1 > y0) cells.add(SegCell(r.x0, r.x1, y0, y1))
            }
            dbg.append("cells=${cells.size};")
            if (cells.isEmpty()) { dbg.append("fail=cells;"); lastSegDebug = dbg.toString(); return emptyList() }
            // ПАТЧ 3: maxH по ячейкам с шириной < 0.4*w
            val widthFiltered = cells.filter { (it.x1 - it.x0) < w * 0.4 }
            val maxH = (widthFiltered.ifEmpty { cells }).maxOf { it.y1 - it.y0 }
            dbg.append("maxH=$maxH/h=$h;")
            if (maxH > h * 0.99) { dbg.append("fail=maxH;"); lastSegDebug = dbg.toString(); return emptyList() }
            val digitCells = cells.filter { it.y1 - it.y0 >= maxH * 0.55 }
            dbg.append("digitCells=${digitCells.size};")
            if (digitCells.isEmpty()) { dbg.append("fail=digitCells;"); lastSegDebug = dbg.toString(); return emptyList() }
            val maxBottom = digitCells.maxOf { it.y1 }
            val widths = digitCells.map { it.x1 - it.x0 }.sorted()
            val medW = widths[widths.size / 2].coerceAtLeast(3)
            dbg.append("medW=$medW;")
            fun frac(c: SegCell, xa: Double, xb: Double, ya: Double, yb: Double): Double {
                val l = Math.round(c.x0 + (c.x1 - c.x0) * xa).toInt()
                val r2 = Math.round(c.x0 + (c.x1 - c.x0) * xb).toInt()
                val t = Math.round(c.y0 + (c.y1 - c.y0) * ya).toInt()
                val b = Math.round(c.y0 + (c.y1 - c.y0) * yb).toInt()
                var cnt = 0
                var tot = 0
                for (y in t..b) {
                    if (y < 0 || y >= h) continue
                    for (x in l..r2) {
                        if (x < 0 || x >= w) continue
                        tot++
                        if (ink[y * w + x]) cnt++
                    }
                }
                return if (tot == 0) 0.0 else cnt.toDouble() / tot
            }
            fun isOn(c: SegCell, xa: Double, xb: Double, ya: Double, yb: Double): Boolean =
                frac(c, xa, xb, ya, yb) >= 0.15
            val sb = StringBuilder()
            var digits = 0
            var fuzzy = 0
            for (c in cells.sortedBy { it.x0 }) {
                val ch = c.y1 - c.y0
                if (ch < maxH * 0.5 && c.y1 >= maxBottom - maxH * 0.2) {
                    if (digits > 0 && (sb.isEmpty() || sb[sb.length - 1] != '.')) sb.append('.')
                    continue
                }
                if (ch < maxH * 0.55) continue
                val cw = c.x1 - c.x0
                // ПАТЧ 5: узкая «1» по ширине/высоте
                if (cw < medW * 0.45 || ch.toFloat() / cw.coerceAtLeast(1) > 2.5f) {
                    sb.append('1')
                    digits++
                    continue
                }
                val mask = buildString {
                    append(if (isOn(c, 0.28, 0.72, 0.02, 0.26)) '1' else '0')
                    append(if (isOn(c, 0.66, 0.98, 0.10, 0.48)) '1' else '0')
                    append(if (isOn(c, 0.66, 0.98, 0.52, 0.90)) '1' else '0')
                    append(if (isOn(c, 0.28, 0.72, 0.74, 0.98)) '1' else '0')
                    append(if (isOn(c, 0.02, 0.34, 0.52, 0.90)) '1' else '0')
                    append(if (isOn(c, 0.02, 0.34, 0.10, 0.48)) '1' else '0')
                    append(if (isOn(c, 0.28, 0.72, 0.40, 0.60)) '1' else '0')
                }
                dbg.append("m[$mask];")
                if (SEG_MASKS.containsKey(mask)) {
                    sb.append(SEG_MASKS[mask]!!)
                } else {
                    val near = nearestMask(mask)
                    // ПАТЧ 6: dist <= 3 для узких
                    val maxDist = if (cw < medW * 0.6) 3 else 2
                    if (near == null || near.second > maxDist) {
                        dbg.append("fail=mask;")
                        lastSegDebug = dbg.toString()
                        return emptyList()
                    }
                    if (near.second >= 2 && fuzzy >= 1) {
                        dbg.append("fail=fuzzy;")
                        lastSegDebug = dbg.toString()
                        return emptyList()
                    }
                    sb.append(near.first)
                    fuzzy += near.second
                }
                digits++
            }
            dbg.append("digits=$digits;str=$sb;")
            if (digits == 0) { dbg.append("fail=digits0;"); lastSegDebug = dbg.toString(); return emptyList() }
            lastSegDebug = dbg.toString()
            listOf(sb.toString() to fuzzy)
        } catch (e: Exception) {
            lastSegDebug = "exception:${e.message}"
            emptyList()
        }
    }

    fun rankedFor(candidates: List<String>, expected: String?, sibling: String?): List<String> {
        var list = candidates
        if (list.any { it.length >= 3 }) {
            val kept = list.filter { it.length >= 3 }
            if (kept.isNotEmpty()) list = kept
        }
        if (!sibling.isNullOrEmpty()) {
            val sl = sibling.length
            list = list.sortedByDescending { if (it.length == sl) 1 else 0 }
        }
        if (list.any { it.length >= 4 }) {
            list = list.sortedByDescending { if (it.length >= 4) 1 else 0 }
        }
        list = list.sortedByDescending { v ->
            val longer = list.filter { it != v && it.length > v.length && it.startsWith(v) }
            if (longer.isEmpty()) {
                true
            } else {
                val glued = longer.any { it.length - v.length in 1..2 && v.toLongOrNull() != null }
                !glued
            }
        }
        val filtered = list.filter { v ->
            v.length < 6 || list.none { it.length == 5 && v.startsWith(it) }
        }
        if (filtered.isNotEmpty()) list = filtered
        val exp = expected?.toLongOrNull()
        if (exp != null && list.isNotEmpty()) {
            val exact = list.firstOrNull { it.toLongOrNull() == exp }
            if (exact != null) return listOf(exact) + list.filterNot { it == exact }
            val tol = maxOf(10L, exp / 200)
            val near = list.mapNotNull { v -> v.toLongOrNull()?.let { it to v } }
                .filter { (v, _) -> abs(v - exp) <= tol }
                .minByOrNull { (v, _) -> abs(v - exp) }
            if (near != null) return listOf(near.second) + list.filterNot { it == near.second }
        }
        return list
    }

    private val NOISE_TOKENS = setOf(
        "31818", "31819", "3181", "318", "3200", "3201", "3269", "3034", "3102",
        "310", "230", "2308", "2303", "145", "102", "201", "2012", "123",
        "60", "50", "610", "220", "240", "1021", "2021", "1450",
        "560", "5604", "43200", "432008", "432038", "4012", "72012",
        "730", "308", "1145", "3431", "1413", "323", "2041"
    )

    fun isPhantomValue(v: String): Boolean {
        val d = v.filter { it.isDigit() }
        if (d.isEmpty()) return false
        if (d in NOISE_TOKENS) return true
        return NOISE_TOKENS.any { it.length >= 4 && d.contains(it) }
    }

    private fun noiseFactor(n: String): Double {
        if (n in NOISE_TOKENS) return 0.10
        if (n.length in 3..4 && (n.startsWith("19") || n.startsWith("20"))) return 0.25
        if (NOISE_TOKENS.any { it.length >= 4 && n.contains(it) }) return 0.20
        return 1.0
    }

    private val LABEL_LINE = Regex(
        "(?i)(гост|меркурий|энергомера|neva|мир|eac|имп|imp|а\\s*=|230\\s*v|50\\s*hz|kw|ce\\s*\\d{2,3}|тариф|tr|phase)"
    )

    private fun labelVeto(text: String): Double =
        if (LABEL_LINE.containsMatchIn(text)) 0.05 else 1.0

    private fun lettersOf(s: String) = s.count { it.isLetter() }
    private fun digitsCountOf(s: String) = s.count { it.isDigit() }

    private fun cropLine(src: Bitmap, ln: OcrLine): Bitmap? {
        val padX = src.width / 20
        val padY = src.height / 20
        val l = max(0, (ln.lFrac * src.width).roundToInt() - padX)
        val t = max(0, (ln.tFrac * src.height).roundToInt() - padY)
        val r = min(src.width, (ln.rFrac * src.width).roundToInt() + padX)
        val b = min(src.height, (ln.bFrac * src.height).roundToInt() + padY)
        if (r - l < 10 || b - t < 6) return null
        return Bitmap.createBitmap(src, l, t, r - l, b - t)
    }

    private fun scaleTo(src: Bitmap, targetH: Int): Bitmap {
        if (src.height >= targetH || src.height <= 0) return src
        val k = targetH.toFloat() / src.height
        return Bitmap.createScaledBitmap(
            src,
            (src.width * k).roundToInt().coerceAtLeast(src.width),
            targetH, true
        )
    }

    suspend fun recognize(
        src: Bitmap,
        expected: String? = null,
        sibling: String? = null
    ): OcrOutput = withContext(Dispatchers.IO) {
        val acc = LinkedHashMap<String, Double>()
        val seen = HashMap<String, Int>()

        fun add(n: String, score: Double) {
            if (!isValidReading(n)) return
            val w = score * noiseFactor(n)
            if (w > (acc[n] ?: 0.0)) acc[n] = w
            seen[n] = (seen[n] ?: 0) + 1
        }

        fun addSeg(s: String, w: Double) {
            val ip = s.takeWhile { it.isDigit() }
            if (!isValidReading(ip)) return
            val base = when {
                ip.length in 4..5 -> 150.0
                ip.length == 6 -> 120.0
                ip.length == 3 -> 90.0
                ip.length == 2 -> 60.0
                else -> 30.0
            }
            add(ip, base * w)
        }

        fun scoreNumbers(text: String, lineW: Double, cyFrac: Float, hFrac: Float) {
            val letters = lettersOf(text)
            val digitCount = digitsCountOf(text)
            val letterMul = if (letters >= 3 && letters > digitCount) 0.3 else 1.0
            val mul = lineW * letterMul * labelVeto(text)
            val allNums = validNumbers(text)
            allNums.forEach { num ->
                val base = when (num.length) {
                    in 4..5 -> 55.0
                    6 -> 45.0
                    3 -> 30.0
                    2 -> 15.0
                    else -> 6.0
                }
                val topBonus = (1.0 - cyFrac) * 20.0
                val hBonus = (hFrac.coerceAtMost(0.25f) / 0.25f) * 15.0
                val prefix1 = num.dropLast(1)
                val prefix2 = num.dropLast(2)
                val hasFraction = text.contains(',') || text.contains('.')
                val looksGlued = num.length in 4..6 && (
                    allNums.any { it == prefix1 } ||
                    allNums.any { it == prefix2 } ||
                    (hasFraction && num.length >= 4) ||
                    (num.endsWith("0") && prefix1.toLongOrNull()?.let { it in 1..MAX_READING } == true)
                )
                val gluedMul = if (looksGlued) 0.6 else 1.0
                add(num, (base + topBonus + hBonus) * mul * gluedMul)
                if (num.length == 6 && hasFraction) {
                    val p5 = num.dropLast(1)
                    val p4 = num.dropLast(2)
                    if (isValidReading(p5) && !allNums.contains(p5)) add(p5, 40.0 * mul)
                    if (isValidReading(p4) && !allNums.contains(p4)) add(p4, 30.0 * mul)
                }
            }
        }

        fun addSegReads(reads: List<Pair<String, Int>>, wMul: Double) {
            val prefixes = reads.map { it.first.takeWhile { c -> c.isDigit() } }
            reads.forEach { (s, fuzzy) ->
                val ip = s.takeWhile { it.isDigit() }
                val glued = ip.length == 6 && prefixes.any { it.length == 5 && ip.startsWith(it) }
                if (!glued) addSeg(s, (wMul - 0.2 * fuzzy).coerceAtLeast(0.1))
            }
        }

        val isDrum = redTrim(src) != null
        passes(src).forEach { bmp ->
            val lines = recognizeLines(bmp)
            lines.forEach { ln ->
                scoreNumbers(ln.text, 0.5, ln.cyFrac, ln.hFrac)
            }
            if (!isDrum) addSegReads(sevenSegmentReads(bmp), 1.0)
            val joinedText = lines.joinToString(" ") { it.text }
            if (joinedText.none { it.isLetter() }) {
                validNumbers(joinedText).forEach { j -> add(j, 20.0) }
            }
        }

        val grayFull = toGrayscale(scaleUp(src), invert = false)
        val frameLines = recognizeLines(grayFull)
        frameLines.forEach { ln ->
            val crop = cropLine(src, ln) ?: return@forEach
            val cs = scaleTo(crop, 150)
            listOf(
                toGrayscale(cs, invert = false),
                toGrayscale(cs, invert = true),
                toBinary(cs)
            ).forEach { pass ->
                recognizeLines(pass).forEach { sub ->
                    scoreNumbers(sub.text, 1.2, sub.cyFrac, sub.hFrac)
                }
                if (!isDrum) addSegReads(sevenSegmentReads(pass), 1.2)
            }
        }

        // ПАТЧ 8: expected — подсказка (60), не ранг 1
        expected?.takeIf { isValidReading(it) }?.let { e ->
            if (!acc.containsKey(e) && acc.isNotEmpty()) acc[e] = 60.0
        }

        val entries = acc.entries
            .map { (k, v) -> k to v + 4.0 * ((seen[k] ?: 1) - 1).coerceAtMost(3) }
            .sortedByDescending { it.second }
        val candidates = LinkedHashSet<String>()
        val scoreList = mutableListOf<Double>()
        if (entries.any { it.first.length >= 4 }) {
            entries.filter { it.first.length > 2 }.forEach {
                candidates.add(it.first); scoreList.add(it.second)
            }
        } else {
            entries.forEach {
                candidates.add(it.first); scoreList.add(it.second)
            }
        }
        OcrOutput(candidates.firstOrNull(), candidates.toList(), scoreList)
    }

    private class DigitLine(val rect: android.graphics.Rect, val digits: Int, val text: String) {
        val weight: Int get() = min(digits, 6)
    }

    private val LABEL_YEAR = Regex("^(19|20)\\d{2}$")

    private fun isLabelNumber(d: String): Boolean {
        if (d in NOISE_TOKENS) return true
        if (d.length >= 4 && NOISE_TOKENS.any { it.length >= 4 && d.contains(it) }) return true
        return LABEL_YEAR.matches(d)
    }

    suspend fun detectZone(src: Bitmap): android.graphics.Rect? = withContext(Dispatchers.IO) {
        val base = if (max(src.width, src.height) > 1600) {
            val k = 1600f / max(src.width, src.height)
            Bitmap.createScaledBitmap(
                src, (src.width * k).roundToInt(), (src.height * k).roundToInt(), true
            )
        } else src

        redTrim(base)?.let { trimmed ->
            val band = findDigitBand(trimmed)
            return@withContext band ?: android.graphics.Rect(0, trimmed.height / 4, trimmed.width, trimmed.height * 3 / 4)
        }

        val cands = mutableListOf<Pair<android.graphics.Rect, Int>>()
        suspend fun addMl(bmp: Bitmap) {
            detectZoneOn(bmp)?.let { cands.add(it) }
        }
        addMl(base)
        addMl(invertedForZone(base))
        addMl(toBinary(base))
        sevenSegmentZone(base)?.let { cands.add(it to -1) }
        sevenSegmentZone(toBinary(base))?.let { cands.add(it to -1) }
        if (cands.isEmpty()) {
            findSegmentBand(base) ?: android.graphics.Rect(0, 0, base.width, (base.height * 0.66f).roundToInt())
        } else {
            // ПАТЧ 9: приоритет sevenSegmentZone (+200), штраф -250 за segDigits==0
            cands.maxByOrNull { (r, ml) ->
                val digits = segDigitsOf(base, r)
                val noisy = isLabelRect(base, r)
                val area = (r.width().toFloat() * r.height()) / (base.width * base.height)
                val areaPenalty = if (area > 0.5f) (area - 0.5f) * 200.0 else 0.0
                val segBonus = if (ml < 0) 200.0 else 0.0
                val segPenalty = if (digits == 0) 250.0 else 0.0
                (if (ml < 0) 100.0 else ml * 10.0) + digits * 10.0 + segBonus
                    - (if (noisy) 50.0 else 0.0) - areaPenalty - segPenalty
            }!!.first
        }
    }

    private fun findDigitBand(src: Bitmap): android.graphics.Rect? {
        return try {
            val w = src.width
            val h = src.height
            if (w < 20 || h < 20) return null
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            val rowVar = DoubleArray(h)
            for (y in 0 until h) {
                var s = 0.0
                var s2 = 0.0
                for (x in 0 until w) {
                    val p = px[y * w + x]
                    val v = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3.0
                    s += v
                    s2 += v * v
                }
                val m = s / w
                rowVar[y] = (s2 / w - m * m).coerceAtLeast(0.0)
            }
            val maxV = rowVar.maxOrNull() ?: 0.0
            if (maxV < 100.0) return null
            val thr = maxV * 0.4
            var y0 = -1
            var y1 = -1
            for (y in 0 until h) {
                if (rowVar[y] >= thr) { y0 = y; break }
            }
            for (y in h - 1 downTo 0) {
                if (rowVar[y] >= thr) { y1 = y; break }
            }
            if (y0 < 0 || y1 <= y0) return null
            val pad = ((y1 - y0) * 0.15).roundToInt().coerceAtLeast(2)
            android.graphics.Rect(0, max(0, y0 - pad), w, min(h, y1 + pad))
        } catch (e: Exception) {
            null
        }
    }

    private fun findSegmentBand(src: Bitmap): android.graphics.Rect? {
        val bands = listOf(0.20f..0.45f, 0.30f..0.55f, 0.40f..0.65f, 0.50f..0.75f)
        var best: android.graphics.Rect? = null
        var bestCount = 0
        for (band in bands) {
            val y0 = (src.height * band.start).roundToInt().coerceAtLeast(0)
            val y1 = (src.height * band.endInclusive).roundToInt().coerceAtMost(src.height)
            if (y1 - y0 < 20) continue
            val crop = Bitmap.createBitmap(src, 0, y0, src.width, y1 - y0)
            val cnt = sevenSegmentReads(crop).sumOf { (s, _) -> s.count { it.isDigit() } }
            if (cnt > bestCount) {
                bestCount = cnt
                best = android.graphics.Rect(0, y0, src.width, y1)
            }
        }
        return if (bestCount >= 2) best else null
    }

    private fun isLabelRect(src: Bitmap, r: android.graphics.Rect): Boolean {
        return try {
            val x = r.left.coerceIn(0, src.width - 2)
            val y = r.top.coerceIn(0, src.height - 2)
            val w = min(r.width(), src.width - x).coerceAtLeast(2)
            val h = min(r.height(), src.height - y).coerceAtLeast(2)
            val crop = Bitmap.createBitmap(src, x, y, w, h)
            val seg = sevenSegmentReads(crop).sumOf { (s, _) -> s.count { it.isDigit() } }
            if (seg >= 3) return false
            y > src.height * 0.6f
        } catch (e: Exception) {
            false
        }
    }

    private fun segDigitsOf(src: Bitmap, r: android.graphics.Rect): Int {
        return try {
            val x = r.left.coerceIn(0, src.width - 2)
            val y = r.top.coerceIn(0, src.height - 2)
            val w = min(r.width(), src.width - x).coerceAtLeast(2)
            val h = min(r.height(), src.height - y).coerceAtLeast(2)
            val crop = Bitmap.createBitmap(src, x, y, w, h)
            sevenSegmentReads(crop).sumOf { (s, _) -> s.count { it.isDigit() } }
        } catch (e: Exception) {
            0
        }
    }

    private suspend fun detectZoneOn(src: Bitmap): Pair<android.graphics.Rect, Int>? = withContext(Dispatchers.IO) {
        try {
            val image = InputImage.fromBitmap(src, 0)
            val res = recognizer.process(image).await()
            val lines = mutableListOf<DigitLine>()
            res.textBlocks.forEach { block ->
                block.lines.forEach { line ->
                    val t = line.text
                    val bb = line.boundingBox ?: return@forEach
                    val d = digitsOf(t)
                    if (d.length < 3 || bb.height() < src.height * 0.015) return@forEach
                    if (t.count { it.isLetter() } >= 3) return@forEach
                    if (LABEL_LINE.containsMatchIn(t)) return@forEach
                    if (Regex("\\d{7,}").containsMatchIn(t)) return@forEach
                    if (isLabelNumber(d)) return@forEach
                    lines.add(DigitLine(bb, d.length, t))
                }
            }
            if (lines.isEmpty()) return@withContext null
            lines.sortBy { it.rect.top }
            val clusters = mutableListOf<MutableList<DigitLine>>()
            lines.forEach { ln ->
                val cur = clusters.lastOrNull()
                val avgH = cur?.map { it.rect.height() }?.average() ?: 0.0
                val isLetterLine = ln.text.any { c -> c.isLetter() }
                val prevIsLetter = cur?.lastOrNull()?.text?.any { c -> c.isLetter() } == true
                if (cur != null && !isLetterLine && !prevIsLetter &&
                    ln.rect.top - cur.last().rect.bottom < 1.2 * max(avgH, ln.rect.height().toDouble())
                ) {
                    cur.add(ln)
                } else {
                    clusters.add(mutableListOf(ln))
                }
            }
            val bestCluster = clusters
                .maxByOrNull { cl ->
                    val digitSum = cl.sumOf { it.weight }
                    val letterPenalty = cl.count { it.text.any { c -> c.isLetter() } } * 3
                    val avgY = cl.map { (it.rect.top + it.rect.bottom) / 2.0 }.average() / src.height
                    (digitSum - letterPenalty) * (1.3 - avgY)
                } ?: return@withContext null
            val digitOnly = bestCluster.filterNot { ln -> ln.text.any { c -> c.isLetter() } }
            val boxSource = digitOnly.ifEmpty { bestCluster }
            val l = boxSource.minOf { it.rect.left }
            val t = boxSource.minOf { it.rect.top }
            val r = boxSource.maxOf { it.rect.right }
            val b = boxSource.maxOf { it.rect.bottom }
            val weight = bestCluster.sumOf { it.weight }
            val dw = ((r - l) * 0.10).roundToInt()
            val dh = ((b - t) * 0.15).roundToInt().coerceAtLeast(src.height / 50)
            android.graphics.Rect(
                max(0, l - dw),
                max(0, t - dh),
                min(src.width, r + dw),
                min(src.height, b + dh)
            ) to weight
        } catch (e: Exception) {
            null
        }
    }

    private fun sevenSegmentZone(src: Bitmap): android.graphics.Rect? {
        return try {
            val w = src.width
            val h = src.height
            if (w < 40 || h < 30) return null
            val brightness = brightnessOf(src)
            val greenless = if (isWarmBackground(src)) src else try { greenBgTrim(src) } catch (e: Exception) { src }
            val norm = try { localNorm(greenless, 0.15f) } catch (e: Exception) { greenless }
            val gray = toGrayscale(norm, invert = false)
            val thr = segmentThreshold(histogramOf(gray), brightness)
            val px = IntArray(w * h)
            gray.getPixels(px, 0, w, 0, 0, w, h)
            val ink = BooleanArray(w * h)
            var inkCount = 0
            for (i in px.indices) {
                ink[i] = Color.red(px[i]) <= thr
                if (ink[i]) inkCount++
            }
            if (inkCount * 2 > w * h) {
                for (i in ink.indices) ink[i] = !ink[i]
                inkCount = w * h - inkCount
            }
            if (inkCount < 25) return null
            val colInk = IntArray(w)
            for (x in 0 until w) {
                for (y in 0 until h) {
                    if (ink[y * w + x]) colInk[x]++
                }
            }
            val colThr = max(1, h / 10)
            val runs = mutableListOf<SegRun>()
            var start = -1
            var gap = 0
            for (x in 0 until w) {
                if (colInk[x] >= colThr) {
                    if (start < 0) start = x
                    gap = 0
                } else if (start >= 0) {
                    gap++
                    if (gap > 2) {
                        runs.add(SegRun(start, x - gap))
                        start = -1
                        gap = 0
                    }
                }
            }
            if (start >= 0) runs.add(SegRun(start, w - 1))
            if (runs.isEmpty()) return null
            val cells = mutableListOf<SegCell>()
            for (r in runs) {
                var y0 = h
                var y1 = -1
                for (x in r.x0..r.x1) {
                    for (y in 0 until h) {
                        if (ink[y * w + x]) {
                            if (y < y0) y0 = y
                            if (y > y1) y1 = y
                        }
                    }
                }
                if (y1 > y0) cells.add(SegCell(r.x0, r.x1, y0, y1))
            }
            if (cells.isEmpty()) return null
            val widthFiltered = cells.filter { (it.x1 - it.x0) < w * 0.4 }
            val maxH = (widthFiltered.ifEmpty { cells }).maxOf { it.y1 - it.y0 }
            if (maxH > h * 0.99) return null
            val digitCells = cells.filter { it.y1 - it.y0 >= maxH * 0.55 }
            if (digitCells.size < 2 || digitCells.size > 10) return null
            val widths = digitCells.map { it.x1 - it.x0 }.sorted()
            val medW = widths[widths.size / 2].coerceAtLeast(3)
            fun frac(c: SegCell, xa: Double, xb: Double, ya: Double, yb: Double): Double {
                val l = Math.round(c.x0 + (c.x1 - c.x0) * xa).toInt()
                val r2 = Math.round(c.x0 + (c.x1 - c.x0) * xb).toInt()
                val t = Math.round(c.y0 + (c.y1 - c.y0) * ya).toInt()
                val b = Math.round(c.y0 + (c.y1 - c.y0) * yb).toInt()
                var cnt = 0
                var tot = 0
                for (y in t..b) {
                    if (y < 0 || y >= h) continue
                    for (x in l..r2) {
                        if (x < 0 || x >= w) continue
                        tot++
                        if (ink[y * w + x]) cnt++
                    }
                }
                return if (tot == 0) 0.0 else cnt.toDouble() / tot
            }
            fun isOn(c: SegCell, xa: Double, xb: Double, ya: Double, yb: Double): Boolean =
                frac(c, xa, xb, ya, yb) >= 0.15
            fun maskOf(c: SegCell): String? {
                if ((c.x1 - c.x0) < medW * 0.45) return "0110000"
                val m = buildString {
                    append(if (isOn(c, 0.28, 0.72, 0.02, 0.26)) '1' else '0')
                    append(if (isOn(c, 0.66, 0.98, 0.10, 0.48)) '1' else '0')
                    append(if (isOn(c, 0.66, 0.98, 0.52, 0.90)) '1' else '0')
                    append(if (isOn(c, 0.28, 0.72, 0.74, 0.98)) '1' else '0')
                    append(if (isOn(c, 0.02, 0.34, 0.52, 0.90)) '1' else '0')
                    append(if (isOn(c, 0.02, 0.34, 0.10, 0.48)) '1' else '0')
                    append(if (isOn(c, 0.28, 0.72, 0.40, 0.60)) '1' else '0')
                }
                return if (SEG_MASKS.containsKey(m)) m else null
            }
            val valid = digitCells.mapNotNull { c -> maskOf(c)?.let { c } }
            if (valid.size < 2) return null
            val l = valid.minOf { it.x0 }
            val r = valid.maxOf { it.x1 }
            val t = valid.minOf { it.y0 }
            val b = valid.maxOf { it.y1 }
            val dw = ((r - l) * 0.08).roundToInt()
            val dh = ((b - t) * 0.12).roundToInt().coerceAtLeast(h / 50)
            android.graphics.Rect(
                max(0, l - dw),
                max(0, t - dh),
                min(w, r + dw),
                min(h, b + dh)
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun invertedForZone(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        for (i in pixels.indices) {
            val p = pixels[i]
            pixels[i] = Color.rgb(
                255 - Color.red(p),
                255 - Color.green(p),
                255 - Color.blue(p)
            )
        }
        out.setPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    fun displayTypeOf(crop: Bitmap): String {
        return try {
            val seg = sevenSegmentReads(crop).sumOf { (s, _) -> s.count { it.isDigit() } }
            if (seg >= 2) return "LCD"
            val r = redTrim(crop)
            if (r != null && r.width > crop.width * 0.5) return "DRUM"
            "UNKNOWN"
        } catch (e: Exception) {
            "UNKNOWN"
        }
    }

    fun blurScoreOf(crop: Bitmap): Float {
        return try {
            val w = 64
            val h = max(1, (crop.height * w / crop.width.coerceAtLeast(1)))
            val small = Bitmap.createScaledBitmap(crop, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            var sum = 0.0
            var cnt = 0
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val c = (Color.red(px[y * w + x]) + Color.green(px[y * w + x]) + Color.blue(px[y * w + x])) / 3
                    val l = (Color.red(px[y * w + x - 1]) + Color.green(px[y * w + x - 1]) + Color.blue(px[y * w + x - 1])) / 3
                    val r = (Color.red(px[y * w + x + 1]) + Color.green(px[y * w + x + 1]) + Color.blue(px[y * w + x + 1])) / 3
                    val u = (Color.red(px[(y - 1) * w + x]) + Color.green(px[(y - 1) * w + x]) + Color.blue(px[(y - 1) * w + x])) / 3
                    val d = (Color.red(px[(y + 1) * w + x]) + Color.green(px[(y + 1) * w + x]) + Color.blue(px[(y + 1) * w + x])) / 3
                    sum += (4 * c - l - r - u - d) * (4 * c - l - r - u - d)
                    cnt++
                }
            }
            if (cnt == 0) 0f else (sum / cnt).toFloat()
        } catch (e: Exception) {
            0f
        }
    }

    fun brightnessOf(crop: Bitmap): Float {
        return try {
            val px = IntArray(crop.width * crop.height)
            crop.getPixels(px, 0, crop.width, 0, 0, crop.width, crop.height)
            var sum = 0L
            for (p in px) sum += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            if (px.isEmpty()) 0f else (sum.toFloat() / px.size)
        } catch (e: Exception) {
            0f
        }
    }
}
