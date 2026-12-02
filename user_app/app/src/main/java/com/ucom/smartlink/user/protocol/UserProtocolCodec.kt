package com.ucom.smartlink.user.protocol

import com.ucom.smartlink.user.config.CarSwitchState
import org.json.JSONObject

data class VehicleStatusState(
    val isFresh: Boolean = false,
    val carBtConnected: Boolean = false,
    val doorLocked: Boolean = false,
    val doorOpen: Boolean = false,
    val hoodOpen: Boolean = false,
    val trunkOpen: Boolean = false,
    val engineOn: Boolean = false,
    val remoteStarted: Boolean = false,
    val ig1On: Boolean = false,
    val muteMode: Boolean = false,
    val valetMode: Boolean = false,
    val impactEnabled: Boolean = false,
    val autoLock: Boolean = false,
    val turboMode: Boolean = false,
    val smartDoor: Boolean = false,
    val tempC: Int = -100,
    val voltageV: Float = -1.0f,
    val updatedAtMillis: Long = 0L
) {
    fun isKeyOnLocked(): Boolean = isFresh && !remoteStarted && (engineOn || ig1On)

    fun isRemoteCranking(): Boolean = isFresh && remoteStarted && !engineOn

    fun isRemoteRunning(): Boolean = isFresh && remoteStarted && engineOn

    fun formatDoorSummary(): String = when {
        !isFresh -> "확인 중..."
        doorOpen -> "문 열림 주의"
        doorLocked -> "문 잠김"
        else -> "문 잠금 해제"
    }

    fun formatEngineSummary(): String = when {
        !isFresh -> "확인 중..."
        remoteStarted && engineOn -> "시동완료"
        remoteStarted -> "원격시동중..."
        engineOn || ig1On -> "시동 / 키 ON"
        else -> "시동 꺼짐"
    }

    fun formatVoltage(): String =
        if (!isFresh || voltageV < 0f) "--.- V" else "%.1f V".format(voltageV)

    fun formatTemp(): String =
        if (!isFresh || tempC <= -100) "-- °C" else "$tempC °C"

    fun compactSnapshotText(): String =
        "${formatDoorSummary()} · ${formatEngineSummary()} · ${formatVoltage()} · ${formatTemp()}"

    fun toSwitchState(): CarSwitchState = CarSwitchState(
        muteMode = muteMode,
        valetMode = valetMode,
        impactEnabled = impactEnabled,
        autoLock = autoLock,
        turboMode = turboMode,
        smartDoor = smartDoor,
        hasSavedState = true
    )
}

data class CarOptionsState(
    val isLoaded: Boolean = false,
    val startupTimeMin: Int = 10,
    val alertTimeSec: Int = 30,
    val turboTimeMin: Int = 1,
    val warmingUpMin: Int = 0,
    val lowBatLevel: Int = 0,
    val bcmVersion: Int = 0
) {
    fun lowBatDisplayName(): String = when (lowBatLevel) {
        1 -> "저"
        2 -> "중"
        3 -> "고"
        else -> "끄기"
    }

    fun warmingUpDisplayName(): String = when (warmingUpMin) {
        0 -> "끄기"
        else -> "${warmingUpMin}초"
    }
}

data class CarGpsPoint(
    val lat: Double,
    val lng: Double,
    val isCachedFallback: Boolean = false,
    val recordedAtMillis: Long = 0L
) {
    fun isValid(): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)
}

sealed interface ServerMessage {
    data class StatusResponse(
        val cmd: String,
        val ok: Boolean,
        val errorCode: Int,
        val reason: String,
        val carBtConnected: Boolean,
        val status: VehicleStatusState?,
        val options: CarOptionsState?,
        val gps: CarGpsPoint? = null
    ) : ServerMessage

    data class NotiEvent(
        val eventType: String,
        val eventName: String,
        val eventValue: String,
        val dateTime: String
    ) : ServerMessage

    data class ForceLogOut(val reason: String) : ServerMessage
    data class Other(val cmd: String) : ServerMessage
}

object UserProtocolCodec {
    const val CARDATA_STATUS_ONLY = 1
    const val CARDATA_STATUS_AND_OPTION = 5
    const val CARDATA_LOCATION = 16

    fun buildLogInJson(
        userId: String,
        password: String,
        osVersion: String,
        modelName: String,
        appVersion: String
    ): JSONObject = JSONObject().apply {
        put("CMD", "LogIn")
        put("ID", userId)
        put("PASSWORD", password)
        put("DTYPE", "U")
        put("FCMID", "")
        put("PLATFORM", "Android")
        put("OSVER", osVersion)
        put("MODELNO", modelName)
        put("APPVER", appVersion)
    }

    fun buildLogOutJson(userId: String): JSONObject = JSONObject().apply {
        put("CMD", "LogOut")
        put("ID", userId)
        put("DTYPE", "U")
    }

    fun buildReqCarStatusJson(userId: String, carDataMask: Int = CARDATA_STATUS_AND_OPTION): JSONObject =
        JSONObject().apply {
            put("CMD", "ReqCarStatus")
            put("ID", userId)
            put("DTYPE", "U")
            put("CARDATA", carDataMask)
        }

    fun buildRemoteControlJson(
        userId: String,
        controlName: String,
        controlValue: String
    ): JSONObject = JSONObject().apply {
        put("CMD", "RemoteControl")
        put("ID", userId)
        put("DTYPE", "U")
        put("CONTROLNAME", controlName)
        put("CONTROLVALUE", controlValue)
    }

    fun buildChangeOptionJson(userId: String, options: CarOptionsState): JSONObject =
        JSONObject().apply {
            put("CMD", "ChangeOption")
            put("ID", userId)
            put("DTYPE", "U")
            put(
                "CAR_OPTION",
                JSONObject().apply {
                    put("CAR_STARTUP_TIME", options.startupTimeMin)
                    put("CAR_ALERT_TIME", options.alertTimeSec)
                    put("CAR_TURBO_TIME", options.turboTimeMin)
                    put("CAR_WARMINGUP", options.warmingUpMin)
                    put("CAR_LOWBAT_TIME", options.lowBatLevel)
                    put("PICTURE_OPTION", 0)
                }
            )
        }

    fun buildCheckIdJson(userId: String): JSONObject = JSONObject().apply {
        put("CMD", "CheckID")
        put("ID", userId)
    }

    fun buildAddUserJson(
        userId: String,
        password: String,
        userName: String,
        telephone: String,
        email: String,
        carType: String,
        carNumber: String
    ): JSONObject = JSONObject().apply {
        put("CMD", "AddUser")
        put("ID", userId)
        put("PASSWORD", password)
        put("USERNAME", userName)
        put("USERTYPE", "P")
        put("TELEPHONE", telephone)
        put("EMAIL", email)
        put("BIRTHDAY", "")
        put("COMPANYNUMBER", "")
        put("CARTYPE", carType)
        put("CARNUMBER", carNumber)
        put("AGENTADDRESS", "-")
        put("AGENTNAME", "-")
        put("AGENTTELNUMBER", "01000000000")
        put("AGENTINSTALLER", "-")
    }

    fun buildFindIdJson(userName: String, telephone: String): JSONObject = JSONObject().apply {
        put("CMD", "FindID")
        put("USERNAME", userName)
        put("TELEPHONE", telephone)
    }

    fun buildFindPwJson(userId: String, userName: String, telephone: String): JSONObject = JSONObject().apply {
        put("CMD", "FindPW")
        put("ID", userId)
        put("USERNAME", userName)
        put("TELEPHONE", telephone)
    }

    fun parseServerMessage(json: JSONObject, nowMillis: Long = System.currentTimeMillis()): ServerMessage {
        val cmd = json.optString("CMD", "")
        if (cmd.equals("ForceLogOut", ignoreCase = true)) {
            return ServerMessage.ForceLogOut(json.optString("REASON", "다른 기기에서 로그인되었습니다."))
        }
        if (cmd.equals("NotiEvent", ignoreCase = true)) {
            return ServerMessage.NotiEvent(
                eventType = json.optString("EVENTTYPE", ""),
                eventName = json.optString("EVENTNAME", ""),
                eventValue = json.optString("EVENTVALUE", ""),
                dateTime = json.optString("DATETIME", "")
            )
        }
        val isStatusBearing =
            cmd.equals("ReqCarStatus", ignoreCase = true) ||
                cmd.equals("ReqCarTabStatus", ignoreCase = true) ||
                cmd.equals("UpdateCarStatus", ignoreCase = true) ||
                cmd.equals("RemoteControl", ignoreCase = true) ||
                cmd.equals("ChangeOption", ignoreCase = true)

        if (!isStatusBearing) {
            return ServerMessage.Other(cmd)
        }

        val response = json.optString("RESPONSE", "")
        val errorCode = json.optInt("ERRORCODE", 0)
        val ok = response.equals("OK", ignoreCase = true) || (response.isEmpty() && errorCode == 0)
        val reason = json.optString("REASON", "")
        val deviceStatus = json.optString("DEVICESTATUS", "")
        val carBtConnected = deviceStatus.equals("N", ignoreCase = true)

        val statusObj = json.optJSONObject("CAR_STATUS")
        val status = statusObj?.let { s ->
            VehicleStatusState(
                isFresh = true,
                carBtConnected = carBtConnected,
                doorLocked = isFlagOn(s.optString("CAR_DOORLOCK", "F")),
                doorOpen = isFlagOn(s.optString("CAR_DOOR", "F")),
                hoodOpen = isFlagOn(s.optString("CAR_HOOD", "F")),
                trunkOpen = isFlagOn(s.optString("CAR_TRUNK", "F")),
                engineOn = isFlagOn(s.optString("CAR_STARTUP", "F")),
                remoteStarted = isFlagOn(s.optString("CAR_REMOTESTARTUP", "F")),
                ig1On = isFlagOn(s.optString("CAR_IG1", "F")),
                muteMode = isFlagOn(s.optString("CAR_MUTE", "F")),
                valetMode = isFlagOn(s.optString("CAR_VALET", "F")),
                impactEnabled = isFlagOn(s.optString("CAR_IMPACT", "F")),
                autoLock = isFlagOn(s.optString("CAR_AUTOLOCK", "F")),
                turboMode = isFlagOn(s.optString("CAR_TURBO", "F")),
                smartDoor = isFlagOn(s.optString("CAR_SMARTDOOR", "F")),
                tempC = s.optInt("CAR_TEMP", -100),
                voltageV = s.optDouble("CAR_VOLTAGE", -1.0).toFloat(),
                updatedAtMillis = nowMillis
            )
        }

        val optObj = json.optJSONObject("CAR_OPTION")
        val options = optObj?.let { o ->
            CarOptionsState(
                isLoaded = true,
                startupTimeMin = o.optInt("CAR_STARTUP_TIME", 10),
                alertTimeSec = o.optInt("CAR_ALERT_TIME", 30),
                turboTimeMin = o.optInt("CAR_TURBO_TIME", 1),
                warmingUpMin = o.optInt("CAR_WARMINGUP", 0),
                lowBatLevel = o.optInt("CAR_LOWBAT_TIME", 0).coerceIn(0, 3),
                bcmVersion = json.optInt("BCMVERSION", 0)
            )
        }

        val gpsObj = json.optJSONObject("CAR_GPS")
        val gps = gpsObj?.let { g ->
            val lat = when {
                g.has("GPS_LATITUDE") -> g.optDouble("GPS_LATITUDE", 0.0)
                g.has("LAT") -> g.optDouble("LAT", 0.0)
                else -> 0.0
            }
            val lng = when {
                g.has("GPS_LONGITUDE") -> g.optDouble("GPS_LONGITUDE", 0.0)
                g.has("LNG") -> g.optDouble("LNG", 0.0)
                else -> 0.0
            }
            CarGpsPoint(
                lat = lat,
                lng = lng,
                isCachedFallback = g.optBoolean("GPS_IS_CACHED", false),
                recordedAtMillis = g.optLong("GPS_TIMESTAMP_MS", 0L)
            ).takeIf { it.isValid() }
        }

        return ServerMessage.StatusResponse(
            cmd = cmd,
            ok = ok,
            errorCode = errorCode,
            reason = reason,
            carBtConnected = carBtConnected,
            status = status,
            options = options,
            gps = gps
        )
    }

    fun mapErrorMessage(errorCode: Int, reason: String? = null): String = when (errorCode) {
        99 -> "차량앱 오프라인 (차량폰 연결을 확인하세요)"
        21 -> "차량 블루투스(BT) 연결이 끊어져 있습니다"
        5 -> "차량 블루투스 응답 시간이 초과되었습니다"
        31 -> "차량이 다른 명령을 처리 중입니다"
        1 -> "이미 시동이 걸려 있습니다"
        2 -> "차량 키(IG1)가 켜져 있습니다"
        3 -> "차량 문이 열려 있어 실행할 수 없습니다"
        4 -> "트렁크가 열려 있어 실행할 수 없습니다"
        6 -> "본네트가 열려 있어 실행할 수 없습니다"
        7 -> "패널티 차단이 설정되어 있습니다"
        else -> if (!reason.isNullOrBlank() && !reason.equals("NONE", ignoreCase = true)) {
            "실행 실패 ($errorCode): $reason"
        } else {
            "차량 제어에 실패했습니다 (오류 코드 $errorCode)"
        }
    }

    fun formatNotiBanner(event: ServerMessage.NotiEvent): String? = when {
        event.eventName.equals("LowBatteryStartup", ignoreCase = true) ->
            if (event.eventValue.equals("Success", ignoreCase = true)) {
                "저전압 시동이 자동으로 작동했습니다"
            } else {
                "저전압 시동이 실패했습니다"
            }
        event.eventName.equals("RemoteStartup", ignoreCase = true) ->
            if (event.eventValue.equals("Success", ignoreCase = true)) {
                "원격 시동완료!"
            } else {
                "원격 시동에 실패했습니다"
            }
        event.eventName.equals("Impact", ignoreCase = true) ->
            "차량 충격이 감지되었습니다 (${event.eventValue})"
        event.eventName.equals("Intrusion", ignoreCase = true) ->
            "차량 침입이 감지되었습니다 (${event.eventValue})"
        else -> null
    }

    private fun isFlagOn(value: String): Boolean = value.equals("O", ignoreCase = true)
}
