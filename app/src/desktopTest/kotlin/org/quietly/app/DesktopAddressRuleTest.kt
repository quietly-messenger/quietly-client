package org.quietly.app

import org.quietly.client.api.HttpsOnly
import org.quietly.client.api.ServerUrl
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** Runs on the class path of the desktop package, so it fails if development code gets into it. */
class DesktopAddressRuleTest {
    @Test
    fun packagesRefuseHttpEverywhere() {
        assertSame(HttpsOnly, desktopAddressRule())
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://localhost:8080", desktopAddressRule()) }
    }
}
