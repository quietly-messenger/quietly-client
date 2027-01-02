package org.quietly.client.db

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

internal val testDatabases: SqlDatabases = AndroidDatabase
internal fun testFolder(): File =
    File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "store-${System.nanoTime()}").apply { mkdirs() }
