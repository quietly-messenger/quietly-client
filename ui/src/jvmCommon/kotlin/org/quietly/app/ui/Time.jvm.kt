package org.quietly.app.ui

import java.time.Instant
import java.time.ZoneId

actual fun momentOf(ms: Long): Moment = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).run {
    Moment(year, monthValue, dayOfMonth, hour, minute, dayOfWeek.value, toLocalDate().toEpochDay())
}

actual fun nowMs(): Long = System.currentTimeMillis()
