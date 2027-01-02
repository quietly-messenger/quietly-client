package org.quietly.client.crypto

/**
 * The framing of the C interface (`ffi/V2.md` in quietly-crypto): every argument and result is a
 * length and that many bytes. What is inside the larger fields is the library's business alone.
 */
internal class FieldWriter {
    private var buffer = ByteArray(256)
    private var size = 0

    fun bytes(b: ByteArray?): FieldWriter {
        val n = b?.size ?: 0
        reserve(4 + n)
        number(n.toLong(), 4)
        b?.copyInto(buffer, size)
        size += n
        return this
    }

    fun text(s: String) = bytes(s.encodeToByteArray())
    fun u8(v: Int) = field(v.toLong(), 1)
    fun u16(v: Int) = field(v.toLong(), 2)
    fun u32(v: Long) = field(v, 4)
    fun u64(v: Long) = field(v, 8)
    fun flag(v: Boolean) = u8(if (v) 1 else 0)

    fun <T> list(items: List<T>, item: FieldWriter.(T) -> Unit): FieldWriter {
        val inner = FieldWriter()
        for (i in items) inner.item(i)
        return bytes(inner.toByteArray())
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size).also { buffer.fill(0) }

    private fun field(v: Long, width: Int): FieldWriter {
        reserve(4 + width)
        number(width.toLong(), 4)
        number(v, width)
        return this
    }

    private fun number(v: Long, width: Int) {
        for (i in width - 1 downTo 0) buffer[size++] = (v ushr (8 * i)).toByte()
    }

    private fun reserve(n: Int) {
        if (size + n <= buffer.size) return
        val old = buffer
        buffer = old.copyOf(maxOf(old.size * 2, size + n))
        old.fill(0)
    }
}

internal class FieldReader(private val data: ByteArray, private var at: Int = 0, private val end: Int = data.size) {
    val done: Boolean get() = at == end

    fun bytes(): ByteArray {
        val n = length()
        return data.copyOfRange(at, at + n).also { at += n }
    }

    fun text(): String = bytes().decodeToString(throwOnInvalidSequence = true)
    fun u8(): Int = number(1).toInt()
    fun u16(): Int = number(2).toInt()
    fun u32(): Long = number(4)
    fun u64(): Long = number(8)
    fun flag(): Boolean = u8() == 1

    fun <T> list(item: FieldReader.() -> T): List<T> {
        val n = length()
        val inner = FieldReader(data, at, at + n)
        at += n
        return buildList { while (!inner.done) add(inner.item()) }
    }

    /** A record is a field that contains fields. */
    fun <T> record(read: FieldReader.() -> T): T {
        val n = length()
        val inner = FieldReader(data, at, at + n)
        at += n
        return inner.read().also { check(inner.done) { "unexpected field" } }
    }

    private fun length(): Int {
        check(end - at >= 4) { "missing field" }
        val n = raw(4)
        check(n in 0..(end - at).toLong()) { "bad field length" }
        return n.toInt()
    }

    private fun number(width: Int): Long {
        check(length() == width) { "bad field size" }
        return raw(width)
    }

    private fun raw(width: Int): Long {
        var v = 0L
        repeat(width) { v = (v shl 8) or (data[at++].toLong() and 0xff) }
        return v
    }
}
