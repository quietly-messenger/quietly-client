package org.quietly.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.quietly.app.core.QrMatrix

/** Always dark on white, because a camera has to read it. */
@Composable
fun Qr(code: QrMatrix?, modifier: Modifier = Modifier) = Box(
    modifier.layout { measurable, limits ->
        val side = minOf(limits.maxWidth * 7 / 10, 232.dp.roundToPx())
        val placed = measurable.measure(Constraints.fixed(side, side))
        layout(side, side) { placed.place(0, 0) }
    }.background(Color.White, RoundedCornerShape(24.dp))
        .border(1.dp, Q.c.line, RoundedCornerShape(24.dp)).padding(17.dp),
    Alignment.Center,
) {
    if (code == null) {
        Spinner()
    } else {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) { draw(code, Color(0xFF0B0B0A)) }
        Box(Modifier.background(Color.White, RoundedCornerShape(16.dp)).padding(5.dp)) { Mark(40.dp) }
    }
}

private fun DrawScope.draw(code: QrMatrix, color: Color) {
    fun edge(i: Int) = kotlin.math.round(size.width * i / code.size) // whole pixels, or seams show between the squares
    for (y in 0 until code.size) {
        var x = 0
        while (x < code.size) {
            if (!code[x, y]) {
                x++
                continue
            }
            val from = x
            while (x < code.size && code[x, y]) x++
            drawRect(color, Offset(edge(from), edge(y)), Size(edge(x) - edge(from), edge(y + 1) - edge(y)))
        }
    }
}
