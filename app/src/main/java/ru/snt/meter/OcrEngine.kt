OKENS) return true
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

        // ПАТЧ AX: если сработал redTrim (барабан) — зона по строке цифр до красной границы,
        // без шапки и шильдика.
        redTrim(base)?.let { trimmed ->
            val bandTop = (trimmed.height * 0.20f).roundToInt()
            val bandBottom = (trimmed.height * 0.80f).roundToInt()
            return@withContext android.graphics.Rect(0, bandTop, trimmed.width, bandBottom)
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
            cands.maxByOrNull { (r, ml) ->
                val digits = segDigitsOf(base, r)
                val noisy = isLabelRect(base, r)
                if (ml < 0) 100.0 + digits * 10.0 - (if (noisy) 50.0 else 0.0)
                else ml * 10.0 + digits * 10.0 - (if (noisy) 50.0 else 0.0)
            }!!.first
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
                if (cur != null &&
                    ln.rect.top - cur.last().rect.bottom < 1.2 * max(avgH, ln.rect.height().toDouble())
                ) {
                    cur.add(ln)
                } else {
                    clusters.add(mutableListOf(ln))
                }
            }
            // ПАТЧ AU: строки с буквами штрафуются — верхняя «ЭНЕРГОМЕРА»/«Меркурий» не попадает в кластер
            val bestCluster = clusters
                .maxByOrNull { cl ->
                    val digitSum = cl.sumOf { it.weight }
                    val letterPenalty = cl.count { it.text.any { c -> c.isLetter() } } * 3
                    val avgY = cl.map { (it.rect.top + it.rect.bottom) / 2.0 }.average() / src.height
                    (digitSum - letterPenalty) * (1.3 - avgY)
                } ?: return@withContext null
            var l = bestCluster.minOf { it.rect.left }
            var t = bestCluster.minOf { it.rect.top }
            var r = bestCluster.maxOf { it.rect.right }
            var b = bestCluster.maxOf { it.rect.bottom }
            var weight = bestCluster.sumOf { it.weight }
            if ((r - l) > src.width * 0.85 || (b - t) > src.height * 0.85) {
                val single = bestCluster.maxByOrNull { it.weight } ?: return@withContext null
                l = single.rect.left
                t = single.rect.top
                r = single.rect.right
                b = single.rect.bottom
                weight = single.weight
            }
            val dw = ((r - l) * 0.15).roundToInt()
            val dhTop = ((b - t) * 0.35).roundToInt().coerceAtLeast(src.height / 25)
            val dhBottom = ((b - t) * 0.15).roundToInt().coerceAtLeast(src.height / 40)
            android.graphics.Rect(
                max(0, l - dw),
                max(0, t - dhTop),
                min(src.width, r + dw),
                min(src.height, b + dhBottom)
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
            val greenless = try { greenBgTrim(src) } catch (e: Exception) { src }
            val norm = try { localNorm(greenless, 0.15f) } catch (e: Exception) { greenless }
            val gray = toGrayscale(norm, invert = false)
            val thr = segmentThreshold(histogramOf(gray))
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
            if (maxH > h * 0.92) return null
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
