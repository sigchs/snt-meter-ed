package ru.snt.meter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File

object ImageUtils {
    private const val TAG = "ImageUtils"
    private const val MAX_DIM = 1600

    /** Копирует выбранное из галереи фото во временный файл в кэше приложения. */
    fun copyUriToCache(c: Context, uri: Uri): File? {
        return try {
            val f = File(c.cacheDir, "pick_${System.currentTimeMillis()}.jpg")
            c.contentResolver.openInputStream(uri)?.use { input ->
                f.outputStream().use { input.copyTo(it) }
            } ?: return null
            if (f.length() == 0L) { f.delete(); null } else f
        } catch (e: Exception) {
            Log.w(TAG, "copy failed", e)
            null
        }
    }

    /** Декодирует файл с учётом поворота EXIF и уменьшением до MAX_DIM. */
    fun decodeDownscaled(file: File): android.graphics.Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var sample = 1
            var w = opts.outWidth
            var h = opts.outHeight
            while (w > MAX_DIM || h > MAX_DIM) {
                sample *= 2
                w /= 2
                h /= 2
            }
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = BitmapFactory.decodeFile(file.absolutePath, o2) ?: return null
            bmp = applyExif(file.absolutePath, bmp)
            bmp
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "OOM decode", e)
            null
        } catch (e: Exception) {
            Log.w(TAG, "decode failed", e)
            null
        }
    }

    private fun applyExif(path: String, bmp: Bitmap): Bitmap {
        return try {
            val exif = ExifInterface(path)
            val rot = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rot != 0f) {
                val m = Matrix().apply { postRotate(rot) }
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            } else bmp
        } catch (e: Exception) {
            bmp
        }
    }

    /** Обрезка прямоугольником (координаты в пикселях исходного bitmap). */
    fun cropBitmap(src: Bitmap, rect: android.graphics.Rect): Bitmap {
        val l = rect.left.coerceIn(0, src.width - 1)
        val t = rect.top.coerceIn(0, src.height - 1)
        val r = rect.right.coerceIn(l + 1, src.width)
        val b = rect.bottom.coerceIn(t + 1, src.height)
        return Bitmap.createBitmap(src, l, t, r - l, b - t)
    }
}
