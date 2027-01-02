package org.quietly.app.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import org.quietly.app.core.MessageStatus

private fun tick(w: Int, h: Int, path: String) =
    ImageVector.Builder(defaultWidth = w.dp, defaultHeight = h.dp, viewportWidth = w.toFloat(), viewportHeight = h.toFloat()).addPath(
        addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

private val waiting = tick(13, 13, "M11.5 6.5A5 5 0 1 1 1.5 6.5A5 5 0 1 1 11.5 6.5M6.5 3.8v2.9l1.9 1.2")
private val sent = tick(13, 11, "M1.5 6 4.6 9 11.3 1.8")
private val delivered = tick(18, 11, "M1.5 6 4.6 9 11.3 1.8M8.6 8.1l.9.9 6.9-7.2")
private val failed = tick(13, 13, "M11.7 6.5A5.2 5.2 0 1 1 1.3 6.5A5.2 5.2 0 1 1 11.7 6.5M6.5 3.6v3.3M6.5 9.2v.1")

fun tickOf(status: MessageStatus): ImageVector? = when (status) {
    MessageStatus.NONE -> null
    MessageStatus.WAITING, MessageStatus.SENDING -> waiting
    MessageStatus.SENT -> sent
    MessageStatus.DELIVERED -> delivered
    MessageStatus.FAILED -> failed
}

@Composable
fun Tick(status: MessageStatus, color: Color, modifier: Modifier = Modifier) {
    tickOf(status)?.let { Image(it, null, modifier, colorFilter = ColorFilter.tint(if (status == MessageStatus.FAILED) Q.c.error else color)) }
}

fun Strings.statusName(status: MessageStatus) = when (status) {
    MessageStatus.NONE -> ""
    MessageStatus.WAITING -> statusWaiting
    MessageStatus.SENDING -> statusSending
    MessageStatus.SENT -> statusSent
    MessageStatus.DELIVERED -> statusDelivered
    MessageStatus.FAILED -> statusFailed
}
