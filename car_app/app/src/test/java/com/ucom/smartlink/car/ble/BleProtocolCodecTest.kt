package com.ucom.smartlink.car.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleProtocolCodecTest {
    private fun hexToBytes(hex: String): ByteArray =
        hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun authAndAtResponsesMatchRealEasyFreeLogs() {
        assertEquals("XT+AUTH1234abcd", BleProtocolCodec.buildAuthCommand("1234abcd").decodeToString())
        val regReq = BleProtocolCodec.parseAtResponse("OK+REGREQ:1".encodeToByteArray())
        assertTrue(regReq is BleProtocolCodec.AtResponse.RegReq && regReq.success)

        val auth = BleProtocolCodec.parseAtResponse("OK+AUTH:1".encodeToByteArray())
        assertTrue(auth is BleProtocolCodec.AtResponse.Auth && auth.success)

        val chg = BleProtocolCodec.parseAtResponse("OK+CHAGER1".encodeToByteArray())
        assertTrue(chg is BleProtocolCodec.AtResponse.Charger)
    }

    @Test
    fun encodeControlFramesMatchRealTxLogs() {
        assertArrayEquals(
            hexToBytes("02 57 4F FF"),
            BleProtocolCodec.encodeControlCommand("CAR_TAB_STATUS", "O")
        )
        assertArrayEquals(
            hexToBytes("02 53 4F FF"),
            BleProtocolCodec.encodeControlCommand("CAR_STATUS", "O")
        )
        assertArrayEquals(
            hexToBytes("02 44 4C FF"),
            BleProtocolCodec.encodeControlCommand("CAR_DOORLOCK", "O")
        )
        assertArrayEquals(
            hexToBytes("02 44 55 FF"),
            BleProtocolCodec.encodeControlCommand("CAR_DOORLOCK", "F")
        )
    }

    @Test
    fun decodeRealRxStatusAndVoltageFrames() {
        // Real frame: 02 53 41 03 A2 01 11 FF (temp = 0x11 = 17°C, s1=0xA2 -> doorLocked, turboMode, muteMode, s2=0x01 -> impactEnabled=false)
        val sTemp = BleProtocolCodec.decodeRxFrame(hexToBytes("02 53 41 03 A2 01 11 FF"))
        assertTrue(sTemp is BleProtocolCodec.RxFrame.StatusAck)
        sTemp as BleProtocolCodec.RxFrame.StatusAck
        assertTrue(sTemp.status.doorLocked)
        assertTrue(sTemp.status.turboMode)
        assertTrue(sTemp.status.muteMode)
        assertFalse(sTemp.status.impactEnabled)
        assertEquals(17, sTemp.status.tempC)
        assertEquals(-1.0f, sTemp.status.voltageV)

        // Real frame: 02 53 41 03 A2 01 7E FE (voltage = 0x7E = 126 -> 12.6V)
        val sVolt = BleProtocolCodec.decodeRxFrame(hexToBytes("02 53 41 03 A2 01 7E FE"))
        sVolt as BleProtocolCodec.RxFrame.StatusAck
        assertEquals(12.6f, sVolt.status.voltageV)

        // Merge preserves temp from previous frame while applying new voltage
        val merged = sTemp.status.mergeWith(sVolt.status)
        assertEquals(17, merged.tempC)
        assertEquals(12.6f, merged.voltageV)
    }

    @Test
    fun decodeRemoteStartupEventGeneratesAckFrame() {
        // Real frame: 02 65 73 03 AE 11 00 FF
        val evt = BleProtocolCodec.decodeRxFrame(hexToBytes("02 65 73 03 AE 11 00 FF"))
        assertTrue(evt is BleProtocolCodec.RxFrame.Event)
        evt as BleProtocolCodec.RxFrame.Event
        assertEquals("RemoteStartup", evt.eventType)
        assertEquals("Success", evt.eventValue)
        assertArrayEquals(hexToBytes("02 65 41 FF"), evt.ackFrame)
    }

    @Test
    fun optionsRoundTrip() {
        val opts = CarOptions(startupTimeMin = 10, alertTimeSec = 60, turboTimeMin = 2, warmingUpMin = 15, lowBatLevel = 2)
        val decoded = CarOptions.fromBytes(opts.toByte(), bcmVersion = 3)
        assertEquals(opts.copy(bcmVersion = 3), decoded)
    }
}
