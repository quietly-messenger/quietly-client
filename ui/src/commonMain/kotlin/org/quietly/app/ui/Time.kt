package org.quietly.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf

/** A point in time on the calendar of this device. [weekday] is 1 for Monday. */
@Immutable
data class Moment(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val weekday: Int, val epochDay: Long)

expect fun momentOf(ms: Long): Moment

/** The current minute, so that "today" and "yesterday" turn over while the app is open. */
val LocalNow = compositionLocalOf { momentOf(0) }

expect fun nowMs(): Long
