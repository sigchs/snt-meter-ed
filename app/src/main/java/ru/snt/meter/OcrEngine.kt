package ru.snt.meter

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object OcrEngine {

    // ПАТЧ 4 (этап 1): score больше не выбрасывается — идёт в Session.pendingScores
    // и в лог этапа 0, где видно, какое правило что сделало.
    data class OcrOutput(
        val best: String?,
        val candidates: List<String>,
        val scores: List<Double> // параллельно candidates, убывание веса
    )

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

    /** Нормализует строку: буквы-двойники -> цифры, остальное отбрасывается. */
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

    /** Показание может быть только целым числом от 1 до 999999. */
    const val MAX_READING = 999999L

    private fun isValidReading(s: String): Boolean {
        if (s.isEmpty() || s.length > 6 || s.any { !it.isDigit() }) return false
        val v = s.toLongOrNull() ?: return false
        return v in 1..MAX_READING
    }

    /**
     * Разбирает строку на допустимые числа. В показания годится ТОЛЬКО целая часть:
     * всё после запятой/точки отбрасывается: "57238.42" -> "57238", "7998.166" -> "7998".
     * Склейка делается только когда пробел разорвал саму целую часть: "0040 3.9" -> "00403".
     */
    private fun validNumbers(line: String): List<String> {
        val out = LinkedHashSet<String>()
        // ПАТЧ 2 (этап 1): раньше группа 1 была дробной частью и "57238.42" давало "42".
        // Теперь группа 1 — целая часть, дробь отбрасывается вместе с разделителем.
        val fraction = Regex("(\\d{1,6})\\s*[,.;:]\\s*\\d{1,3}(?!\\d)")
        fraction.findAll(line).forEach { m ->
            val ip = m.groupValues[1]
            if (isValidReading(ip)) out.add(ip)
        }
        // 2) пробел внутри целой части перед разделителем: "0040 3.9" -> "00403".
        //    Работает только если без склейки целая часть короче 4 цифр — иначе это
        //    два разных числа, а не разорванное показание
        val glued = Regex("\\d{2,5}\\s+(\\d{1,2})\\s*[,.;:]\\s*(\\d{1,3})(?!\\d)")
        glued.findAll(line).forEach { m ->
            val g = m.groupValues[1] + m.groupValues[2]
            if (g.length in 4..6 && isValidReading(g)) out.add(g)
        }
        val work = line.replace(Regex("\\d{1,6}\\s*[,.;:]\\s*\\d{1,3}(?!\\d)"), " ")
        // 3) отдельные числа. Обрывок из 1-3 цифр, стоящий сразу справа от длинного
        //    числа на той же строке — почти всегда нераспознанная дробная часть
        //    ("57238 42", "7998 166") — отбрасываем целиком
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
        // вся строка подряд — только если это допустимое число
        val joined = digitsOf(work)
        if (isValidReading(joined)) out.add(joined)
        // ведущие нули не вставляются: "0236" -> "236", "060088" -> "60088"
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

    /**
     * Механические счётчики: дробные разряды (после запятой) выделены красным.
     * Если красная зона есть справа — отрезаем её: в кадре остаются только целые разряды.
     */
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
            // красного слишком мало — это не дробная часть
            if (redCount.toDouble() / (w * h) < 0.003) return null
            val colThr = max(1, h / 40)
            var firstRed = -1
            for (x in 0 until w) {
                if (colCounts[x] >= colThr) { firstRed = x; break }
            }
            if (firstRed <= 0) return null
            // красное в левой части кадра — это логотип/надпись, а не дробная часть
            if (firstRed < w * 0.3) return null
            val cut = (firstRed - w * 0.02).roundToInt().coerceAtLeast(w / 4)
            if (cut >= w - 4) return null
            Bitmap.createBitmap(src, 0, 0, cut, h)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Локальная нормализация освещённости: кадр делится на свою размытую копию.
     * Гладкие перепады (тень от руки, градиент засветки) при делении сокращаются
     * до единицы и исчезают, локальный контраст цифр остаётся.
     */
    private fun localNorm(src: Bitmap, radiusFrac: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 24 || h < 16) return src
        return try {
            // подложка: уменьшение и обратное растягивание = быстрое размытие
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
                // деление на подложку с защитой от нуля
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

    /** Проходы распознавания: оригинал, ч/б растянутый, инверсия, бинаризация,
     *  локальная нормализация (тени, неравномерная подсветка LCD), без красной
     *  дробной части механического счётчика. */
    private fun passes(src: Bitmap): List<Bitmap> {
        val out = mutableListOf(src)
        val scaled = scaleUp(src)
        out.add(toGrayscale(scaled, invert = false))
        out.add(toGrayscale(scaled, invert = true))
        out.add(toBinary(scaled))
        // грубая нормировка (радиус 0.25) — тень от руки и градиент на весь кадр;
        // тонкая (0.08) — неравномерная подсветка LCD
        val coarse = localNorm(scaled, 0.25f)
        val fine = localNorm(scaled, 0.08f)
        out.add(toGrayscale(coarse, invert = false))
        out.add(toGrayscale(fine, invert = false))
        out.add(toGrayscale(fine, invert = true))
        out.add(toBinary(fine))
        // красная дробная часть механического счётчика — отдельный набор проходов без неё
        redTrim(src)?.let { trimmed ->
            if (trimmed.width < src.width) {
                val ts = scaleUp(trimmed)
                out.add(toGrayscale(ts, invert = false))
                out.add(toGrayscale(ts, invert = true))
                out.add(toBinary(ts))
            }
        }
        return out
    }

    /** Доля почти белых пикселей в центре кадра — пересветка стекла даёт блики. */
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

    /** Подсказка для экрана съёмки: null — блик не мешает, иначе текст рекомендации. */
    fun glareHint(src: Bitmap): String? =
        if (glareRatio(src) > 0.25f)
            "Сильный блик на стекле — снимите чуть сбоку, чтобы цифры читались"
        else null

    private fun scaleUp(src: Bitmap): Bitmap {
        // высота строки ~320px даёт ML Kit уверенный захват мелких цифр
        val target = 320
        if (src.height >= target) return src
        val k = target.toFloat() / src.height
        return Bitmap.createScaledBitmap(
            src,
            (src.width * k).roundToInt().coerceAtLeast(src.width),
            target, true
        )
    }

    private fun toGrayscale(src: Bitmap, invert: Boolean): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        val hist = IntArray(256)
        for (p in pixels) hist[(Color.red(p) + Color.green(p) + Color.blue(p)) / 3]++
        // хвосты гистограммы 1%..99% вместо минимума/максимума: одиночный блик
        // или тень больше не «съедает» контраст бледного LCD счётчика
        val clip = pixels.size / 100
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
            if (invert) v = 255 - v
            pixels[i] = Color.rgb(v, v, v)
        }
        out.setPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    /** Гистограмма яркости — для порога Отсу. */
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

    /** Бинаризация с порогом Отсу; тёмный фон инвертируется (цифры становятся тёмными). */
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

    // ---------------------------------------------------------------------
    // Семисегментный декодер (v34e + патчи 11-12)
    // ML Kit обучен на обычных шрифтах и LCD-дисплеи счётчиков (Меркурий 206 N,
    // 200.02, Энергомера CE102M) не читает вовсе — сегментные «девятки» и
    // «шестёрки» для него не буквы. Цифры таких экранов разбираются геометрией:
    // локальная нормализация подсветки -> контраст-растяжка -> порог Отсу ->
    // кластеры колонок чернил -> для каждой цифры замер семи сегментных зон
    // (a..g) -> таблица масок. ПАТЧ 11: ячейка с неизвестной маской больше не
    // убивает строку — при расстоянии Хэмминга <= 1 цифра принимается со штрафом
    // веса. ПАТЧ 12: перед Отсу работает localNorm — блёклые сегменты ЖК
    // с неравномерной подсветкой вытягиваются.
    // Возвращаются пары (строка с точкой-разделителем, число сбойных ячеек):
    // "18755.2", "3773.27". Буквы («кВт», «Сумма») дают нераспознаваемую маску
    // и отбрасываются (кроме одной сбойной ячейки с Хэммингом <= 1).
    // ---------------------------------------------------------------------

    /** Маски семисегментных цифр: 7 символов по сегментам a,b,c,d,e,f,g. */
    private val SEG_MASKS: Map<String, Char> = mapOf(
        "1111110" to '0', // a b c d e f
        "0110000" to '1', // b c
        "1101101" to '2', // a b g e d
        "1111001" to '3', // a b g c d
        "0110011" to '4', // f g b c
        "1011011" to '5', // a f g c d
        "1011111" to '6', // a f g e c d
        "1110000" to '7', // a b c
        "1111111" to '8',
        "1111011" to '9'  // a b c d f g
    )

    /** Ближайшая известная маска по Хэммингу: (цифра, расстояние). */
    private fun nearestMask(mask: String): Pair<Char, Int>? {
        var best: Pair<Char, Int>? = null
        for ((m, d) in SEG_MASKS) {
            val dist = mask.zip(m).count { (a, b) -> a != b }
            if (best == null || dist < best.second) best = d to dist
        }
        return best
    }

    private class SegRun(val x0: Int, val x1: Int)
    private class SegCell(val x0: Int, val x1: Int, val y0: Int, val y1: Int)

    /** ПАТЧ 11: возвращает пары (строка, число сбойных ячеек). */
    private fun sevenSegmentReads(src: Bitmap): List<Pair<String, Int>> {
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
            if (w < 40 || h < 30) return emptyList()
            // ПАТЧ 12: локальная нормализация подсветки перед растяжкой и Отсу —
            // блёклые края LCD Энергомеры вытягиваются, радиус 0.15 — тонкая подсветка
            val norm = try { localNorm(bmp, 0.15f) } catch (e: Exception) { bmp }
            // ч/б растяжка по гистограмме вытягивает бледные цифры LCD
            val gray = toGrayscale(norm, invert = false)
            val hist = histogramOf(gray)
            val thr = otsuThreshold(hist)
            val px = IntArray(w * h)
            gray.getPixels(px, 0, w, 0, 0, w, h)
            // чернила — класс-меньшинство; если тёмного больше половины кадра,
            // инвертируем: сегменты бывают и светлыми на тёмном фоне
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
            if (inkCount < 60) return emptyList()
            // вертикальная проекция: кластеры колонок чернил с зазором до 2px
            val colInk = IntArray(w)
            for (x in 0 until w) {
                for (y in 0 until h) {
                    if (ink[y * w + x]) colInk[x]++
                }
            }
            val colThr = max(1, h / 60)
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
            if (runs.isEmpty()) return emptyList()
            // границы кластера по вертикали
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
            if (cells.isEmpty()) return emptyList()
            val maxH = cells.maxOf { it.y1 - it.y0 }
            val digitCells = cells.filter { it.y1 - it.y0 >= maxH * 0.55 }
            if (digitCells.isEmpty()) return emptyList()
            val maxBottom = digitCells.maxOf { it.y1 }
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
                frac(c, xa, xb, ya, yb) >= 0.28
            val sb = StringBuilder()
            var digits = 0
            var fuzzy = 0
            for (c in cells.sortedBy { it.x0 }) {
                val ch = c.y1 - c.y0
                // точка-разделитель: низкий кластер у базовой линии цифр
                if (ch < maxH * 0.5 && c.y1 >= maxBottom - maxH * 0.2) {
                    if (digits > 0 && (sb.isEmpty() || sb[sb.length - 1] != '.')) sb.append('.')
                    continue
                }
                if (ch < maxH * 0.55) continue
                // узкая полная по высоте ячейка — это «1»: вертикальный штрих
                // по центру, сегментные зоны справа/слева его не видят
                val mask = if ((c.x1 - c.x0) < medW * 0.45) {
                    "0110000"
                } else {
                    buildString {
                        append(if (isOn(c, 0.28, 0.72, 0.02, 0.26)) '1' else '0') // a
                        append(if (isOn(c, 0.66, 0.98, 0.10, 0.48)) '1' else '0') // b
                        append(if (isOn(c, 0.66, 0.98, 0.52, 0.90)) '1' else '0') // c
                        append(if (isOn(c, 0.28, 0.72, 0.74, 0.98)) '1' else '0') // d
                        append(if (isOn(c, 0.02, 0.34, 0.52, 0.90)) '1' else '0') // e
                        append(if (isOn(c, 0.02, 0.34, 0.10, 0.48)) '1' else '0') // f
                        append(if (isOn(c, 0.28, 0.72, 0.40, 0.60)) '1' else '0') // g
                    }
                }
                // ПАТЧ 11: неизвестная маска больше не убивает строку целиком.
                // При расстоянии Хэмминга <= 1 принимаем ближайшую цифру — вес
                // строки снижается пропорционально числу сбойных ячеек.
                if (SEG_MASKS.containsKey(mask)) {
                    sb.append(SEG_MASKS[mask]!!)
                } else {
                    val near = nearestMask(mask)
                    if (near == null || near.second > 1) return emptyList()
                    sb.append(near.first)
                    fuzzy++
                }
                digits++
            }
            if (digits == 0) return emptyList()
            listOf(sb.toString() to fuzzy)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Контекстное ранжирование вариантов для экрана подтверждения.
     * 1) Совпадение с ожидаемым значением (для "Сумма" — это Т1 + Т2) ставится первым.
     * 2) При двухтарифном счётчике поднимаются варианты той же разрядности, что и
     *    уже введённое соседнее поле (Т1 и Т2 обычно одной длины).
     * 3) Короткие обрывки (1–2 цифры) отсеиваются, если есть кандидаты длиннее.
     */
    fun rankedFor(candidates: List<String>, expected: String?, sibling: String?): List<String> {
        var list = candidates
        // 1) короткие обрывки (1-2 цифры) отсеиваются, если есть кандидаты длиннее
        if (list.any { it.length >= 3 }) {
            val kept = list.filter { it.length >= 3 }
            if (kept.isNotEmpty()) list = kept
        }
        // 2) разрядность соседнего поля: Т1 и Т2 обычно одной длины
        if (!sibling.isNullOrEmpty()) {
            val sl = sibling.length
            list = list.sortedByDescending { if (it.length == sl) 1 else 0 }
        }
        // ПАТЧ 1 (этап 1): раньше сравнение было инвертировано (sortedByDescending
        // ставил true наверх) и обрывок-префикс поднимался, а не опускался —
        // это порождало «лучшие» варианты вида 286 вместо 2861 и 666 вместо 6663.
        // СТАЛО: вариант, являющийся началом более длинного, уступает ему
        list = list.sortedByDescending { v ->
            !list.any { it != v && it.length > v.length && it.startsWith(v) }
        }
        // 4) подъём ожидания — последним шагом, чтобы совпавший вариант
        //    гарантированно остался первым
        val exp = expected?.toLongOrNull()
        if (exp != null && list.isNotEmpty()) {
            val exact = list.firstOrNull { it.toLongOrNull() == exp }
            if (exact != null) return listOf(exact) + list.filterNot { it == exact }
            // расхождение на единицы — почти всегда отброшенные дробные части Т1/Т2
            val tol = maxOf(5L, exp / 1000)
            val near = list.mapNotNull { v -> v.toLongOrNull()?.let { it to v } }
                .filter { (v, _) -> kotlin.math.abs(v - exp) <= tol }
                .minByOrNull { (v, _) -> kotlin.math.abs(v - exp) }
            if (near != null) return listOf(near.second) + list.filterNot { it == near.second }
        }
        return list
    }

    /** Служебные числа с этикеток и шильдиков (ГОСТ, imp, 230V, модель):
     *  не запрещены, но попадают в показания редко — вес снижен. */
    private fun noiseFactor(n: String): Double {
        if (n in NOISE_TOKENS) return 0.15
        if (n.length in 3..4 && (n.startsWith("19") || n.startsWith("20"))) return 0.25
        return 1.0
    }

    private val NOISE_TOKENS = setOf(
        "31818", "31819", "3200", "3269", "230", "145", "102", "201", "123",
        "60", "50", "610", "220", "240", "1021", "2021", "1450"
    )

    // ПАТЧ 3 (этап 1): вето этикеточных строк. Раньше «CE 102» проходило фильтр
    // букв (их всего 2 при пороге 3) и давало фантом «3102»; «ГОСТ 31818.11-2012»
    // и «А=3200» снижали вес недостаточно. Теперь такие строки почти не дают кандидатов.
    private val LABEL_LINE = Regex(
        "(?i)(гост|меркурий|энергомера|neva|мир|eac|имп|imp|а\\s*=|230\\s*v|50\\s*hz|kw|ce\\s*\\d{2,3})"
    )

    /** Вето: этикеточная строка почти не даёт кандидатов. */
    private fun labelVeto(text: String): Double =
        if (LABEL_LINE.containsMatchIn(text)) 0.05 else 1.0

    /** Доля букв и цифр в строке — для штрафа строк-этикеток. */
    private fun lettersOf(s: String) = s.count { it.isLetter() }
    private fun digitsCountOf(s: String) = s.count { it.isDigit() }

    /** Кроп одной строки из исходного кадра с запасом по краям. */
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

    /**
     * Распознавание в два слоя.
     * Слой 1 — кадры целиком (оригинал, ч/б, инверсия, бинаризация, без красной дробной
     * части механического счётчика): даёт строки и грубые варианты; на каждом проходе
     * дополнительно работает семисегментный декодер цифровых дисплеев.
     * Слой 2 — каждая найденная строка вырезается из кадра и распознаётся отдельно
     * в крупном масштабе (высота строки ~150px) в трёх вариантах: одна строка крупных
     * цифр ML Kit читает несравнимо надёжнее, чем весь кадр вместе с этикетками.
     * Декодер семисегментных цифр проходит по тем же фрагментам: ЖК-дисплей,
     * прочитанный геометрией, весит в общем рейтинге заметно выше текстовых догадок.
     * Строки, где букв не меньше, чем цифр («ГОСТ 31818.11-2012», «230V 50Hz 5(60)A»),
     * теряют вес — это этикетка, а не показания. ПАТЧ 3: этикеточные строки по словарю
     * вето, склейка строк разрешена только для чисто цифровых строк.
     */
    suspend fun recognize(src: Bitmap): OcrOutput = withContext(Dispatchers.IO) {
        val acc = LinkedHashMap<String, Double>()
        val seen = HashMap<String, Int>()

        fun add(n: String, score: Double) {
            if (!isValidReading(n)) return
            val w = score * noiseFactor(n)
            if (w > (acc[n] ?: 0.0)) acc[n] = w
            seen[n] = (seen[n] ?: 0) + 1
        }

        // результат семисегментного декодера: только целая часть до разделителя
        fun addSeg(s: String, w: Double) {
            val ip = s.takeWhile { it.isDigit() }
            if (!isValidReading(ip)) return
            val base = when {
                ip.length >= 5 -> 150.0
                ip.length == 4 -> 130.0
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
            validNumbers(text).forEach { num ->
                val base = when {
                    num.length >= 5 -> 60.0
                    num.length == 4 -> 50.0
                    num.length == 3 -> 25.0
                    else -> 8.0
                }
                val topBonus = (1.0 - cyFrac) * 20.0
                val hBonus = (hFrac.coerceAtMost(0.25f) / 0.25f) * 15.0
                add(num, (base + topBonus + hBonus) * mul)
            }
        }

        // слой 1: кадры целиком (вес 0.5 — грубый запас)
        passes(src).forEach { bmp ->
            val lines = recognizeLines(bmp)
            lines.forEach { ln ->
                scoreNumbers(ln.text, 0.5, ln.cyFrac, ln.hFrac)
            }
            sevenSegmentReads(bmp).forEach { (s, fuzzy) ->
                addSeg(s, (1.0 - 0.2 * fuzzy).coerceAtLeast(0.1))
            }
            // ПАТЧ 3: склейка только из чисто цифровых строк — слияние строк с буквами
            // («CE 102», «ГОСТ ...») порождало фантомы вида «3102» и «512334»
            val joinedText = lines.joinToString(" ") { it.text }
            if (joinedText.none { it.isLetter() }) {
                validNumbers(joinedText).forEach { j -> add(j, 20.0) }
            }
        }

        // слой 2: строки отдельно, крупным планом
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
                sevenSegmentReads(pass).forEach { (s, fuzzy) ->
                    addSeg(s, (1.2 - 0.2 * fuzzy).coerceAtLeast(0.1))
                }
            }
        }

        // вариант, прочитанный в нескольких проходах, надёжнее: поднимаем его
        val entries = acc.entries
            .map { (k, v) -> k to v + 8.0 * ((seen[k] ?: 1) - 1).coerceAtMost(3) }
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

    private class DigitLine(val rect: android.graphics.Rect, val digits: Int) {
        val weight: Int get() = min(digits, 6)
    }

    // ---- служебные числа этикеток: в зону показаний не годятся ----

    private val LABEL_YEAR = Regex("^(19|20)\\d{2}$")

    /** Число похоже на серийник/ГОСТ/год («31819», «2012», «230V») — не показание. */
    private fun isLabelNumber(d: String): Boolean {
        if (d in NOISE_TOKENS) return true
        if (d.length >= 4 && NOISE_TOKENS.any { it.length >= 4 && d.contains(it) }) return true
        return LABEL_YEAR.matches(d)
    }

    /**
     * Автопоиск зоны показаний: кандидаты собираются со всех проходов (ML Kit по
     * оригиналу, инверсии и бинаризации + семисегментный декодер), затем выбирается
     * лучший. Приоритет «табло над этикеткой» теперь проверяется, а не угадывается:
     * кроп каждого ML Kit-кандидата прогоняется через семисегментный декодер —
     * настоящий ЖК-дисплей проходит проверку и получает большой бонус, напечатанная
     * строка этикетки её не проходит. Строки-этикетки («ГОСТ 31819.21-2012»,
     * «РОССИЯ», «230V 50Hz») и одиночные длинные числа (серийники, штрихкоды,
     * номера на наклейках) из поиска исключены вовсе. ПАТЧ 3: вето по словарю
     * этикеток режет строки вида «CE 102» (2 буквы не проходили старый порог).
     * Если ничего не нашлось — верхние две трети кадра.
     */
    suspend fun detectZone(src: Bitmap): android.graphics.Rect? = withContext(Dispatchers.IO) {
        val base = if (max(src.width, src.height) > 1600) {
            val k = 1600f / max(src.width, src.height)
            Bitmap.createScaledBitmap(
                src, (src.width * k).roundToInt(), (src.height * k).roundToInt(), true
            )
        } else src
        val cands = mutableListOf<Pair<android.graphics.Rect, Int>>() // зона + вес ML-кластера
        suspend fun addMl(bmp: Bitmap) {
            detectZoneOn(bmp)?.let { cands.add(it) }
        }
        addMl(base)
        addMl(invertedForZone(base))
        addMl(toBinary(base))
        sevenSegmentZone(base)?.let { cands.add(it to -1) }   // -1 = валидирован по построению
        sevenSegmentZone(toBinary(base))?.let { cands.add(it to -1) }
        if (cands.isEmpty()) {
            android.graphics.Rect(0, 0, base.width, (base.height * 0.66f).roundToInt())
        } else {
            cands.maxByOrNull { (r, ml) ->
                if (ml < 0) 100.0
                else ml * 10.0 + segDigitsOf(base, r) * 10.0
            }!!.first
        }
    }

    /** Сколько сегментных цифр находит декодер в кропе зоны — подтверждение LCD. */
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
                    // шум: слишком мелкий текст не участвует в поиске зоны
                    if (d.length < 3 || bb.height() < src.height * 0.015) return@forEach
                    // этикетка: много букв или служебное число (ГОСТ, серийник, год)
                    if (t.count { it.isLetter() } >= 3) return@forEach
                    // ПАТЧ 3: вето этикеточных строк — «CE 102» проходит старый
                    // буквенный фильтр, но ловится словарём
                    if (LABEL_LINE.containsMatchIn(t)) return@forEach
                    // серийник, штрихкод или номер на наклейке: одиночный токен из 7+ цифр.
                    // Показания не длиннее 6 разрядов, а Т1 и Т2 на дисплее всегда
                    // разделены пробелом, поэтому слипшееся длинное число — служебное
                    if (Regex("\\d{7,}").containsMatchIn(t)) return@forEach
                    if (isLabelNumber(d)) return@forEach
                    lines.add(DigitLine(bb, d.length))
                }
            }
            if (lines.isEmpty()) return@withContext null
            // кластеры: строки, близкие по вертикали (панель счётчика)
            lines.sortBy { it.rect.top }
            val clusters = mutableListOf<MutableList<DigitLine>>()
            lines.forEach { ln ->
                val cur = clusters.lastOrNull()
                val avgH = cur?.map { it.rect.height() }?.average() ?: 0.0
                if (cur != null &&
                    ln.rect.top - cur.last().rect.bottom < 1.2 * max(avgH, ln.rect.height().toDouble())
                ) {
                    cur.add(ln)
                } else {
                    clusters.add(mutableListOf(ln))
                }
            }
            val bestCluster = clusters.maxByOrNull { cl ->
                val digitSum = cl.sumOf { it.weight }
                val avgY = cl.map { (it.rect.top + it.rect.bottom) / 2.0 }.average() / src.height
                // выше в кадре — вероятнее дисплей показаний, а не служебная надпись внизу
                digitSum * (1.3 - avgY)
            } ?: return@withContext null
            var l = bestCluster.minOf { it.rect.left }
            var t = bestCluster.minOf { it.rect.top }
            var r = bestCluster.maxOf { it.rect.right }
            var b = bestCluster.maxOf { it.rect.bottom }
            // вес кластера: суммарное число цифр — качество ML-кандидата
            var weight = bestCluster.sumOf { it.weight }
            // защита от "всё фото в рамку": если кластер занял почти весь кадр — одна строка
            if ((r - l) > src.width * 0.85 || (b - t) > src.height * 0.85) {
                val single = bestCluster.maxByOrNull { it.weight } ?: return@withContext null
                l = single.rect.left
                t = single.rect.top
                r = single.rect.right
                b = single.rect.bottom
                weight = single.weight
            }
            val dw = ((r - l) * 0.15).roundToInt()
            val dh = ((b - t) * 0.60).roundToInt().coerceAtLeast(src.height / 17)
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

    /**
     * Геометрический резерв автозоны для LCD-дисплеев, где ML Kit не видит ничего.
     * Тот же путь, что у семисегментного декодера: локальная нормализация ->
     * порог Отсу -> чернила -> кластеры колонок -> ячейки. Зоной становится только
     * блок из 3-9 ячеек одинаковой высоты, каждая из которых разбирается в настоящую
     * цифру по маске сегментов. Печатный текст этикеток («ГОСТ 31819.21-2012»,
     * штрихкод) такой проверки не проходит: буквы дают неизвестные маски и блок
     * отбрасывается целиком.
     */
    private fun sevenSegmentZone(src: Bitmap): android.graphics.Rect? {
        return try {
            val w = src.width
            val h = src.height
            if (w < 40 || h < 30) return null
            // ПАТЧ 12: локальная нормализация подсветки перед растяжкой и Отсу
            val norm = try { localNorm(src, 0.15f) } catch (e: Exception) { src }
            val gray = toGrayscale(norm, invert = false)
            val thr = otsuThreshold(histogramOf(gray))
            val px = IntArray(w * h)
            gray.getPixels(px, 0, w, 0, 0, w, h)
            val ink = BooleanArray(w * h)
            var inkCount = 0
            for (i in px.indices) {
                ink[i] = Color.red(px[i]) <= thr
                if (ink[i]) inkCount++
            }
            // чернила — класс-меньшинство; светлые цифры на тёмном фоне инвертируются
            if (inkCount * 2 > w * h) {
                for (i in ink.indices) ink[i] = !ink[i]
                inkCount = w * h - inkCount
            }
            if (inkCount < 60) return null
            val colInk = IntArray(w)
            for (x in 0 until w) {
                for (y in 0 until h) {
                    if (ink[y * w + x]) colInk[x]++
                }
            }
            val colThr = max(1, h / 60)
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
            val maxH = cells.maxOf { it.y1 - it.y0 }
            // блок не может занимать почти весь кадр — это не цифры
            if (maxH > h * 0.8) return null
            val digitCells = cells.filter { it.y1 - it.y0 >= maxH * 0.55 }
            if (digitCells.size < 3 || digitCells.size > 9) return null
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
                frac(c, xa, xb, ya, yb) >= 0.28
            fun maskOf(c: SegCell): String? {
                if ((c.x1 - c.x0) < medW * 0.45) return "0110000" // узкий штрих — «1»
                val m = buildString {
                    append(if (isOn(c, 0.28, 0.72, 0.02, 0.26)) '1' else '0') // a
                    append(if (isOn(c, 0.66, 0.98, 0.10, 0.48)) '1' else '0') // b
                    append(if (isOn(c, 0.66, 0.98, 0.52, 0.90)) '1' else '0') // c
                    append(if (isOn(c, 0.28, 0.72, 0.74, 0.98)) '1' else '0') // d
                    append(if (isOn(c, 0.02, 0.34, 0.52, 0.90)) '1' else '0') // e
                    append(if (isOn(c, 0.02, 0.34, 0.10, 0.48)) '1' else '0') // f
                    append(if (isOn(c, 0.28, 0.72, 0.40, 0.60)) '1' else '0') // g
                }
                return if (SEG_MASKS.containsKey(m)) m else null
            }
            // оставляем только ячейки-настоящие цифры: буквы этикетки отсеются
            val valid = digitCells.mapNotNull { c ->
                maskOf(c)?.let { c }
            }
            if (valid.size < 3) return null
            val l = valid.minOf { it.x0 }
            val r = valid.maxOf { it.x1 }
            val t = valid.minOf { it.y0 }
            val b = valid.maxOf { it.y1 }
            val dw = ((r - l) * 0.15).roundToInt()
            val dh = ((b - t) * 0.60).roundToInt().coerceAtLeast(h / 17)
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

    /** Инвертированная копия: для механических счётчиков с белыми цифрами на тёмном фоне. */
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
}
