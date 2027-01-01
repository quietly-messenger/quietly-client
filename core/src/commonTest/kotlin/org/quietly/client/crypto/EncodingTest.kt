package org.quietly.client.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EncodingTest {
    @Test
    fun base64urlHasNoPaddingAndRejectsIt() {
        assertEquals("-_8", Encoding.b64url(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        assertContentEquals(byteArrayOf(0xfb.toByte(), 0xff.toByte()), Encoding.fromB64url("-_8"))
        assertFailsWith<IllegalArgumentException> { Encoding.fromB64url("-_8=") }
        assertFailsWith<IllegalArgumentException> { Encoding.fromB64url("+/8") }
    }

    @Test
    fun uuidRoundTrip() {
        val u = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
        assertEquals(u, Encoding.bytesToUuid(Encoding.uuidToBytes(u)))
        assertFalse(Encoding.isCanonicalUuid("7C9E6679-7425-40DE-944B-E07FC1F90AE7"))
        assertFalse(Encoding.isCanonicalUuid("../../v1/messages"))
        assertTrue(Encoding.isCanonicalUuid(u))
    }

    @Test
    fun constantTimeEquality() {
        assertTrue(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertFalse(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3)))
        assertFalse(constantTimeEquals(byteArrayOf(1), byteArrayOf(1, 2)))
    }
}
