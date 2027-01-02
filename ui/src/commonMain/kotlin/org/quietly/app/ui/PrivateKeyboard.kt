package org.quietly.app.ui

import androidx.compose.runtime.Composable

/** Asks the phone's keyboard not to learn from what is typed here. */
@Composable
expect fun PrivateKeyboard(content: @Composable () -> Unit)
