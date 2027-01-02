package org.quietly.app

import org.quietly.client.api.ServerUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AddressRuleTest {
    @Test
    fun localAddressesMayUseHttp() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.2.2", "192.168.0.7", "172.16.0.1", "172.31.255.255", "169.254.1.1", "[::1]", "[fe80::1]")) {
            assertEquals("http://$host:8080", ServerUrl.parse("http://$host:8080", BuildVariant.addressRule).origin)
        }
    }

    @Test
    fun everythingElseNeedsHttps() {
        val public = listOf(
            "quietly.example", "8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "100.64.0.1", "10.0.0.1.example.com",
            "010.0.0.1", "10.0.0", "1270.0.1", "localhost.example", "[2001:db8::1]", "[fec0::1]", "[::ffff:8.8.8.8]",
        )
        for (host in public) assertFailsWith<IllegalArgumentException>(host) { ServerUrl.parse("http://$host", BuildVariant.addressRule) }
    }
}
