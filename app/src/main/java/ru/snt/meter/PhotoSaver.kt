package ru.snt.meter

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File

/** Сохраняет фото в альбом галереи "Месяц Год" (Pictures/<Месяц Год>). */
object PhotoSaver {

    /**
     * Сохраняет снимок в альбом месяца. Имя задаёт вызывающий код,
     * например: "уч 5, Т1.jpg" / "уч 5, Т2.jpg" / "уч 5, Сумма.jpg".
     * Если такое имя в галерее уже есть — добавляется " (2)", " (3)" и так далее.
     * Возвращает итоговое имя файла или null при ошибке.
     */
    fun saveToAlbum(
        c: Context,
        source: File,
        month: String = Months.current(),
        baseName: String = "SNT_" + System.currentTimeMillis()
    ): String? {
        return try {
            val album = Months.albumName(month)
            val existing = HashSet<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                c.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
                    null, null, null
                )?.use { cursor ->
                    val col = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val n = cursor.getString(col)
                        if (n != null) existing.add(n.lowercase())
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_PICTURES
                    ),
                    album
                )
                dir.listFiles()?.forEach { existing.add(it.name.lowercase()) }
            }
            var name = baseName + ".jpg"
            var idx = 2
            while (name.lowercase() in existing) {
                name = baseName + " (" + idx + ").jpg"
                idx++
            }
            val cr = c.contentResolver
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + album)
                }
                val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                cr.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                    ?: return null
                name
            } else {
                // Android 7–9: нужен WRITE_EXTERNAL_STORAGE, запрашивается на экране съёмки
                @Suppress("DEPRECATION")
                val dir = File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_PICTURES
                    ),
                    album
                )
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, name)
                source.copyTo(f, overwrite = true)
                @Suppress("DEPRECATION")
                android.media.MediaScannerConnection.scanFile(c, arrayOf(f.absolutePath), arrayOf("image/jpeg"), null)
                name
            }
        } catch (e: Exception) {
            null
        }
    }
}
