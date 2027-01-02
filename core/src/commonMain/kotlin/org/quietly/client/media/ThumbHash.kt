package org.quietly.client.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A photo in about 25 bytes: enough for a blur in the right colours and shape while the real one is not here.
 * The format is ThumbHash, https://evanw.github.io/thumbhash/, for pictures without transparency.
 */
object ThumbHash {
    const val MAX_BYTES = 32

    /** Pixels are `0xAARRGGBB`, row by row, at most 100 on a side. */
    class Pixels(val width: Int, val height: Int, val argb: IntArray)

    private class Channel(val dc: Double, val ac: DoubleArray, val scale: Double)

    fun encode(image: Pixels): ByteArray {
        val w = image.width
        val h = image.height
        require(w in 1..100 && h in 1..100 && image.argb.size == w * h)
        val l = DoubleArray(w * h)
        val p = DoubleArray(w * h)
        val q = DoubleArray(w * h)
        for (i in image.argb.indices) {
            val c = image.argb[i]
            val r = (c shr 16 and 255) / 255.0
            val g = (c shr 8 and 255) / 255.0
            val b = (c and 255) / 255.0
            l[i] = (r + g + b) / 3
            p[i] = (r + g) / 2 - b
            q[i] = r - g
        }
        val lx = max(1, (7.0 * w / max(w, h)).roundToInt())
        val ly = max(1, (7.0 * h / max(w, h)).roundToInt())
        val light = channel(l, w, h, max(3, lx), max(3, ly))
        val yellow = channel(p, w, h, 3, 3)
        val red = channel(q, w, h, 3, 3)
        val wide = w > h
        val head = (63 * light.dc).roundToInt() or ((31.5 + 31.5 * yellow.dc).roundToInt() shl 6) or ((31.5 + 31.5 * red.dc).roundToInt() shl 12) or
            ((31 * light.scale).roundToInt() shl 18)
        val tail = (if (wide) ly else lx) or ((63 * yellow.scale).roundToInt() shl 3) or ((63 * red.scale).roundToInt() shl 9) or (if (wide) 1 shl 15 else 0)
        val ac = light.ac + yellow.ac + red.ac
        val out = ByteArray(5 + (ac.size + 1) / 2)
        for (i in 0..2) out[i] = (head shr 8 * i).toByte()
        for (i in 0..1) out[3 + i] = (tail shr 8 * i).toByte()
        ac.forEachIndexed { i, f -> out[5 + i / 2] = (out[5 + i / 2].toInt() or ((15 * f).roundToInt() shl 4 * (i and 1))).toByte() }
        return out
    }

    private fun channel(c: DoubleArray, w: Int, h: Int, nx: Int, ny: Int): Channel {
        var dc = 0.0
        val ac = ArrayList<Double>()
        var scale = 0.0
        for (cy in 0 until ny) {
            var cx = 0
            while (cx * ny < nx * (ny - cy)) {
                var f = 0.0
                for (y in 0 until h) {
                    val fy = cos(PI / h * cy * (y + 0.5))
                    for (x in 0 until w) f += c[x + y * w] * cos(PI / w * cx * (x + 0.5)) * fy
                }
                f /= w * h
                if (cx > 0 || cy > 0) {
                    ac += f
                    scale = max(scale, abs(f))
                } else {
                    dc = f
                }
                cx++
            }
        }
        return Channel(dc, DoubleArray(ac.size) { if (scale > 0) 0.5 + 0.5 / scale * ac[it] else 0.0 }, scale)
    }

    /** At most 32 pixels on a side. Null for bytes that are no ThumbHash, since anybody can send some. */
    fun decode(hash: ByteArray): Pixels? {
        if (hash.size !in 5..MAX_BYTES) return null
        fun at(i: Int) = hash[i].toInt() and 255
        val head = at(0) or (at(1) shl 8) or (at(2) shl 16)
        val tail = at(3) or (at(4) shl 8)
        val alpha = head shr 23 != 0
        val wide = tail shr 15 != 0
        val most = if (alpha) 5 else 7
        val lx = max(3, if (wide) most else tail and 7)
        val ly = max(3, if (wide) tail and 7 else most)
        val start = if (alpha) 6 else 5
        val count = terms(lx, ly) + 2 * terms(3, 3) + if (alpha) terms(5, 5) else 0
        if (hash.size < start + (count + 1) / 2) return null
        var n = 0
        fun ac(nx: Int, ny: Int, scale: Double) = DoubleArray(terms(nx, ny)) {
            val v = at(start + n / 2) shr 4 * (n and 1) and 15
            n++
            (v / 7.5 - 1) * scale
        }
        val light = ac(lx, ly, (head shr 18 and 31) / 31.0)
        val yellow = ac(3, 3, (tail shr 3 and 63) / 63.0 * 1.25)
        val red = ac(3, 3, (tail shr 9 and 63) / 63.0 * 1.25)
        val ratio = lx.toDouble() / ly
        val w = (if (ratio > 1) 32.0 else 32 * ratio).roundToInt()
        val h = (if (ratio > 1) 32 / ratio else 32.0).roundToInt()
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val l = (head and 63) / 63.0 + wave(light, lx, ly, x, y, w, h)
                val p = (head shr 6 and 63) / 31.5 - 1 + wave(yellow, 3, 3, x, y, w, h)
                val q = (head shr 12 and 63) / 31.5 - 1 + wave(red, 3, 3, x, y, w, h)
                val b = l - 2.0 / 3 * p
                val r = (3 * l - b + q) / 2
                out[x + y * w] = (255 shl 24) or (byte(r) shl 16) or (byte(r - q) shl 8) or byte(b)
            }
        }
        return Pixels(w, h, out)
    }

    private fun byte(v: Double) = (v * 255).roundToInt().coerceIn(0, 255)

    private fun terms(nx: Int, ny: Int): Int {
        var n = -1
        for (cy in 0 until ny) {
            var cx = 0
            while (cx * ny < nx * (ny - cy)) {
                n++
                cx++
            }
        }
        return n
    }

    private fun wave(ac: DoubleArray, nx: Int, ny: Int, x: Int, y: Int, w: Int, h: Int): Double {
        var sum = 0.0
        var i = 0
        for (cy in 0 until ny) {
            val fy = cos(PI / h * (y + 0.5) * cy) * 2
            var cx = if (cy > 0) 0 else 1
            while (cx * ny < nx * (ny - cy)) {
                sum += ac[i++] * cos(PI / w * (x + 0.5) * cx) * fy
                cx++
            }
        }
        return sum
    }
}
