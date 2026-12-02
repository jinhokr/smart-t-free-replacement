package com.ucom.smartlink.user.config

import com.ucom.smartlink.user.protocol.CarOptionsState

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

data class UserUiPreferences(
    val showTrunkButton: Boolean = true,
    val showValetButton: Boolean = false,
    val showLocationButton: Boolean = false,
    val showAux1Button: Boolean = false,
    val aux1Label: String = "AUX 1",
    val showAux2Button: Boolean = false,
    val aux2Label: String = "AUX 2",
    val persistentNotificationEnabled: Boolean = false
)

data class CarSwitchState(
    val muteMode: Boolean = false,
    val valetMode: Boolean = false,
    val impactEnabled: Boolean = false,
    val autoLock: Boolean = false,
    val turboMode: Boolean = false,
    val smartDoor: Boolean = false,
    val hasSavedState: Boolean = false
)

data class AlarmEntry(
    val title: String,
    val detail: String,
    val isError: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class CachedSnapshot(
    val summaryText: String,
    val updatedAtMillis: Long
)

data class UserAppConfig(
    val activeServerMode: ServerMode,
    val personalProfile: ServerProfile,
    val companyProfile: ServerProfile,
    val uiPreferences: UserUiPreferences,
    val lastCachedSnapshot: CachedSnapshot?,
    val savedCarOptions: CarOptionsState,
    val savedCarSwitches: CarSwitchState
) {
    fun activeProfile(): ServerProfile = when (activeServerMode) {
        ServerMode.PERSONAL -> personalProfile
        ServerMode.COMPANY -> companyProfile
    }
}
