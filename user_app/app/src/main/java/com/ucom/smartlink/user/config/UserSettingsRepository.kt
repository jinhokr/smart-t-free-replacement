package com.ucom.smartlink.user.config

import android.content.Context
import android.content.SharedPreferences
import com.ucom.smartlink.user.BuildConfig
import com.ucom.smartlink.user.protocol.CarOptionsState
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stores Personal and Company server accounts separately along with UI visibility
 * preferences, persisted BCM options/switches, alarm history, and snapshot cache.
 */
class UserSettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun currentConfig(): UserAppConfig {
        val activeMode = ServerMode.fromKey(prefs.getString(KEY_ACTIVE_MODE, ServerMode.COMPANY.storageKey))
        val cachedText = prefs.getString(KEY_CACHED_SUMMARY, null).orEmpty()
        val cachedAt = prefs.getLong(KEY_CACHED_AT_MS, 0L)
        val cachedSnapshot = if (cachedText.isNotBlank() && cachedAt > 0L) {
            CachedSnapshot(cachedText, cachedAt)
        } else {
            null
        }
        return UserAppConfig(
            activeServerMode = activeMode,
            personalProfile = readProfile(ServerMode.PERSONAL),
            companyProfile = readProfile(ServerMode.COMPANY),
            uiPreferences = UserUiPreferences(
                showTrunkButton = prefs.getBoolean(KEY_SHOW_TRUNK, true),
                showValetButton = prefs.getBoolean(KEY_SHOW_VALET, false),
                showLocationButton = prefs.getBoolean(KEY_SHOW_LOCATION, false),
                showAux1Button = prefs.getBoolean(KEY_SHOW_AUX1, false),
                aux1Label = prefs.getString(KEY_AUX1_LABEL, "AUX 1").orEmpty().ifBlank { "AUX 1" },
                showAux2Button = prefs.getBoolean(KEY_SHOW_AUX2, false),
                aux2Label = prefs.getString(KEY_AUX2_LABEL, "AUX 2").orEmpty().ifBlank { "AUX 2" },
                persistentNotificationEnabled = prefs.getBoolean(KEY_PERSISTENT_NOTI, false)
            ),
            lastCachedSnapshot = cachedSnapshot,
            savedCarOptions = loadCarOptions(activeMode),
            savedCarSwitches = loadCarSwitches(activeMode)
        )
    }

    fun readProfile(mode: ServerMode): ServerProfile {
        val prefix = mode.storageKey
        val defaultHost = if (mode == ServerMode.COMPANY) COMPANY_DEFAULT_HOST else BuildConfig.DEFAULT_PERSONAL_HOST
        val defaultPort = if (mode == ServerMode.COMPANY) DEFAULT_PORT else BuildConfig.DEFAULT_PERSONAL_PORT
        return ServerProfile(
            mode = mode,
            host = prefs.getString("${prefix}_host", defaultHost).orEmpty().trim().ifEmpty { defaultHost },
            port = prefs.getInt("${prefix}_port", defaultPort).let { if (it in 1..65535) it else DEFAULT_PORT },
            userId = prefs.getString("${prefix}_user_id", "").orEmpty().trim(),
            password = prefs.getString("${prefix}_password", "").orEmpty(),
            isLoggedIn = prefs.getBoolean("${prefix}_logged_in", false)
        )
    }

    fun saveLoginProfile(profile: ServerProfile) {
        val prefix = profile.mode.storageKey
        prefs.edit()
            .putString(KEY_ACTIVE_MODE, profile.mode.storageKey)
            .putString("${prefix}_host", profile.host.trim())
            .putInt("${prefix}_port", profile.port)
            .putString("${prefix}_user_id", profile.userId.trim())
            .putString("${prefix}_password", profile.password)
            .putBoolean("${prefix}_logged_in", true)
            .apply()
    }

    fun switchServerMode(mode: ServerMode): ServerProfile {
        prefs.edit().putString(KEY_ACTIVE_MODE, mode.storageKey).apply()
        return readProfile(mode)
    }

    fun updateUiPreferences(transform: (UserUiPreferences) -> UserUiPreferences) {
        val updated = transform(currentConfig().uiPreferences)
        prefs.edit()
            .putBoolean(KEY_SHOW_TRUNK, updated.showTrunkButton)
            .putBoolean(KEY_SHOW_VALET, updated.showValetButton)
            .putBoolean(KEY_SHOW_LOCATION, updated.showLocationButton)
            .putBoolean(KEY_SHOW_AUX1, updated.showAux1Button)
            .putString(KEY_AUX1_LABEL, updated.aux1Label.trim().ifEmpty { "AUX 1" })
            .putBoolean(KEY_SHOW_AUX2, updated.showAux2Button)
            .putString(KEY_AUX2_LABEL, updated.aux2Label.trim().ifEmpty { "AUX 2" })
            .putBoolean(KEY_PERSISTENT_NOTI, updated.persistentNotificationEnabled)
            .apply()
    }

    fun loadCarOptions(mode: ServerMode): CarOptionsState {
        val p = "${mode.storageKey}_opt"
        val hasSaved = prefs.getBoolean("${p}_saved", false)
        return CarOptionsState(
            isLoaded = hasSaved,
            startupTimeMin = prefs.getInt("${p}_startup_min", 10),
            alertTimeSec = prefs.getInt("${p}_alert_sec", 30),
            turboTimeMin = prefs.getInt("${p}_turbo_min", 1),
            warmingUpMin = prefs.getInt("${p}_warming_min", 0),
            lowBatLevel = prefs.getInt("${p}_lowbat_lvl", 0).coerceIn(0, 3),
            bcmVersion = prefs.getInt("${p}_bcm_ver", 0)
        )
    }

    fun saveCarOptions(mode: ServerMode, options: CarOptionsState) {
        val p = "${mode.storageKey}_opt"
        prefs.edit()
            .putBoolean("${p}_saved", true)
            .putInt("${p}_startup_min", options.startupTimeMin)
            .putInt("${p}_alert_sec", options.alertTimeSec)
            .putInt("${p}_turbo_min", options.turboTimeMin)
            .putInt("${p}_warming_min", options.warmingUpMin)
            .putInt("${p}_lowbat_lvl", options.lowBatLevel.coerceIn(0, 3))
            .putInt("${p}_bcm_ver", options.bcmVersion)
            .apply()
    }

    fun loadCarSwitches(mode: ServerMode): CarSwitchState {
        val p = "${mode.storageKey}_sw"
        val hasSaved = prefs.getBoolean("${p}_saved", false)
        return CarSwitchState(
            muteMode = prefs.getBoolean("${p}_mute", false),
            valetMode = prefs.getBoolean("${p}_valet", false),
            impactEnabled = prefs.getBoolean("${p}_impact", false),
            autoLock = prefs.getBoolean("${p}_autolock", false),
            turboMode = prefs.getBoolean("${p}_turbo", false),
            smartDoor = prefs.getBoolean("${p}_smartdoor", false),
            hasSavedState = hasSaved
        )
    }

    fun saveCarSwitches(mode: ServerMode, state: CarSwitchState) {
        val p = "${mode.storageKey}_sw"
        prefs.edit()
            .putBoolean("${p}_saved", true)
            .putBoolean("${p}_mute", state.muteMode)
            .putBoolean("${p}_valet", state.valetMode)
            .putBoolean("${p}_impact", state.impactEnabled)
            .putBoolean("${p}_autolock", state.autoLock)
            .putBoolean("${p}_turbo", state.turboMode)
            .putBoolean("${p}_smartdoor", state.smartDoor)
            .apply()
    }

    fun loadAlarmHistory(): List<AlarmEntry> {
        val raw = prefs.getString(KEY_ALARM_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        AlarmEntry(
                            title = obj.optString("title", ""),
                            detail = obj.optString("detail", ""),
                            isError = obj.optBoolean("isError", false),
                            timestampMillis = obj.optLong("ts", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun appendAlarmHistory(entry: AlarmEntry): List<AlarmEntry> {
        val updated = (listOf(entry) + loadAlarmHistory()).take(MAX_ALARM_ENTRIES)
        val arr = JSONArray()
        updated.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("detail", item.detail)
                    put("isError", item.isError)
                    put("ts", item.timestampMillis)
                }
            )
        }
        prefs.edit().putString(KEY_ALARM_HISTORY, arr.toString()).apply()
        return updated
    }

    fun clearAlarmHistory() {
        prefs.edit().remove(KEY_ALARM_HISTORY).apply()
    }

    fun saveCachedSnapshot(summaryText: String, updatedAtMillis: Long) {
        prefs.edit()
            .putString(KEY_CACHED_SUMMARY, summaryText)
            .putLong(KEY_CACHED_AT_MS, updatedAtMillis)
            .apply()
    }

    fun logoutActiveServer() {
        val active = currentConfig().activeServerMode.storageKey
        prefs.edit()
            .putBoolean("${active}_logged_in", false)
            .putString("${active}_password", "")
            .apply()
    }

    fun resetAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val COMPANY_DEFAULT_HOST = "222.122.43.87"
        const val DEFAULT_PORT = 19101
        private const val MAX_ALARM_ENTRIES = 25
        private const val PREFS_NAME = "smart_user_settings"
        private const val KEY_ACTIVE_MODE = "active_server_mode"
        private const val KEY_SHOW_TRUNK = "show_trunk_button"
        private const val KEY_SHOW_VALET = "show_valet_button"
        private const val KEY_SHOW_LOCATION = "show_location_button"
        private const val KEY_SHOW_AUX1 = "show_aux1_button"
        private const val KEY_AUX1_LABEL = "aux1_label"
        private const val KEY_SHOW_AUX2 = "show_aux2_button"
        private const val KEY_AUX2_LABEL = "aux2_label"
        private const val KEY_PERSISTENT_NOTI = "persistent_notification_enabled"
        private const val KEY_CACHED_SUMMARY = "cached_status_summary"
        private const val KEY_CACHED_AT_MS = "cached_status_at_ms"
        private const val KEY_ALARM_HISTORY = "alarm_history_json"
    }
}
