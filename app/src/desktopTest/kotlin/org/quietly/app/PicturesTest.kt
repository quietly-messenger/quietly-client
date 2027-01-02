package org.quietly.app

import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.quietly.client.media.ThumbHash
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A picture that is red on the left and blue on the right. */
fun testPhoto(width: Int, height: Int, format: EncodedImageFormat = EncodedImageFormat.JPEG): ByteArray = Surface.makeRasterN32Premul(width, height).run {
    canvas.clear(Color.RED)
    canvas.drawRect(Rect.makeXYWH(width / 2f, 0f, width / 2f, height.toFloat()), Paint().apply { color = Color.BLUE })
    makeImageSnapshot().encodeToData(format, 90)!!.bytes
}

/** Adds the metadata of a camera: turned to the left, and a secret. */
fun withExif(jpeg: ByteArray, orientation: Int): ByteArray {
    val secret = "GPS 50.4501 30.5234 SERIAL-77".toByteArray()
    val tiff = ByteBuffer.allocate(8 + 2 + 12 + 4).put("MM".toByteArray()).putShort(42).putInt(8).putShort(1)
        .putShort(0x112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0).putInt(0).array()
    val body = "Exif\u0000\u0000".toByteArray() + tiff + secret
    return jpeg.copyOf(2) + byteArrayOf(0xff.toByte(), 0xe1.toByte(), (body.size + 2 shr 8).toByte(), (body.size + 2).toByte()) + body + jpeg.copyOfRange(2, jpeg.size)
}

class PicturesTest {
    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)

    @Test
    fun aPhotoLosesItsMetadataAndStandsUpright() {
        val original = withExif(testPhoto(3000, 2000), orientation = 6) // a quarter turn to the right is missing
        assertTrue(original.has("SERIAL-77"))
        val photo = assertNotNull(DesktopPictures.prepare(original))
        assertEquals(1365 to 2048, photo.width to photo.height)
        for (secret in listOf("SERIAL-77", "GPS", "Exif", "50.4501")) assertFalse(photo.jpeg.has(secret), secret)
        // Red was on the left and is now on top.
        val small = assertNotNull(ThumbHash.decode(photo.thumb))
        assertTrue(small.height > small.width)
        val (top, bottom) = small.argb[small.width * 2 + small.width / 2] to small.argb[small.width * (small.height - 3) + small.width / 2]
        assertTrue((top shr 16 and 255) > (top and 255) + 80, top.toString(16))
        assertTrue((bottom and 255) > (bottom shr 16 and 255) + 80, bottom.toString(16))
        val shown = assertNotNull(DesktopPictures.decode(photo.jpeg, 256))
        assertEquals(256, shown.width)
    }

    @Test
    fun smallPicturesStaySmall() {
        val photo = DesktopPictures.prepare(testPhoto(30, 20, EncodedImageFormat.PNG))!!
        assertEquals(30 to 20, photo.width to photo.height)
        assertEquals("image/jpeg", Pictures.typeOf(photo.jpeg))
        assertEquals(30, DesktopPictures.decode(photo.jpeg, 1024)!!.width)
    }

    @Test
    fun whatIsNoPictureIsRefused() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
        for (bad in listOf(ByteArray(0), ByteArray(100), svg, testPhoto(50, 50).copyOf(40), "GIF89a".toByteArray())) assertNull(DesktopPictures.decode(bad, 256))
        assertNull(DesktopPictures.prepare(ByteArray(1000) { 3 }))
        // Small as a file and far too large as a picture.
        val bomb = testPhoto(8000, 6400, EncodedImageFormat.PNG)
        assertTrue(bomb.size < 1_000_000)
        assertNull(DesktopPictures.decode(bomb, 256))
        assertNull(DesktopPictures.prepare(bomb))
    }

    @Test
    fun codesForScanning() {
        val bytes = ByteArray(65) { (it * 7).toByte() }
        val text = org.quietly.client.crypto.Encoding.b64url(bytes)
        val m = QrCodes.of(text)
        assertTrue(bytes.contentEquals(QrCodes.bytes(text)))
        assertNull(QrCodes.bytes("https://quietly.example"))
        // Read back from a picture of it, as a camera would.
        val scale = 6
        val side = (m.size + 8) * scale
        val pixels = IntArray(side * side) { i -> (i % side / scale - 4 to i / side / scale - 4).let { (x, y) -> if (x in 0 until m.size && y in 0 until m.size && m[x, y]) 0 else 0xffffff } }
        val picture = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(side, side, pixels)))
        assertEquals(text, com.google.zxing.qrcode.QRCodeReader().decode(picture).text)
        val c = Codes.Contact("quietly.example", "denys_p", ByteArray(32) { it.toByte() })
        val read = assertNotNull(Codes.contact(Codes.contact(c)))
        assertEquals(c.server to c.username, read.server to read.username)
        assertTrue(c.fingerprint.contentEquals(read.fingerprint))
        for (bad in listOf("", "quietly-contact:a/b#c", "https://quietly.example", "quietly-contact:a/denys_p#" + "A".repeat(44))) assertNull(Codes.contact(bad))
        assertEquals("family.example", Codes.invite("quietly-invite:family.example#7qk4-m2xd")!!.server)
        assertEquals("7QK4M2XD", Codes.invite("quietly-invite:family.example#7qk4-m2xd")!!.code)
        assertNull(Codes.invite("quietly-invite:a/b#x"))
    }

    @Test
    fun suggestedPassphrases() {
        for (english in listOf(true, false)) {
            val words = Words.list(english)
            assertEquals(7776, words.toSet().size)
            assertTrue(words.all { it.length in 4..8 })
            assertEquals(6, Words.passphrase(english, java.security.SecureRandom().let { r -> kotlin.random.Random(r.nextLong()) }).split(' ').size)
        }
    }
}
