package org.quietly.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quietly.app.core.Stage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Red, green, blue and black, from the top left to the bottom right, as somebody should see it. */
    private fun picture(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        val c = Canvas(this)
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.BLACK).forEachIndexed { i, colour ->
            val (x, y) = i % 2 * w / 2f to i / 2 * h / 2f
            c.drawRect(x, y, x + w / 2f, y + h / 2f, Paint().apply { color = colour })
        }
    }

    private fun Bitmap.corner(i: Int): Int = getPixel(if (i % 2 == 0) width / 4 else width * 3 / 4, if (i < 2) height / 4 else height * 3 / 4).let { p ->
        val (r, g, b) = Triple(Color.red(p), Color.green(p), Color.blue(p))
        when {
            r > 180 && g < 90 && b < 90 -> Color.RED
            g > 180 && r < 90 && b < 90 -> Color.GREEN
            b > 180 && r < 90 && g < 90 -> Color.BLUE
            r + g + b < 120 -> Color.BLACK
            else -> p
        }
    }

    private fun jpeg(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()

    private fun withExif(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = ByteBuffer.allocate(26).put("MM".toByteArray()).putShort(42).putInt(8).putShort(1)
            .putShort(0x112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0).putInt(0).array()
        val body = "Exif\u0000\u0000".toByteArray() + tiff + "SERIAL-77".toByteArray()
        return jpeg.copyOf(2) + byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0, (body.size + 2).toByte()) + body + jpeg.copyOfRange(2, jpeg.size)
    }

    @Test(timeout = 120_000)
    fun allOrientationsStandUprightAndNothingElseRemains() {
        val upright = picture(1200, 800)
        for (o in 1..8) {
            // What a camera writes that is held so that the picture needs the turn [o] to stand upright.
            val stored = if (o == 1) upright else {
                val undo = android.graphics.Matrix().also { AndroidPictures.turned(o, if (o >= 5) 800f else 1200f, if (o >= 5) 1200f else 800f).invert(it) }
                Bitmap.createBitmap(if (o >= 5) 800 else 1200, if (o >= 5) 1200 else 800, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(upright, undo, null) }
            }
            val file = withExif(jpeg(stored), o)
            val p = AndroidPictures.prepare(file)
            assertNotNull("$o", p)
            assertEquals("$o", 1200 to 800, p!!.width to p.height)
            val shown = AndroidPictures.decode(p.jpeg, 4096)!!.asAndroidBitmap()
            assertEquals("$o", listOf(Color.RED, Color.GREEN, Color.BLUE, Color.BLACK), (0..3).map { shown.corner(it) })
            assertFalse(String(p.jpeg, Charsets.ISO_8859_1).contains("SERIAL-77"))
        }
        // Against the definition of the values: 6 needs a quarter turn clockwise, so what is stored on the left is on top.
        val turned = AndroidPictures.turned(6, 1200f, 800f)
        val at = floatArrayOf(0f, 800f).also { turned.mapPoints(it) } // the bottom left
        assertArrayEquals(floatArrayOf(0f, 0f), at, 0.01f) // becomes the top left
    }

    @Test(timeout = 120_000)
    fun sizesAndRefusals() {
        val big = AndroidPictures.prepare(jpeg(picture(5000, 2500)))!!
        assertEquals(2048 to 1024, big.width to big.height)
        assertEquals(512, AndroidPictures.decode(big.jpeg, 512)!!.height)
        val clear = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertEquals(Color.WHITE, AndroidPictures.decode(clear, 256)!!.asAndroidBitmap().getPixel(3, 3))
        for (bad in listOf(ByteArray(0), ByteArray(100) { 7 }, jpeg(picture(60, 60)).copyOf(30), "GIF89a".toByteArray())) {
            assertNull(AndroidPictures.decode(bad, 256))
            assertNull(AndroidPictures.prepare(bad))
        }
        val bomb = ByteArrayOutputStream().also { Bitmap.createBitmap(8000, 6400, Bitmap.Config.ALPHA_8).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertNull(AndroidPictures.decode(bomb, 256))
    }

    @Test(timeout = 120_000)
    fun theSmallFileIsReadableOnlyHere() {
        val device = AndroidDevice(context)
        val sealed = device.seal("server and token".toByteArray())
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("token"))
        assertArrayEquals("server and token".toByteArray(), device.unseal(sealed))
        sealed[20] = (sealed[20] + 1).toByte()
        assertNull(device.unseal(sealed))
        assertNull(device.unseal(ByteArray(3)))
    }

    @Test(timeout = 120_000)
    fun theAppStartsWithoutAnAccountAndWithoutAConnection() {
        val core = context.quietly.core
        val end = System.currentTimeMillis() + 60_000
        while (core.stage.value == Stage.Starting && System.currentTimeMillis() < end) Thread.sleep(50)
        assertEquals(Stage.Welcome, core.stage.value)
        assertFalse(core.waking.ownConnection)
        assertTrue(context.noBackupFilesDir.resolve("quietly").list().isNullOrEmpty())
    }
}
