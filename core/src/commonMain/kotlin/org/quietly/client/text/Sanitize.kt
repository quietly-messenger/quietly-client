package org.quietly.client.text

/**
 * Strips characters that can disguise text in a terminal or UI: C0/C1 controls (except
 * newline and tab when [keepNewlines]), DEL, bidirectional overrides and isolates, zero-width
 * and invisible formatting characters, line/paragraph separators and Unicode tag characters.
 */
fun sanitizeForDisplay(text: String, keepNewlines: Boolean = true): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAtCompat(i)
        val n = if (cp > 0xffff) 2 else 1
        val bad = (cp < 0x20 && !(keepNewlines && (cp == 0x0a || cp == 0x09))) ||
            cp in 0x7f..0x9f ||
            cp in 0x200b..0x200f || cp in 0x2028..0x202e || cp in 0x2060..0x206f ||
            cp == 0xfeff || cp == 0x061c || cp in 0xfff9..0xfffb ||
            cp in 0xe0000..0xe007f
        if (!bad) append(text, i, i + n)
        i += n
    }
}

private fun String.codePointAtCompat(i: Int): Int {
    val c = this[i]
    if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
        return ((c.code - 0xd800) shl 10) + (this[i + 1].code - 0xdc00) + 0x10000
    }
    return c.code
}
