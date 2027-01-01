package org.quietly.app

import org.quietly.client.api.ServerUrl
import kotlin.test.Test
import kotlin.test.assertFailsWith

class ReleaseAddressRuleTest {
    @Test
    fun releaseRefusesHttpEverywhere() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.2.2", "192.168.0.7", "[::1]")) {
            assertFailsWith<IllegalArgumentException>(host) { ServerUrl.parse("http://$host:8080", BuildVariant.addressRule) }
        }
    }
}
