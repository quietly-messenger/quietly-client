package org.quietly.demo

import java.time.LocalDateTime
import java.time.ZoneId

actual fun demoMs(hour: Int, minute: Int, day: Int): Long = LocalDateTime.of(2027, 1, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
actual fun elapsedMs(): Long = System.nanoTime() / 1_000_000
