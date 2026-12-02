package com.ucom.smartlink.car.protocol

import com.ucom.smartlink.car.ble.CarOptions
import com.ucom.smartlink.car.ble.CarStatus
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * High-level EasyCar TCP JSON payload builders matching the legacy Car 1.2.6 / User 1.2.9 contract.
 */
object EzCar10Codec {
    const val ERROR_TIMEOUT_BLE = 5
    const val ERROR_BUSY = 31
    const val ERROR_BLE_DISCONNECTED = 21

    fun currentDateTimeString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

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
        put("DTYPE", "C")
        put("FCMID", "")
        put("PLATFORM", "Android")
        put("OSVER", osVersion)
        put("MODELNO", modelName)
        put("APPVER", appVersion)
    }

    fun buildLogOutJson(userId: String): JSONObject = JSONObject().apply {
        put("CMD", "LogOut")
        put("ID", userId)
        put("DTYPE", "C")
    }

    fun buildOkResponseJson(
        cmd: String,
        userId: String,
        carDataMask: Int,
        bleConnected: Boolean,
        status: CarStatus,
        options: CarOptions? = null,
        startupBlock: Boolean = false,
        includeBcmVersion: Boolean = false,
        gpsLat: Double? = null,
        gpsLng: Double? = null,
        gpsIsCached: Boolean = false,
        gpsTimestampMs: Long = 0L
    ): JSONObject = JSONObject().apply {
        put("CMD", cmd)
        put("RESPONSE", "OK")
        put("ERRORCODE", 0)
        put("REASON", "NONE")
        put("ID", userId)
        put("DTYPE", "C")
        put("CARDATA", carDataMask)
        put("DEVICESTATUS", if (bleConnected) "N" else "E")
        put("COMMSTATUS", "N")

        if ((carDataMask and 0x01) != 0) {
            put("CAR_STATUS", buildCarStatusJson(status, startupBlock))
        }
        if ((carDataMask and 0x04) != 0 && options != null) {
            if (includeBcmVersion) {
                put("BCMVERSION", options.bcmVersion)
            }
            put("CAR_OPTION", buildCarOptionJson(options))
        }
        if ((carDataMask and 0x08) != 0) {
            put("CAR_SETTING", buildDefaultCarSettingJson())
        }
        if ((carDataMask and 0x10) != 0 && gpsLat != null && gpsLng != null) {
            put(
                "CAR_GPS",
                JSONObject().apply {
                    put("GPS_LATITUDE", gpsLat)
                    put("GPS_LONGITUDE", gpsLng)
                    put("GPS_IS_CACHED", gpsIsCached)
                    if (gpsTimestampMs > 0L) {
                        put("GPS_TIMESTAMP_MS", gpsTimestampMs)
                    }
                }
            )
        }
    }

    fun buildErrorResponseJson(
        cmd: String,
        userId: String,
        carDataMask: Int,
        bleConnected: Boolean,
        errorCode: Int,
        reason: String,
        status: CarStatus,
        startupBlock: Boolean = false
    ): JSONObject = JSONObject().apply {
        put("CMD", cmd)
        put("RESPONSE", "FAIL")
        put("ERRORCODE", if (errorCode == -1) 20 else errorCode)
        put("REASON", reason)
        put("ID", userId)
        put("DTYPE", "C")
        put("CARDATA", carDataMask)
        put("DEVICESTATUS", if (bleConnected) "N" else "E")
        put("COMMSTATUS", "N")
        if ((carDataMask and 0x01) != 0) {
            put("CAR_STATUS", buildCarStatusJson(status, startupBlock))
        }
    }

    fun buildUpdateCarStatusJson(
        userId: String,
        bleConnected: Boolean,
        status: CarStatus,
        startupBlock: Boolean = false
    ): JSONObject = buildOkResponseJson(
        cmd = "UpdateCarStatus",
        userId = userId,
        carDataMask = 0x01,
        bleConnected = bleConnected,
        status = status,
        startupBlock = startupBlock
    )

    fun buildNotiEventJson(
        userId: String,
        eventType: String,
        eventName: String,
        eventValue: String,
        dateTime: String = currentDateTimeString()
    ): JSONObject = JSONObject().apply {
        put("CMD", "NotiEvent")
        put("ID", userId)
        put("DTYPE", "C")
        put("DATETIME", dateTime)
        put("EVENTTYPE", eventType)
        put("EVENTNAME", eventName)
        put("EVENTVALUE", eventValue)
        put("FILEPATH", "")
        put("FILESIZE", 0L)
    }

    fun buildCarStatusJson(status: CarStatus, startupBlock: Boolean = false): JSONObject =
        JSONObject().apply {
            put("CAR_DOOR", flag(status.doorOpen))
            put("CAR_DOORLOCK", flag(status.doorLocked))
            put("CAR_STARTUP", flag(status.engineOn))
            put("CAR_REMOTESTARTUP", flag(status.remoteStarted))
            put("CAR_HOOD", flag(status.hoodOpen))
            put("CAR_TURBO", flag(status.turboMode))
            put("CAR_MUTE", flag(status.muteMode))
            put("CAR_IMPACT", flag(status.impactEnabled))
            put("CAR_AUTOLOCK", flag(status.autoLock))
            put("CAR_TRUNK", flag(status.trunkOpen))
            put("CAR_DRIVELOCK", flag(status.driveLock))
            put("CAR_IG1", flag(status.ig1On))
            put("CAR_SMARTDOOR", flag(status.smartDoor))
            put("CAR_VALET", flag(status.valetMode))
            put("CAR_ALERT", flag(status.alertOn))
            put("CAR_STARTUPBLOCK", flag(startupBlock))
            put("CAR_TEMP", status.tempC)
            put("CAR_VOLTAGE", status.voltageV.toDouble())
        }

    fun buildCarOptionJson(options: CarOptions): JSONObject = JSONObject().apply {
        put("CAR_STARTUP_TIME", options.startupTimeMin)
        put("CAR_ALERT_TIME", options.alertTimeSec)
        put("CAR_TURBO_TIME", options.turboTimeMin)
        put("CAR_WARMINGUP", options.warmingUpMin)
        put("CAR_LOWBAT_TIME", options.lowBatLevel)
        put("PICTURE_OPTION", 0)
    }

    fun buildDefaultCarSettingJson(): JSONObject = JSONObject().apply {
        put("RESERVED_STARTUP", "F")
        put("RESERVED_TIME", "00:00")
        put("RESERVED_WEEK", 0)
        put("RESERVED_EVERY_WEEK", "F")
        put("SAFE_AREA", 0)
        put("SAFE_LATITUDE", 0.0)
        put("SAFE_LONGITUDE", 0.0)
    }

    private fun flag(value: Boolean): String = if (value) "O" else "F"
}
