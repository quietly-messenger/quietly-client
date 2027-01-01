package org.quietly.devhttp

import org.quietly.client.api.AddressRule
import org.quietly.client.api.ServerUrl
import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class LocalHttpTest {
    @Test
    fun onlyThisMachineAndOnlyWhenAskedFor() {
        assertEquals("http://localhost:8080", ServerUrl.parse("http://localhost:8080", LocalHttp(true)).origin)
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://192.168.0.7:8080", LocalHttp(true)) }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://localhost:8080", LocalHttp(false)) }
    }

    @Test
    fun theAppFindsTheRule() {
        assertIs<LocalHttp>(ServiceLoader.load(AddressRule::class.java).single())
    }
}
