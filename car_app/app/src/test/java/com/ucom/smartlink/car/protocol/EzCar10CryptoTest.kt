package com.ucom.smartlink.car.protocol

import com.ucom.smartlink.car.ble.CarOptions
import com.ucom.smartlink.car.ble.CarStatus
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EzCar10CryptoTest {
    @Test
    fun keepAliveFrameMatchesWireSpec() {
        val frame = EzCar10Crypto.buildKeepAlive()
        assertEquals(18, frame.size)
        assertArrayEquals("EzCar10\u0000".toByteArray(), frame.copyOfRange(0, 8))
        val buf = ByteBuffer.wrap(frame, 8, 10).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0, buf.int)
        assertEquals(2, buf.int)
        assertEquals(0, buf.short.toInt())
    }

    @Test
    fun xorChecksumOddAndEvenBytes() {
        val checksum = EzCar10Crypto.computeXor16Checksum(byteArrayOf(0x01, 0x02, 0x04))
        // lo = 0x01 ^ 0x04 = 0x05, hi = 0x02
        assertEquals(0x0502, checksum)
    }

    @Test
    fun packAndUnpackAesLoginRoundTrip() {
        val loginJson = EzCar10Codec.buildLogInJson(
            userId = "ucom",
            password = "secret",
            osVersion = "14",
            modelName = "SM-S931N",
            appVersion = "0.1.0-test"
        )
        val flags = EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES
        val frame = EzCar10Crypto.packFrame(flags, loginJson.toString(), encryptAes = true)

        assertArrayEquals("EzCar10\u0000".toByteArray(), frame.copyOfRange(0, 8))
        val header = ByteBuffer.wrap(frame, 8, 8).order(ByteOrder.BIG_ENDIAN)
        val parsedFlags = header.int
        val payloadLen = header.int
        assertEquals(frame.size - 16, payloadLen)

        val decoded = EzCar10Crypto.unpackPayload(parsedFlags, frame.copyOfRange(16, frame.size))
        assertFalse(decoded.isKeepAlive)
        val out = JSONObject(decoded.jsonText!!)
        assertEquals("LogIn", out.getString("CMD"))
        assertEquals("ucom", out.getString("ID"))
        assertEquals("C", out.getString("DTYPE"))
    }

    @Test
    fun statusResponseUsesLegacyOAndFStrings() {
        val json = EzCar10Codec.buildOkResponseJson(
            cmd = "ReqCarStatus",
            userId = "ucom",
            carDataMask = 5,
            bleConnected = true,
            status = CarStatus(
                doorOpen = false,
                doorLocked = true,
                remoteStarted = true,
                impactEnabled = false,
                tempC = 14,
                voltageV = 12.7f
            ),
            options = CarOptions(startupTimeMin = 10, alertTimeSec = 60)
        )
        assertEquals("OK", json.getString("RESPONSE"))
        assertEquals("N", json.getString("DEVICESTATUS"))
        val st = json.getJSONObject("CAR_STATUS")
        assertEquals("F", st.getString("CAR_DOOR"))
        assertEquals("O", st.getString("CAR_DOORLOCK"))
        assertEquals("O", st.getString("CAR_REMOTESTARTUP"))
        assertEquals("F", st.getString("CAR_IMPACT"))
        assertEquals(14, st.getInt("CAR_TEMP"))
        assertTrue(st.getDouble("CAR_VOLTAGE") in 12.69..12.71)
        val opt = json.getJSONObject("CAR_OPTION")
        assertEquals(10, opt.getInt("CAR_STARTUP_TIME"))
        assertEquals(60, opt.getInt("CAR_ALERT_TIME"))
    }

    @Test
    fun gpsStatusResponseIncludesCoordinatesWhenMask16Requested() {
        val json = EzCar10Codec.buildOkResponseJson(
            cmd = "ReqCarStatus",
            userId = "ucom",
            carDataMask = 0x10,
            bleConnected = true,
            status = CarStatus(),
            options = CarOptions(),
            gpsLat = 37.566512,
            gpsLng = 126.978045
        )
        assertEquals("OK", json.getString("RESPONSE"))
        val gps = json.getJSONObject("CAR_GPS")
        assertTrue(gps.getDouble("GPS_LATITUDE") in 37.566..37.567)
        assertTrue(gps.getDouble("GPS_LONGITUDE") in 126.977..126.979)
    }
}
