package org.quietly.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.quietly.client.media.ThumbHash
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object AndroidPictures : Pictures {
    override fun prepare(original: ByteArray): NewPhoto? {
        val photo = read(original) { w, h -> min(1f, Pictures.SEND_SIDE.toFloat() / max(w, h)) } ?: return null
        // A new file with nothing but the pixels: no place, no time, no model of the camera.
        val jpeg = ByteArrayOutputStream().also { if (!photo.compress(Bitmap.CompressFormat.JPEG, Pictures.QUALITY, it)) return null }.toByteArray()
        val side = max(photo.width, photo.height)
        val small = drawn(photo, Matrix(), photo.width, photo.height, min(1f, 100f / side))
        val argb = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        val preview = drawn(photo, Matrix(), photo.width, photo.height, min(1f, 1600f / side))
        return NewPhoto(jpeg, photo.width, photo.height, ThumbHash.encode(ThumbHash.Pixels(small.width, small.height, argb)), preview.asImageBitmap())
    }

    override fun decode(bytes: ByteArray, minSide: Int): ImageBitmap? {
        Pictures.typeOf(bytes) ?: return null
        return read(bytes) { w, h -> min(min(1f, minSide.toFloat() / min(w, h)), Pictures.SHOW_SIDE.toFloat() / max(w, h)) }?.asImageBitmap()
    }

    override fun bitmap(width: Int, height: Int, argb: IntArray): ImageBitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

    /** Upright, on white and in sRGB. Null if it cannot be read or has too many pixels. */
    private fun read(bytes: ByteArray, scale: (Int, Int) -> Float): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val (rawW, rawH) = o.outWidth to o.outHeight
        if (rawW <= 0 || rawH <= 0 || rawW.toLong() * rawH > Pictures.MAX_PIXELS) return null
        // The decoder for HEIC and AVIF has turned the picture already.
        val turn = if (o.outMimeType in setOf("image/heif", "image/heic", "image/avif")) 1 else orientation(bytes)
        val (w, h) = if (turn >= 5) rawH to rawW else rawW to rawH
        val s = scale(w, h)
        o.inJustDecodeBounds = false
        o.inPreferredConfig = Bitmap.Config.ARGB_8888
        o.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        o.inSampleSize = generateSequence(1) { it * 2 }.last { it == 1 || it * s <= 1f && it <= 16 }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: return null
        val upright = Matrix().apply {
            setScale(rawW.toFloat() / raw.width, rawH.toFloat() / raw.height)
            postConcat(turned(turn, rawW.toFloat(), rawH.toFloat()))
        }
        drawn(raw, upright, w, h, s)
    } catch (e: RuntimeException) {
        null // a damaged picture
    }

    private fun orientation(bytes: ByteArray) = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1).takeIf { it in 1..8 } ?: 1
    } catch (e: IOException) {
        1
    }

    /** What the eight values of EXIF mean, for a picture of [w] by [h]. */
    internal fun turned(orientation: Int, w: Float, h: Float) = Matrix().apply {
        val m = when (orientation) {
            2 -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)
            3 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)
            4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)
            5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)
            6 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)
            7 -> floatArrayOf(0f, -1f, h, -1f, 0f, w)
            8 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)
            else -> return@apply
        }
        setValues(m + floatArrayOf(0f, 0f, 1f))
    }

    private fun drawn(from: Bitmap, upright: Matrix, w: Int, h: Int, scale: Float): Bitmap {
        val outW = max(1, (w * scale).roundToInt())
        val outH = max(1, (h * scale).roundToInt())
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val m = Matrix(upright).apply { postScale(outW.toFloat() / w, outH.toFloat() / h) }
        Canvas(out).run {
            drawColor(Color.WHITE)
            drawBitmap(from, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        }
        return out
    }
}
