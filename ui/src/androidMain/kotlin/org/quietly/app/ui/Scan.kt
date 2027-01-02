package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Around the picture of the camera: what to do, and the way back. */
@Composable
fun ScanFrame(look: Look, title: String, onClose: () -> Unit, camera: @Composable (Modifier) -> Unit) {
    QuietlyTheme(isSystemInDarkTheme(), look.scale, if (look.english) AppUi.english else AppUi.ukrainian) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            camera(Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.Center).size(248.dp).border(3.dp, Color(0xFFFFC800), RoundedCornerShape(28.dp)))
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().background(SHADE).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(Icons.Close, Q.s.close, onClose, color = Color.White)
                    Txt(title, Modifier.padding(horizontal = 8.dp), Q.t.h18, Color.White, lines = 1)
                }
                Txt(
                    Q.s.scanHint,
                    Modifier.align(Alignment.BottomCenter).padding(24.dp).background(SHADE, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
                    color = Color.White, align = TextAlign.Center,
                )
            }
        }
    }
}

private val SHADE = Color(0x99000000)
