package org.quietly.client.media

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThumbHashTest {
    private fun picture(w: Int, h: Int, f: (Int, Int) -> Int) = ThumbHash.Pixels(w, h, IntArray(w * h) { (255 shl 24) or f(it % w, it / w) })

    @Test
    fun aGradientComesBackInTheRightPlaces() {
        // Red on the left, blue on the right.
        val hash = ThumbHash.encode(picture(100, 75) { x, _ -> ((255 - x * 2) shl 16) or (x * 2) })
        assertTrue(hash.size in 6..ThumbHash.MAX_BYTES, "${hash.size}")
        val small = assertNotNull(ThumbHash.decode(hash))
        assertEquals(32, small.width)
        assertTrue(small.height in 18..30, "${small.height}")
        fun red(x: Int) = small.argb[small.height / 2 * small.width + x] shr 16 and 255
        fun blue(x: Int) = small.argb[small.height / 2 * small.width + x] and 255
        assertTrue(red(2) > 180 && blue(2) < 90 && red(29) < 110 && blue(29) > 150, "${red(2)} ${blue(2)} ${red(29)} ${blue(29)}")
    }

    @Test
    fun oneColourStaysThatColour() {
        for (colour in listOf(0x000000, 0xffffff, 0x3a7d44, 0xc0392b)) {
            val small = ThumbHash.decode(ThumbHash.encode(picture(40, 60) { _, _ -> colour }))!!
            val got = small.argb[small.argb.size / 2]
            for (shift in listOf(0, 8, 16)) assertTrue(abs((got shr shift and 255) - (colour shr shift and 255)) <= 8, "${colour.toString(16)} became ${got.toString(16)}")
        }
    }

    @Test
    fun anythingMayArriveHere() {
        for (size in 0..40) for (fill in listOf(0, 0x55, 0xff)) {
            val out = ThumbHash.decode(ByteArray(size) { fill.toByte() }) ?: continue
            assertTrue(out.width in 1..32 && out.height in 1..32 && out.argb.size == out.width * out.height)
        }
        assertNull(ThumbHash.decode(ByteArray(4)))
        assertNull(ThumbHash.decode(ByteArray(33)))
    }

    @Test
    fun narrowPictures() {
        for ((w, h) in listOf(1 to 1, 100 to 1, 1 to 100, 100 to 3)) assertNotNull(ThumbHash.decode(ThumbHash.encode(picture(w, h) { x, y -> x * 3 + y })))
    }
}
