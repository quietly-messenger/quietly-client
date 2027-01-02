package org.quietly.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.quietly.app.core.QrMatrix

/** Codes that are shown. Bytes travel as Latin-1, one character for each. */
object QrCodes {
    val format = BarcodeFormat.QR_CODE

    fun of(text: String): QrMatrix {
        // The logo covers a few squares in the middle, so a quarter of them may be unreadable.
        val m = Encoder.encode(text, ErrorCorrectionLevel.Q, mapOf(EncodeHintType.CHARACTER_SET to "ISO-8859-1")).matrix
        return QrMatrix(m.width, BooleanArray(m.width * m.height) { m.get(it % m.width, it / m.width).toInt() == 1 })
    }

    fun of(bytes: ByteArray) = of(String(bytes, Charsets.ISO_8859_1))

    /** Null if the scanned text cannot have been bytes. */
    fun bytes(text: String): ByteArray? = if (text.any { it.code > 255 }) null else text.toByteArray(Charsets.ISO_8859_1)
}
