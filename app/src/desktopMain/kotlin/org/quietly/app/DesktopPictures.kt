package org.quietly.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.quietly.client.media.ThumbHash
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Skia, which also draws the whole app. */
object DesktopPictures : Pictures {
    override fun prepare(original: ByteArray): NewPhoto? {
        val photo = read(original) { w, h -> min(1f, Pictures.SEND_SIDE.toFloat() / max(w, h)) } ?: return null
        val jpeg = photo.encodeToData(EncodedImageFormat.JPEG, Pictures.QUALITY)?.bytes ?: return null
        val side = max(photo.width, photo.height)
        val small = scaled(photo, min(1f, 100f / side))
        val preview = scaled(photo, min(1f, 1600f / side))
        return NewPhoto(jpeg, photo.width, photo.height, ThumbHash.encode(ThumbHash.Pixels(small.width, small.height, pixels(small))), compose(preview))
    }

    override fun decode(bytes: ByteArray, minSide: Int): ImageBitmap? {
        Pictures.typeOf(bytes) ?: return null
        return read(bytes) { w, h -> min(min(1f, minSide.toFloat() / min(w, h)), Pictures.SHOW_SIDE.toFloat() / max(w, h)) }?.let(::compose)
    }

    override fun bitmap(width: Int, height: Int, argb: IntArray): ImageBitmap {
        val bytes = ByteArray(argb.size * 4)
        argb.forEachIndexed { i, c -> for (k in 0..3) bytes[i * 4 + k] = (c shr 8 * k).toByte() } // blue first
        return Bitmap().apply { installPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB), bytes, width * 4) }.asComposeImageBitmap()
    }

    /** Upright, on white and in sRGB. Null if it cannot be read or has too many pixels. */
    private fun read(bytes: ByteArray, scale: (Int, Int) -> Float): Image? {
        val bitmap = Bitmap()
        val origin: EncodedOrigin
        try {
            Data.makeFromBytes(bytes).use { data ->
                Codec.makeFromData(data).use { codec ->
                    if (codec.width.toLong() * codec.height > Pictures.MAX_PIXELS) return null
                    origin = codec.encodedOrigin
                    bitmap.allocPixels(ImageInfo(codec.width, codec.height, ColorType.N32, ColorAlphaType.PREMUL, ColorSpace.sRGB))
                    codec.readPixels(bitmap)
                }
            }
        } catch (e: RuntimeException) {
            return null // not a picture, or a damaged one
        }
        bitmap.setImmutable()
        val turned = origin.ordinal >= EncodedOrigin.LEFT_TOP.ordinal
        val (w, h) = if (turned) bitmap.height to bitmap.width else bitmap.width to bitmap.height
        val s = scale(w, h)
        val outW = max(1, (w * s).roundToInt())
        val outH = max(1, (h * s).roundToInt())
        return surface(outW, outH).use { surface ->
            surface.canvas.clear(0xFFFFFFFF.toInt())
            surface.canvas.scale(outW.toFloat() / w, outH.toFloat() / h)
            surface.canvas.concat(origin.toMatrix(bitmap.width, bitmap.height))
            val all = Rect.makeWH(bitmap.width.toFloat(), bitmap.height.toFloat())
            Image.makeFromBitmap(bitmap).use { surface.canvas.drawImageRect(it, all, all, MIPS, null, true) }
            surface.makeImageSnapshot()
        }.also { bitmap.close() }
    }

    private val MIPS = org.jetbrains.skia.FilterMipmap(org.jetbrains.skia.FilterMode.LINEAR, org.jetbrains.skia.MipmapMode.LINEAR)

    private fun surface(w: Int, h: Int) = Surface.makeRaster(ImageInfo(w, h, ColorType.N32, ColorAlphaType.OPAQUE, ColorSpace.sRGB))

    private fun Surface.drawn(image: Image) = canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(width.toFloat(), height.toFloat()), MIPS, null, true)

    private fun scaled(image: Image, s: Float): Image {
        if (s >= 1f) return image
        return surface(max(1, (image.width * s).roundToInt()), max(1, (image.height * s).roundToInt())).use {
            it.drawn(image)
            it.makeImageSnapshot()
        }
    }

    private fun compose(image: Image): ImageBitmap = Bitmap().apply {
        allocPixels(ImageInfo(image.width, image.height, ColorType.N32, ColorAlphaType.OPAQUE, ColorSpace.sRGB))
        image.readPixels(this)
        setImmutable()
    }.asComposeImageBitmap()

    private fun pixels(image: Image): IntArray {
        val info = ImageInfo(image.width, image.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB)
        val b = Bitmap().apply { allocPixels(info) }.also { image.readPixels(it) }.readPixels(info, image.width * 4)!!
        return IntArray(image.width * image.height) { i -> (255 shl 24) or ((b[4 * i + 2].toInt() and 255) shl 16) or ((b[4 * i + 1].toInt() and 255) shl 8) or (b[4 * i].toInt() and 255) }
    }
}
