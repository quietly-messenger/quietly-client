package org.quietly.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Space taken by the status bar on top and by the gesture bar or the keyboard at the bottom. */
data class Bars(val top: Dp = 0.dp, val bottom: Dp = 0.dp)

val LocalBars = compositionLocalOf { Bars() }

/** Off in screenshots, which have to be the same every time. */
val LocalMotion = compositionLocalOf { true }

/** A back gesture under way. */
@Stable
class BackGesture {
    var active by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var fromLeft by mutableStateOf(true)
}

/** Shows the top page of a column. Going on slides in from the right, going back shows what was below. */
@Composable
fun PaneStack(pages: List<Page>, modifier: Modifier = Modifier, gesture: BackGesture? = null, content: @Composable (Page) -> Unit) {
    val top = pages.last()
    val below = pages.getOrNull(pages.size - 2)
    Box(modifier.clipToBounds()) {
        if (!LocalMotion.current) {
            key(top.id) { content(top) }
            return@Box
        }
        val pulling = gesture != null && gesture.active && below != null
        if (pulling) key(below.id) { Box(Modifier.fillMaxSize()) { content(below) } }
        if (pulling) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .25f * (1 - gesture.progress))))
        AnimatedContent(
            targetState = top,
            contentKey = { it.id },
            transitionSpec = {
                val back = targetState.id < initialState.id
                if (back) {
                    val enter = if (initialState.pulled > 0f) EnterTransition.None else slideInHorizontally(tween(200)) { -it / 12 }
                    enter togetherWith (slideOutHorizontally(tween(200)) { it / 4 } + scaleOut(tween(200), .96f) + fadeOut(tween(200))) using null
                } else {
                    (slideInHorizontally(Motion.slow()) { it * 18 / 100 } + fadeIn(tween(160))) togetherWith
                        (slideOutHorizontally(tween(220)) { -it * 8 / 100 } + fadeOut(tween(220, delayMillis = 160))) using null
                }.also { it.targetContentZIndex = if (back) -1f else 1f }
            },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val pull = if (pulling && page === top) gesture.progress else page.pulled
            val left = if (pulling && page === top) gesture.fromLeft else page.pulledFromLeft
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    if (pull > 0f) {
                        scaleX = 1 - .1f * pull
                        scaleY = 1 - .1f * pull
                        translationX = (if (left) 1 else -1) * pull * (size.width / 20 - 8.dp.toPx())
                        shape = RoundedCornerShape(28.dp * pull)
                        clip = true
                    }
                },
            ) { content(page) }
        }
    }
}
