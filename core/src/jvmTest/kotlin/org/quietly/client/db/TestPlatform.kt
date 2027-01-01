package org.quietly.client.db

import java.io.File
import java.nio.file.Files

internal val testDatabases: SqlDatabases = JdbcDatabase
internal fun testFolder(): File = Files.createTempDirectory("quietly-store").toFile()
