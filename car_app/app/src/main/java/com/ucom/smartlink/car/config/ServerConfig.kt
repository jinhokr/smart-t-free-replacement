package com.ucom.smartlink.car.config

import java.security.SecureRandom

enum class ServerMode(val storageKey: String, val displayName: String) {
    PERSONAL("personal", "개인 서버"),
    COMPANY("company", "기존 서버");

    companion object {
        fun fromKey(key: String?): ServerMode =
            entries.firstOrNull { it.storageKey == key } ?: COMPANY
    }
}

data class ServerProfile(
    val mode: ServerMode,
    val host: String,
    val port: Int,
    val userId: String,
    val password: String,
    val isLoggedIn: Boolean = false
) {
    fun hasValidEndpointAndAccount(): Boolean =
        host.isNotBlank() && port in 1..65535 && userId.isNotBlank() && password.isNotBlank()

    fun displaySummary(): String {
        val idLabel = userId.ifBlank { "-" }
        return if (mode == ServerMode.COMPANY) {
            "${mode.displayName} · ID: $idLabel"
        } else {
            "${mode.displayName} ($host:$port) · ID: $idLabel"
        }
    }
}

data class ChargerPolicy(
    val enabled: Boolean = true,
    val startChargePercent: Int = 55,
    val stopChargePercent: Int = 85,
    val maxTempCelsius: Float = 45.0f,
    val resumeTempCelsius: Float = 40.0f,
    val minVehicleVoltage: Float = 11.8f,
    val vehicleVoltageGuardEnabled: Boolean = true,
    val emergencyLowPhonePercent: Int = 20
)

data class LastKnownGps(
    val lat: Double,
    val lng: Double,
    val accuracyM: Float,
    val recordedAtMillis: Long
) {
    fun isValid(): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)
}

data class CarAppConfig(
    val activeServerMode: ServerMode,
    val personalProfile: ServerProfile,
    val companyProfile: ServerProfile,
    val bleAuthId: String,
    val pairedBleAddress: String?,
    val pairedBleName: String?,
    val onDemandLoggingEnabled: Boolean,
    val serviceKeepRunning: Boolean,
    val chargerPolicy: ChargerPolicy,
    val driveGpsHistoryEnabled: Boolean = true,
    val wakeScreenOnLocationEnabled: Boolean = false,
    val lastKnownGps: LastKnownGps? = null
) {
    fun activeProfile(): ServerProfile = when (activeServerMode) {
        ServerMode.PERSONAL -> personalProfile
        ServerMode.COMPANY -> companyProfile
    }
}

object BleAuthIdUtils {
    private val HEX_REGEX = Regex("^[0-9a-fA-F]{8}$")
    private val RANDOM = SecureRandom()

    fun isValid(id: String?): Boolean = !id.isNullOrBlank() && HEX_REGEX.matches(id.trim())

    fun normalize(id: String): String = id.trim().lowercase()

    fun generateRandom8Hex(): String {
        val bytes = ByteArray(4)
        RANDOM.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
