package org.quietly.app

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.quietly.app.core.QrMatrix
import org.quietly.client.crypto.Encoding

/** Codes that are shown. They hold plain text, because many scanners damage raw bytes (PROTOCOL.md §3.4). */
object QrCodes {
    fun of(text: String): QrMatrix {
        // The logo covers a few squares in the middle, so a quarter of them may be unreadable.
        val m = Encoder.encode(text, ErrorCorrectionLevel.Q).matrix
        return QrMatrix(m.width, BooleanArray(m.width * m.height) { m.get(it % m.width, it / m.width).toInt() == 1 })
    }

    /** Null if this is not the text of bytes. */
    fun bytes(text: String): ByteArray? = try {
        Encoding.fromB64url(text)
    } catch (e: IllegalArgumentException) {
        null
    }
}
