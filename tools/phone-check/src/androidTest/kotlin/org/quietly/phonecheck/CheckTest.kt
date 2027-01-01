package org.quietly.phonecheck

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the checks that need no locking or restart, so that a broken test app never reaches a person. */
@RunWith(AndroidJUnit4::class)
class CheckTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun keysAndLibraries() {
        val out = Results(context).apply { clear() }
        KeystoreChecks(context, out).run()
        LibraryChecks(context, out).run()
        KeystoreChecks(context, out).afterRestart() // same boot, but the stored keys take the same path
        val report = out.lines().joinToString("\n") { "${it.mark} ${it.key} ${it.text}" }
        println(report)
        android.util.Log.i("PhoneCheck", report)
        for (key in listOf("21tee2", "21tee3", "30argon", "31db")) {
            assertEquals(report, Mark.OK, out.lines().single { it.key == key }.mark)
        }
        assertTrue(report, out.lines().any { it.key == "21tee1" })
    }
}
