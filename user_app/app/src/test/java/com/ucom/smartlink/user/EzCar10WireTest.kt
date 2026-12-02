package com.ucom.smartlink.user

import com.ucom.smartlink.user.protocol.EzCar10Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EzCar10WireTest {
    @Test
    fun roundTripPlaintextJsonUsesNoAesFlagForUser() {
        val raw = """{"CMD":"ReqCarStatus","ID":"revoltkr","DTYPE":"U","CARDATA":5}"""
        val flags = EzCar10Wire.FLAG_REQ or EzCar10Wire.FLAG_JSON
        val frame = EzCar10Wire.packFrame(flags, raw, encryptAes = false)

        val buf = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(8)
        buf.get(magic)
        assertEquals("EzCar10\u0000", String(magic, Charsets.US_ASCII))

        val parsedFlags = buf.int
        assertEquals(0, parsedFlags and EzCar10Wire.FLAG_AES)
        val payloadLen = buf.int
        val payload = ByteArray(payloadLen)
        buf.get(payload)

        val decoded = EzCar10Wire.unpackPayload(parsedFlags, payload)
        assertFalse(decoded.isKeepAlive)
        assertEquals(raw, decoded.jsonText)
    }

    @Test
    fun keepAliveMatches18ByteSpec() {
        val ka = EzCar10Wire.buildKeepAlive()
        assertEquals(18, ka.size)
        assertTrue(EzCar10Wire.isKeepAlive(0, 2))
    }
}
