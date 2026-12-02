package `in`.unsigned.keyboard.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory

data class ThemeData(val id: String, val dark: Boolean, val colors: Map<String, Int>, val border: Float,
                     val image: ByteArray?, val brightness: Float)

/** Decode only bounded raster content; editor re-encoding strips source metadata. */
internal fun decodeThemeImage(bytes: ByteArray): Bitmap {
    require(bytes.size <= 8 * 1024 * 1024)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384 && bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000)
    var sample = 1
    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
    return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }))
}
