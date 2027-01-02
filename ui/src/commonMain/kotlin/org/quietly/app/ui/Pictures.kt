package org.quietly.app.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import org.quietly.app.core.AppCore
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState

/** The picture at about the size in which it is shown, or its blurred preview until that is ready. */
@Composable
fun AppCore.thumb(photo: PhotoItem, size: Dp): ImageBitmap? {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val image by produceState(blurred(photo), photo.id, photo.state, px) {
        if (photo.state == PhotoState.READY) picture(photo, px)?.let { value = it }
    }
    return image
}

/** The shadow of things that lie on top of the page. */
@Composable
fun Modifier.floating(shape: Shape): Modifier {
    val dark = Q.c.dark
    val color = if (dark) Color.Black else Color(0xFF141208)
    return this
        .dropShadow(shape, Shadow(radius = 2.dp, color = color, offset = DpOffset(0.dp, 1.dp), alpha = if (dark) .5f else .10f))
        .dropShadow(shape, Shadow(radius = if (dark) 24.dp else 20.dp, color = color, offset = DpOffset(0.dp, if (dark) 8.dp else 6.dp), alpha = if (dark) .45f else .12f))
}

/** A photo in its place. The preview of one that is not here yet is very small, so it is enlarged smoothly. */
@Composable
fun Picture(core: AppCore, photo: PhotoItem, size: Dp, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    core.thumb(photo, size)?.let { Image(it, null, modifier, contentScale = scale, filterQuality = if (photo.state == PhotoState.READY) FilterQuality.Medium else FilterQuality.High) }
}
