package ru.snt.meter

import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import java.io.File

/**
 * Экспорт показаний в Excel (.xlsx):
 * Участок | Тарифность | Т1 | Т2 | Сумма | фото-кропы (колонки Т1 / Т2 / Сумма).
 * У однотарифного счётчика фото одно — попадает в колонку «Т1»;
 * если в месяце нет двухтарифных записей с двумя и более фото,
 * фото-колонка остаётся одна с заголовком «Т1».
 */
object Exporter {

    data class ExportedFile(val file: File, val displayPath: String)

    fun export(c: Context, month: String?): ExportedFile? {
        val months = (if (month != null) listOf(month) else Repo.storedMonths(c).sorted())
            .filter { Repo.readingsForMonth(c, it).isNotEmpty() }
        if (months.isEmpty()) return null

        // записи вместе с их кропами (файлы лежат в filesDir/months/<месяц>/)
        val perReading = mutableListOf<Pair<Reading, List<File>>>()
        months.forEach { m ->
            val dir = File(File(c.filesDir, "months"), m)
            Repo.readingsForMonth(c, m).forEach { r ->
                val crops = r.photos.filter { it.contains("crop") }
                    .map { File(dir, it) }.filter { it.exists() }
                perReading.add(r to crops)
            }
        }

        // метки фото-колонок: по шагу съёмки, а не «Фото 1/2/3».
        // Двухтарифный: кроп 0 -> Т1, кроп 1 -> Т2, кроп 2 -> Сумма.
        // Если ни у одной двухтарифной записи нет двух кропов — колонка одна («Т1»).
        val anyTwoPhoto = perReading.any { it.first.tariff == 2 && it.second.size > 1 }
        val photoLabels: List<String> = if (anyTwoPhoto) listOf("Т1", "Т2", "Сумма") else listOf("Т1")

        val rows = mutableListOf<List<Any?>>()
        val headers = mutableListOf<Any?>("Участок", "Тарифность", "Т1", "Т2", "Сумма")
        photoLabels.forEach { headers.add(it) }
        rows.add(headers)

        val images = mutableListOf<XlsxWriter.Img>()
        perReading.forEachIndexed { idx, pair ->
            val r = pair.first
            val crops = pair.second
            val tariffTxt = if (r.tariff == 2) "Двухтарифный" else "Однотарифный"
            val t1 = digits(r.t1)?.toLongOrNull()
            val t2 = digits(r.t2)?.toLongOrNull()
            val sum = digits(r.sum)?.toLongOrNull()
                ?: if (r.tariff == 2 && t1 != null) t1 + (t2 ?: 0L) else t1
            val rowVals = mutableListOf<Any?>(r.plot, tariffTxt, t1,
                if (r.tariff == 2) t2 else null, sum)
            for (i in photoLabels.indices) rowVals.add(null)
            rows.add(rowVals)

            val sheetRow = idx + 1 // строка в листе: 0 — шапка
            crops.forEachIndexed { k, f ->
                // кропы идут в порядке шагов съёмки; защита от лишних — последняя колонка
                val col = 5 + k.coerceAtMost(photoLabels.size - 1)
                val size = jpgSize(f)
                val w = 96
                val h = if (size.first > 0) (w * size.second / size.first).coerceIn(40, 200) else 72
                images.add(XlsxWriter.Img(f, col, sheetRow, w, h))
            }
        }

        // ширина столбца = максимальная длина значения в нём + запас
        val widths = (0 until rows[0].size).map { col ->
            val maxLen = rows.maxOfOrNull { row -> row.getOrNull(col)?.toString()?.length ?: 0 } ?: 0
            (maxLen + 3).coerceAtLeast(8).toDouble()
        }.toMutableList()
        for (i in photoLabels.indices) {
            if (5 + i < widths.size) widths[5 + i] = 14.0
        }

        val monthForName = month ?: Months.current()
        val base = Months.exportName(monthForName) + ".xlsx"

        return saveToDownloads(c, base, rows, widths, images)
    }

    /** Размер jpg по границам, без декодирования в память. */
    private fun jpgSize(f: File): Pair<Int, Int> = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        o.outWidth to o.outHeight
    } catch (e: Exception) {
        0 to 0
    }

    private fun digits(s: String?): String? {
        if (s == null) return null
        val d = s.filter { it.isDigit() }
        return if (d.isEmpty()) null else d
    }

    private fun saveToDownloads(
        c: Context, base: String,
        rows: List<List<Any?>>, widths: List<Double>,
        images: List<XlsxWriter.Img>
    ): ExportedFile? {
        val cacheFile = File(c.cacheDir, base)
        XlsxWriter.write(cacheFile, rows, widths, images)
        if (cacheFile.length() == 0L) return null

        return try {
            val cr = c.contentResolver
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val mime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

                // подчистим прежние копии этого месяца (в том числе пустые дубли «(1)»)
                deleteOldCopies(c, base)

                // если удалить не удалось — найдём существующий файл и перезапишем его на месте
                val existing: android.net.Uri? = cr.query(
                    collection,
                    arrayOf(android.provider.MediaStore.MediaColumns._ID),
                    android.provider.MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
                    arrayOf(base),
                    null
                )?.use { cur ->
                    if (cur.moveToFirst()) {
                        ContentUris.withAppendedId(collection, cur.getLong(0))
                    } else {
                        null
                    }
                }

                // новая запись создаётся скрытой (IS_PENDING): пустая заглушка
                // в «Загрузках» появиться не может, даже если копирование упадёт
                val uri: android.net.Uri = existing ?: run {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, base)
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                        put(android.provider.MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    cr.insert(collection, values)
                } ?: return localOnly(cacheFile, base)

                // копируем данные; "wt" — перезапись с обнулением длины
                val copied = try {
                    cr.openOutputStream(uri, "wt")?.use { out ->
                        cacheFile.inputStream().use { inp ->
                            inp.copyTo(out)
                            out.flush()
                        }
                        true
                    } ?: false
                } catch (e: Exception) {
                    false
                }

                if (!copied) {
                    // записать не удалось: убираем заглушку, чтобы в «Загрузках»
                    // не остался пустой файл
                    if (existing == null) {
                        try { cr.delete(uri, null, null) } catch (e: Exception) { }
                    }
                    return localOnly(cacheFile, base)
                }

                // файл записан — раскрываем его
                if (existing == null) {
                    try {
                        val done = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                        }
                        cr.update(uri, done, null, null)
                    } catch (e: Exception) { }
                }

                ExportedFile(cacheFile, "Загрузки/$base")
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val f = File(dir, base)
                cacheFile.copyTo(f, overwrite = true)
                ExportedFile(cacheFile, "Загрузки/$base")
            }
        } catch (e: Exception) {
            localOnly(cacheFile, base)
        }
    }

    private fun localOnly(f: File, base: String): ExportedFile =
        ExportedFile(f, "приложение/$base")

    /** Удаляет из «Загрузок» прежние файлы этого месяца: base и его дубликаты «(1)», «(2)». */
    private fun deleteOldCopies(c: Context, base: String) {
        try {
            val stem = base.removeSuffix(".xlsx")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val sel = android.provider.MediaStore.Downloads.DISPLAY_NAME + " LIKE ?"
                val args = arrayOf(stem + "%.xlsx")
                c.contentResolver.delete(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, sel, args
                )
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.listFiles()?.forEach { f ->
                    if (f.name.startsWith(stem) && f.name.endsWith(".xlsx")) f.delete()
                }
            }
        } catch (e: Exception) {
            // удалить не удалось (например, после переустановки приложения) —
            // в этом случае существующий файл будет перезаписан на месте
        }
    }
}
