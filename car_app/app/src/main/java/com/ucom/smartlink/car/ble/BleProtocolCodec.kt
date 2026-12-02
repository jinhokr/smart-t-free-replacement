package com.ucom.smartlink.car.ble

import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Pure Kotlin/JVM codec for EasyCar Smart T free BLE GATT 4B TX / 8B RX and AT commands.
 */
object BleProtocolCodec {
    val SERVICE_UUID: UUID = UUID.fromString("0000FFE0-0000-1000-8000-00805F9B34FB")
    val CHAR_TX_RX_UUID: UUID = UUID.fromString("0000FFE1-0000-1000-8000-00805F9B34FB")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val SCAN_DEVICE_NAMES = setOf("EasyFree01", "EeasyFree01")

    private enum class CmdMode { LOCK, FIXED_O, TOGGLE }

    private val CONTROL_MAP: Map<String, Pair<Int, CmdMode>> = mapOf(
        "CAR_DOORLOCK" to (0x44 to CmdMode.LOCK),
        "CAR_STARTUP" to (0x45 to CmdMode.TOGGLE),
        "CAR_REMOTESTARTUP" to (0x45 to CmdMode.TOGGLE),
        "CAR_TRUNK" to (0x54 to CmdMode.FIXED_O),
        "CAR_AUX_1" to (0x55 to CmdMode.FIXED_O),
        "CAR_AUX_2" to (0x56 to CmdMode.FIXED_O),
        "CAR_STATUS" to (0x53 to CmdMode.FIXED_O),
        "CAR_TAB_STATUS" to (0x57 to CmdMode.FIXED_O),
        "CAR_MUTE" to (0x4D to CmdMode.TOGGLE),
        "CAR_VALET" to (0x5A to CmdMode.TOGGLE),
        "CAR_PANIC" to (0x50 to CmdMode.TOGGLE),
        "CAR_AUTOLOCK" to (0x41 to CmdMode.TOGGLE),
        "CAR_SMARTDOOR" to (0x4C to CmdMode.TOGGLE),
        "CAR_DRIVELOCK" to (0x52 to CmdMode.TOGGLE),
        "CAR_IMPACT" to (0x48 to CmdMode.TOGGLE),
        "CAR_STARTUPBLOCK" to (0x49 to CmdMode.TOGGLE),
        "CAR_BARRING_PENALTY" to (0x43 to CmdMode.TOGGLE),
        "CAR_TURBO" to (0x42 to CmdMode.TOGGLE)
    )

    private val ACK_CMD_TO_CONTROL: Map<Int, String> = mapOf(
        0x41 to "CAR_AUTOLOCK",
        0x42 to "CAR_TURBO",
        0x43 to "CAR_BARRING_PENALTY",
        0x44 to "CAR_DOORLOCK",
        0x45 to "CAR_REMOTESTARTUP",
        0x48 to "CAR_IMPACT",
        0x49 to "CAR_STARTUPBLOCK",
        0x4C to "CAR_SMARTDOOR",
        0x4D to "CAR_MUTE",
        0x50 to "CAR_PANIC",
        0x52 to "CAR_DRIVELOCK",
        0x53 to "CAR_STATUS",
        0x54 to "CAR_TRUNK",
        0x55 to "CAR_AUX_1",
        0x56 to "CAR_AUX_2",
        0x57 to "CAR_TAB_STATUS",
        0x5A to "CAR_VALET"
    )

    fun buildAuthCommand(bleAuthId: String): ByteArray {
        require(bleAuthId.isNotBlank()) { "bleAuthId must not be blank" }
        return "XT+AUTH$bleAuthId".toByteArray(StandardCharsets.UTF_8)
    }

    fun buildChargerCommand(enable: Boolean): ByteArray =
        (if (enable) "XT+CHARGER1" else "XT+CHARGER0").toByteArray(StandardCharsets.UTF_8)

    fun encodeControlCommand(controlName: String, value: String = "O"): ByteArray {
        val (cmdByte, mode) = CONTROL_MAP[controlName.uppercase()]
            ?: throw IllegalArgumentException("Unsupported control name: $controlName")
        val isOn = value.uppercase().startsWith("O")
        val argByte = when (mode) {
            CmdMode.LOCK -> if (isOn) 0x4C else 0x55
            CmdMode.FIXED_O -> 0x4F
            CmdMode.TOGGLE -> if (isOn) 0x4F else 0x46
        }
        return byteArrayOf(0x02, cmdByte.toByte(), argByte.toByte(), 0xFF.toByte())
    }

    fun encodeOptionCommand(isSet: Boolean, optionByte: Int): ByteArray {
        val arg = if (isSet) (optionByte or 0x80) else (optionByte and 0x7F)
        return byteArrayOf(0x02, 0x4F, (arg and 0xFF).toByte(), 0xFF.toByte())
    }

    fun encodeEventAck(eventCmd: Int, ok: Boolean = true): ByteArray =
        byteArrayOf(0x02, (eventCmd and 0xFF).toByte(), if (ok) 0x41 else 0x4E, 0xFF.toByte())

    sealed interface AtResponse {
        data class Auth(val success: Boolean) : AtResponse
        data class RegReq(val success: Boolean) : AtResponse
        data class Pwd(val success: Boolean) : AtResponse
        data class Chg(val success: Boolean) : AtResponse
        data object Charger : AtResponse
        data class Unknown(val raw: String) : AtResponse
    }

    fun parseAtResponse(data: ByteArray): AtResponse? {
        if (data.size <= 6 || data[0] != 'O'.code.toByte() || data[1] != 'K'.code.toByte() || data[2] != '+'.code.toByte()) {
            return null
        }
        val body = data.copyOfRange(3, data.size).toString(StandardCharsets.UTF_8)
        return when {
            body.startsWith("AUTH") -> AtResponse.Auth(body.substring(4).let { it == "1" || it == ":1" })
            body.startsWith("REGREQ") -> AtResponse.RegReq(body.substring(6).let { it == "1" || it == ":1" })
            body.startsWith("PWD") -> AtResponse.Pwd(body.substring(3).equals("OK", ignoreCase = true))
            body.startsWith("CHG") -> AtResponse.Chg(body.substring(3).equals("OK", ignoreCase = true))
            body.startsWith("CHARGER") || body.startsWith("CHAGER") -> AtResponse.Charger
            else -> AtResponse.Unknown(body)
        }
    }

    sealed interface RxFrame {
        data class Event(
            val cmdByte: Int,
            val ackFrame: ByteArray,
            val status: CarStatus,
            val eventType: String,
            val eventName: String,
            val eventValue: String
        ) : RxFrame

        data class OptionAck(val options: CarOptions) : RxFrame

        data class StatusAck(val cmdByte: Int, val status: CarStatus) : RxFrame

        data class ControlAck(
            val cmdByte: Int,
            val controlName: String,
            val ok: Boolean,
            val errorCode: Int,
            val status: CarStatus
        ) : RxFrame
    }

    fun decodeRxFrame(data: ByteArray): RxFrame {
        if (data.size < 8 ||
            (data[0].toInt() and 0xFF) != 0x02 ||
            (data[3].toInt() and 0xFF) != 0x03 ||
            ((data[7].toInt() and 0xFF) != 0xFF && (data[7].toInt() and 0xFF) != 0xFE)
        ) {
            throw IllegalArgumentException("Invalid EasyCar RX frame: ${data.joinToString(" ") { "%02X".format(it) }}")
        }

        val cmd = data[1].toInt() and 0xFF
        val arg = data[2].toInt() and 0xFF
        val b4 = data[4].toInt() and 0xFF
        val b5 = data[5].toInt() and 0xFF
        val b6 = data[6].toInt() and 0xFF
        val b7 = data[7].toInt() and 0xFF

        if (cmd >= 0x61) {
            val (type, name, value) = decodeEventInfo(cmd, arg, b6)
            return RxFrame.Event(
                cmdByte = cmd,
                ackFrame = encodeEventAck(cmd, true),
                status = decodeStatusBytes(b4, b5),
                eventType = type,
                eventName = name,
                eventValue = value
            )
        }

        if (cmd == 0x4F) {
            return RxFrame.OptionAck(CarOptions.fromBytes(b4, b5))
        }

        if (cmd == 0x53 || cmd == 0x57) {
            var tempC = -100
            var voltageV = -1.0f
            if (cmd == 0x53) {
                if (b7 == 0xFF) {
                    tempC = decodeTemp(b6)
                } else {
                    voltageV = decodeVoltage(b6)
                }
            }
            return RxFrame.StatusAck(
                cmdByte = cmd,
                status = decodeStatusBytes(b4, b5, tempC = tempC, voltageV = voltageV)
            )
        }

        val ok = arg == 0x41
        val errCode = if (ok) 0 else if (b6 != 0) b6 else inferControlError(b4, b5)
        return RxFrame.ControlAck(
            cmdByte = cmd,
            controlName = ACK_CMD_TO_CONTROL[cmd] ?: "0x%02X".format(cmd),
            ok = ok,
            errorCode = errCode,
            status = decodeStatusBytes(b4, b5)
        )
    }

    fun decodeStatusBytes(
        status1: Int,
        status2: Int,
        tempC: Int = -100,
        voltageV: Float = -1.0f
    ): CarStatus = CarStatus(
        doorOpen = (status1 and 0x01) != 0,
        doorLocked = (status1 and 0x02) != 0,
        engineOn = (status1 and 0x04) != 0,
        remoteStarted = (status1 and 0x08) != 0,
        hoodOpen = (status1 and 0x10) != 0,
        turboMode = (status1 and 0x20) != 0,
        muteMode = (status1 and 0x80) != 0,
        impactEnabled = (status2 and 0x01) == 0, // inverted in legacy b.smali
        autoLock = (status2 and 0x02) != 0,
        trunkOpen = (status2 and 0x04) != 0,
        driveLock = (status2 and 0x08) != 0,
        ig1On = (status2 and 0x10) != 0,
        smartDoor = (status2 and 0x20) != 0,
        valetMode = (status2 and 0x40) != 0,
        alertOn = (status2 and 0x80) != 0,
        tempC = tempC,
        voltageV = voltageV
    )

    private fun decodeTemp(raw: Int): Int = when {
        raw == 0xFF -> -100
        (raw and 0x80) != 0 -> -(raw and 0x7F)
        else -> raw
    }

    private fun decodeVoltage(raw: Int): Float =
        if (raw in 0xA0..0xFF) -1.0f else ((raw * 0.1f) * 10f).roundToInt() / 10f

    private fun inferControlError(status1: Int, status2: Int): Int = when {
        (status1 and 0x04) != 0 -> 1
        (status2 and 0x10) != 0 -> 2
        (status1 and 0x01) != 0 -> 3
        (status2 and 0x04) != 0 -> 4
        (status1 and 0x10) != 0 -> 6
        else -> 8
    }

    private fun decodeEventInfo(cmd: Int, arg: Int, detail: Int): Triple<String, String, String> {
        val (etype, ename) = when (cmd) {
            0x62 -> "Control" to "LowBatteryStartup"
            0x63 -> "Alarm" to "UserCall"
            0x64 -> "Alarm" to "AutoDoorLock"
            0x65 -> "RemoteStartup" to "RemoteStartup"
            0x6B -> "Alarm" to "Impact"
            0x6F -> "Alarm" to "OutOfBound"
            0x70 -> "Alarm" to "EmergencyGuard"
            0x72 -> "Alarm" to "CheckConnection"
            0x76 -> "Alarm" to "Intrusion"
            else -> "Unknown" to "0x%02X".format(cmd)
        }
        val eval = when (cmd) {
            0x62, 0x65 -> if (arg == 0x73 || (arg == 0x41 && detail == 0)) "Success" else "Fail"
            0x63 -> if (arg == 0x73 || (arg == 0x41 && detail == 0)) "Success" else "On"
            0x64 -> if (arg == 0x6C) "Lock" else "Unlock"
            0x6B -> if (arg == 0x77) "Weak" else "Strong"
            0x6F -> when (arg) {
                0 -> "0"
                1 -> "100"
                2 -> "1000"
                else -> "10000"
            }
            0x70 -> "On"
            0x72 -> "Disconnected"
            0x76 -> when (arg) {
                0x64 -> "Door"
                0x74 -> "Trunk"
                else -> "Bonnet"
            }
            else -> "0x%02X".format(arg)
        }
        return Triple(etype, ename, eval)
    }
}

data class CarStatus(
    val doorOpen: Boolean = false,
    val doorLocked: Boolean = false,
    val engineOn: Boolean = false,
    val remoteStarted: Boolean = false,
    val hoodOpen: Boolean = false,
    val turboMode: Boolean = false,
    val muteMode: Boolean = false,
    val impactEnabled: Boolean = true,
    val autoLock: Boolean = false,
    val trunkOpen: Boolean = false,
    val driveLock: Boolean = false,
    val ig1On: Boolean = false,
    val smartDoor: Boolean = false,
    val valetMode: Boolean = false,
    val alertOn: Boolean = false,
    val tempC: Int = -100,
    val voltageV: Float = -1.0f
) {
    /**
     * Merges a newly received status frame while preserving the last known temperature or
     * voltage when the current frame doesn't carry that field (`tempC == -100` / `voltageV < 0`).
     */
    fun mergeWith(incoming: CarStatus): CarStatus = incoming.copy(
        tempC = if (incoming.tempC != -100) incoming.tempC else tempC,
        voltageV = if (incoming.voltageV >= 0f) incoming.voltageV else voltageV
    )
}

data class CarOptions(
    val startupTimeMin: Int = 10,
    val alertTimeSec: Int = 30,
    val turboTimeMin: Int = 1,
    val warmingUpMin: Int = 0,
    val lowBatLevel: Int = 0,
    val bcmVersion: Int = 0
) {
    fun toByte(): Int {
        var b = 0
        when (warmingUpMin) {
            15 -> b = b or 0x44
            10 -> b = b or 0x40
            7 -> b = b or 0x04
        }
        b = b or ((lowBatLevel and 0x03) shl 4)
        if (alertTimeSec == 60) b = b or 0x08
        if (turboTimeMin == 1) b = b or 0x02
        if (startupTimeMin == 10) b = b or 0x01
        return b and 0xFF
    }

    companion object {
        fun fromBytes(optByte: Int, bcmVersion: Int = 0): CarOptions {
            val warmMin = when (optByte and 0x44) {
                0x04 -> 7
                0x40 -> 10
                0x44 -> 15
                else -> 0
            }
            return CarOptions(
                startupTimeMin = if ((optByte and 0x01) != 0) 10 else 20,
                turboTimeMin = if ((optByte and 0x02) != 0) 1 else 2,
                alertTimeSec = if ((optByte and 0x08) != 0) 60 else 30,
                warmingUpMin = warmMin,
                lowBatLevel = (optByte ushr 4) and 0x03,
                bcmVersion = bcmVersion and 0xFF
            )
        }
    }
}
