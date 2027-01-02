package org.quietly.client

import kotlin.test.Test
import kotlin.test.assertEquals

class QuietlyTest {
    @Test
    fun protocolVersionMatchesSpec() {
        assertEquals("quietly/2", Quietly.PROTOCOL_VERSION)
    }
}
