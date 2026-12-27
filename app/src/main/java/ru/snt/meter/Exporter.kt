package ru.snt.meter

import android.content.Context
import android.os.Environment
import java.io.File

/** Экспорт показаний в Excel (.xlsx): Участок | Тарифность | Т1 | Т2 | Сумма. */
object Exporter {

    data class ExportedFile(val file: File, val displayPath: String)

    fun export(c: Context, month: String?): ExportedFile? {
        val months = (if (month != null) listOf(month) else Repo.storedMonths(c).sorted())
            .filter { Repo.readingsForMonth(c, it).isNotEmpty() }
        if (months.isEmpty()) return null

        val rows = mutableListOf<List<Any?>>()
        rows.add(listOf("Участок", "Тарифность", "Т1", "Т2", "Сумма"))
        months.forEach { m ->
            Repo.readingsForMonth(c, m).forEach { r ->
                val tariffTxt = if (r.tariff == 2) "Двухтарифный" else "Однотарифный"
                val t1 = digits(r.t1)?.toLongOrNull()
                val t2 = digits(r.t2)?.toLongOrNull()
                val sum = digits(r.sum)?.toLongOrNull()
                    ?: if (r.tariff == 2 && t1 != null) t1 + (t2 ?: 0L) else t1
                rows.add(listOf(r.plot, tariffTxt, t1, if (r.tariff == 2) t2 else null, sum))
            }
        }

        // ширина столбца = максимальная длина значения в нём + запас
        val widths = (0 until rows[0].size).map { col ->
            val maxLen = rows.maxOfOrNull { row -> row.getOrNull(col)?.toString()?.length ?: 0 } ?: 0
            (maxLen + 3).coerceAtLeast(8).toDouble()
        }

        val monthForName = month ?: Months.current()
        val base = Months.exportName(monthForName) + ".xlsx"

        return saveToDownloads(c, base, rows, widths)
    }

    private fun digits(s: String?): String? {
        if (s == null) return null
        val d = s.filter { it.isDigit() }
        return if (d.isEmpty()) null else d
    }

    private fun saveToDownloads(c: Context, base: String, rows: List<List<Any?>>, widths: List<Double>): ExportedFile? {
        val cacheFile = File(c.cacheDir, base)
        XlsxWriter.write(cacheFile, rows, widths)
        if (cacheFile.length() == 0L) return null
        // Android не перезаписывает файл в «Загрузках», а кладёт рядом «…(1).xlsx»:
        // пользователь открывает старую пустую копию. Перед записью удаляем
        // все прежние файлы этого месяца, чтобы остался только свежий
        deleteOldCopies(c, base)
        return try {
            val cr = c.contentResolver
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, base)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE,
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return localOnly(cacheFile, base)
                cr.openOutputStream(uri)?.use { out -> cacheFile.inputStream().use { it.copyTo(out) } }
                    ?: return localOnly(cacheFile, base)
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
            // удалить не удалось (например, после переустановки приложения) — не критично
        }
    }
}
