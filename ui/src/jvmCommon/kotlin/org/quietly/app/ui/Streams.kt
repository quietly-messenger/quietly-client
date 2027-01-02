package org.quietly.app.ui

import java.io.InputStream

/** More than can be sent. Reading a file stops there. */
private const val ENOUGH = 101L * 1024 * 1024

internal fun InputStream.pieces(take: (ByteArray) -> Unit) {
    var size = 0L
    while (size < ENOUGH) {
        val part = ByteArray(128 * 1024)
        val n = read(part)
        if (n < 0) return
        size += n
        take(if (n == part.size) part else part.copyOf(n))
    }
}
