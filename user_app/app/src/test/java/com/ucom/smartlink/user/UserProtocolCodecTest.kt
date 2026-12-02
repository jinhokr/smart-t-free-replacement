package com.ucom.smartlink.user

import com.ucom.smartlink.user.protocol.CarOptionsState
import com.ucom.smartlink.user.protocol.ServerMessage
import com.ucom.smartlink.user.protocol.UserProtocolCodec
import com.ucom.smartlink.user.protocol.VehicleStatusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserProtocolCodecTest {
    @Test
    fun neutralStatusStartsWithCheckingPlaceholders() {
        val initial = VehicleStatusState()
        assertFalse(initial.isFresh)
        assertEquals("확인 중...", initial.formatDoorSummary())
        assertEquals("확인 중...", initial.formatEngineSummary())
        assertEquals("--.- V", initial.formatVoltage())
        assertEquals("-- °C", initial.formatTemp())
    }

    @Test
    fun engineSummaryDistinguishesCrankingCompletedAndKeyOn() {
        val cranking = VehicleStatusState(isFresh = true, remoteStarted = true, engineOn = false, ig1On = false)
        assertEquals("원격시동중...", cranking.formatEngineSummary())
        assertTrue(cranking.isRemoteCranking())
        assertFalse(cranking.isKeyOnLocked())

        val completed = VehicleStatusState(isFresh = true, remoteStarted = true, engineOn = true, ig1On = true)
        assertEquals("시동완료", completed.formatEngineSummary())
        assertTrue(completed.isRemoteRunning())
        assertFalse(completed.isKeyOnLocked())

        val keyOn = VehicleStatusState(isFresh = true, remoteStarted = false, engineOn = true, ig1On = true)
        assertEquals("시동 / 키 ON", keyOn.formatEngineSummary())
        assertTrue(keyOn.isKeyOnLocked())
    }

    @Test
    fun parsesCarStatusOptionsAndGpsTogether() {
        val json = org.json.JSONObject(
            """
            {
              "CMD": "ReqCarStatus",
              "RESPONSE": "OK",
              "ERRORCODE": 0,
              "DEVICESTATUS": "N",
              "BCMVERSION": 10,
              "CAR_STATUS": {
                "CAR_DOORLOCK": "O",
                "CAR_DOOR": "F",
                "CAR_HOOD": "F",
                "CAR_TRUNK": "F",
                "CAR_STARTUP": "O",
                "CAR_REMOTESTARTUP": "O",
                "CAR_IG1": "F",
                "CAR_MUTE": "O",
                "CAR_VALET": "O",
                "CAR_IMPACT": "O",
                "CAR_AUTOLOCK": "F",
                "CAR_TURBO": "O",
                "CAR_SMARTDOOR": "O",
                "CAR_TEMP": 17,
                "CAR_VOLTAGE": 13.8
              },
              "CAR_OPTION": {
                "CAR_STARTUP_TIME": 20,
                "CAR_ALERT_TIME": 60,
                "CAR_TURBO_TIME": 2,
                "CAR_WARMINGUP": 10,
                "CAR_LOWBAT_TIME": 2
              },
              "CAR_GPS": {
                "GPS_LATITUDE": 37.566512,
                "GPS_LONGITUDE": 126.978045
              }
            }
            """.trimIndent()
        )
        val msg = UserProtocolCodec.parseServerMessage(json, nowMillis = 1234L) as ServerMessage.StatusResponse
        assertTrue(msg.ok)
        assertTrue(msg.carBtConnected)
        assertEquals(true, msg.status?.doorLocked)
        assertEquals(true, msg.status?.remoteStarted)
        assertEquals(true, msg.status?.muteMode)
        assertEquals(true, msg.status?.valetMode)
        assertEquals(true, msg.status?.impactEnabled)
        assertEquals(false, msg.status?.autoLock)
        assertEquals(true, msg.status?.turboMode)
        assertEquals(true, msg.status?.smartDoor)
        assertEquals(17, msg.status?.tempC)
        assertEquals(13.8f, msg.status?.voltageV ?: -1f, 0.01f)
        assertEquals(2, msg.options?.lowBatLevel)
        assertEquals(20, msg.options?.startupTimeMin)
        assertEquals(2, msg.options?.turboTimeMin)
        assertEquals(10, msg.options?.warmingUpMin)
        assertEquals(60, msg.options?.alertTimeSec)
        assertNotNull(msg.gps)
        assertEquals(37.566512, msg.gps!!.lat, 0.0001)
        assertEquals(126.978045, msg.gps!!.lng, 0.0001)
        assertFalse(msg.gps!!.isCachedFallback)

        val cachedJson = org.json.JSONObject(
            """
            {
              "CMD": "ReqCarStatus",
              "RESPONSE": "OK",
              "ERRORCODE": 0,
              "DEVICESTATUS": "N",
              "CAR_GPS": {
                "GPS_LATITUDE": 37.5001,
                "GPS_LONGITUDE": 127.0101,
                "GPS_IS_CACHED": true,
                "GPS_TIMESTAMP_MS": 1700000000000
              }
            }
            """.trimIndent()
        )
        val cachedMsg = UserProtocolCodec.parseServerMessage(cachedJson) as ServerMessage.StatusResponse
        assertTrue(cachedMsg.gps!!.isCachedFallback)
        assertEquals(1700000000000L, cachedMsg.gps!!.recordedAtMillis)
    }

    @Test
    fun buildsAllChangeOptionAndCompanyAccountPayloads() {
        val optJson = UserProtocolCodec.buildChangeOptionJson(
            userId = "ucom",
            options = CarOptionsState(
                startupTimeMin = 20,
                alertTimeSec = 60,
                turboTimeMin = 2,
                warmingUpMin = 15,
                lowBatLevel = 3
            )
        )
        assertEquals("ChangeOption", optJson.getString("CMD"))
        val opt = optJson.getJSONObject("CAR_OPTION")
        assertEquals(20, opt.getInt("CAR_STARTUP_TIME"))
        assertEquals(60, opt.getInt("CAR_ALERT_TIME"))
        assertEquals(2, opt.getInt("CAR_TURBO_TIME"))
        assertEquals(15, opt.getInt("CAR_WARMINGUP"))
        assertEquals(3, opt.getInt("CAR_LOWBAT_TIME"))

        val check = UserProtocolCodec.buildCheckIdJson("tester")
        assertEquals("CheckID", check.getString("CMD"))
        assertEquals("tester", check.getString("ID"))

        val addUser = UserProtocolCodec.buildAddUserJson(
            userId = "tester",
            password = "pw",
            userName = "홍길동",
            telephone = "01012345678",
            email = "a@b.c",
            carType = "소나타",
            carNumber = "12가3456"
        )
        assertEquals("AddUser", addUser.getString("CMD"))
        assertEquals("P", addUser.getString("USERTYPE"))
        assertEquals("-", addUser.getString("AGENTINSTALLER"))

        val findId = UserProtocolCodec.buildFindIdJson("홍길동", "01012345678")
        assertEquals("FindID", findId.getString("CMD"))
        val findPw = UserProtocolCodec.buildFindPwJson("tester", "홍길동", "01012345678")
        assertEquals("FindPW", findPw.getString("CMD"))
    }
}
