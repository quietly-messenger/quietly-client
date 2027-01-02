package org.quietly.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.quietly.app.core.Pick

/** Files dragged into the window. Does nothing on a phone. */
@Composable
expect fun Modifier.fileDrop(onHover: (Boolean) -> Unit, onDrop: (List<Pick>) -> Unit): Modifier
