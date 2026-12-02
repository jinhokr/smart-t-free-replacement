package com.ucom.smartlink.car.config

import android.content.Context
import android.content.SharedPreferences
import com.ucom.smartlink.car.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Separated storage for Personal vs Company server profiles, BLE credentials,
 * on-demand logging toggle, and Smart Charger thresholds.
 */
class AppSettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _configFlow = MutableStateFlow(loadConfig())
    val configFlow: StateFlow<CarAppConfig> = _configFlow.asStateFlow()

    @Synchronized
    fun currentConfig(): CarAppConfig = _configFlow.value

    @Synchronized
    fun setActiveServerMode(mode: ServerMode) {
        prefs.edit().putString(KEY_ACTIVE_MODE, mode.storageKey).apply()
        refresh()
    }

    @Synchronized
    fun saveProfile(profile: ServerProfile) {
        val prefix = profile.mode.storageKey
        prefs.edit()
            .putString("${prefix}_host", profile.host.trim())
            .putInt("${prefix}_port", profile.port)
            .putString("${prefix}_user_id", profile.userId.trim())
            .putString("${prefix}_password", profile.password)
            .putBoolean("${prefix}_logged_in", profile.isLoggedIn)
            .apply()
        refresh()
    }

    @Synchronized
    fun setLoggedIn(mode: ServerMode, loggedIn: Boolean) {
        prefs.edit()
            .putBoolean("${mode.storageKey}_logged_in", loggedIn)
            .apply()
        refresh()
    }

    @Synchronized
    fun setServiceKeepRunning(keepRunning: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_RUNNING, keepRunning).apply()
        refresh()
    }

    @Synchronized
    fun setBleAuthId(authId: String) {
        val normalized = BleAuthIdUtils.normalize(authId)
        require(BleAuthIdUtils.isValid(normalized)) { "BLE 인증 ID는 16진수 8자리여야 합니다." }
        prefs.edit().putString(KEY_BLE_AUTH_ID, normalized).apply()
        refresh()
    }

    @Synchronized
    fun savePairedBleDevice(address: String?, name: String?) {
        prefs.edit()
            .putString(KEY_BLE_ADDRESS, address)
            .putString(KEY_BLE_NAME, name)
            .apply()
        refresh()
    }

    @Synchronized
    fun setOnDemandLogging(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOGGING_ENABLED, enabled).apply()
        refresh()
    }

    @Synchronized
    fun setDriveGpsHistoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DRIVE_GPS_HISTORY, enabled).apply()
        refresh()
    }

    @Synchronized
    fun setWakeScreenOnLocationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_SCREEN_ON_LOCATION, enabled).apply()
        refresh()
    }

    @Synchronized
    fun saveLastKnownGps(lat: Double, lng: Double, accuracyM: Float, recordedAtMillis: Long) {
        if (lat == 0.0 && lng == 0.0) return
        prefs.edit()
            .putString(KEY_LAST_GPS_LAT, lat.toString())
            .putString(KEY_LAST_GPS_LNG, lng.toString())
            .putFloat(KEY_LAST_GPS_ACC, accuracyM)
            .putLong(KEY_LAST_GPS_AT, recordedAtMillis)
            .apply()
        refresh()
    }

    @Synchronized
    fun saveChargerPolicy(policy: ChargerPolicy) {
        prefs.edit()
            .putBoolean(KEY_CHG_ENABLED, policy.enabled)
            .putInt(KEY_CHG_START_PCT, policy.startChargePercent.coerceIn(15, 90))
            .putInt(KEY_CHG_STOP_PCT, policy.stopChargePercent.coerceIn(30, 100))
            .putFloat(KEY_CHG_MAX_TEMP, policy.maxTempCelsius.coerceIn(35f, 60f))
            .putFloat(KEY_CHG_MIN_VOLT, policy.minVehicleVoltage.coerceIn(10.5f, 13.0f))
            .putBoolean(KEY_CHG_VOLT_GUARD, policy.vehicleVoltageGuardEnabled)
            .apply()
        refresh()
    }

    @Synchronized
    fun logoutActiveServer() {
        val mode = currentConfig().activeServerMode
        prefs.edit()
            .putBoolean("${mode.storageKey}_logged_in", false)
            .putBoolean(KEY_KEEP_RUNNING, false)
            .apply()
        refresh()
    }

    @Synchronized
    fun resetAllSettings() {
        val preservedAuthId = prefs.getString(KEY_BLE_AUTH_ID, null)
        prefs.edit().clear().apply()
        if (BleAuthIdUtils.isValid(preservedAuthId)) {
            prefs.edit().putString(KEY_BLE_AUTH_ID, preservedAuthId).apply()
        }
        refresh()
    }

    private fun refresh() {
        _configFlow.value = loadConfig()
    }

    private fun loadConfig(): CarAppConfig {
        var authId = prefs.getString(KEY_BLE_AUTH_ID, null)
        if (!BleAuthIdUtils.isValid(authId)) {
            authId = BleAuthIdUtils.generateRandom8Hex()
            prefs.edit().putString(KEY_BLE_AUTH_ID, authId).apply()
        }

        val activeMode = ServerMode.fromKey(prefs.getString(KEY_ACTIVE_MODE, ServerMode.COMPANY.storageKey))
        val personal = ServerProfile(
            mode = ServerMode.PERSONAL,
            host = prefs.getString("personal_host", BuildConfig.DEFAULT_PERSONAL_HOST) ?: "",
            port = prefs.getInt("personal_port", BuildConfig.DEFAULT_PERSONAL_PORT),
            userId = prefs.getString("personal_user_id", "") ?: "",
            password = prefs.getString("personal_password", "") ?: "",
            isLoggedIn = prefs.getBoolean("personal_logged_in", false)
        )
        val company = ServerProfile(
            mode = ServerMode.COMPANY,
            host = prefs.getString("company_host", DEFAULT_COMPANY_HOST) ?: DEFAULT_COMPANY_HOST,
            port = prefs.getInt("company_port", DEFAULT_PORT),
            userId = prefs.getString("company_user_id", "") ?: "",
            password = prefs.getString("company_password", "") ?: "",
            isLoggedIn = prefs.getBoolean("company_logged_in", false)
        )

        val chargerPolicy = ChargerPolicy(
            enabled = prefs.getBoolean(KEY_CHG_ENABLED, true),
            startChargePercent = prefs.getInt(KEY_CHG_START_PCT, 55),
            stopChargePercent = prefs.getInt(KEY_CHG_STOP_PCT, 85),
            maxTempCelsius = prefs.getFloat(KEY_CHG_MAX_TEMP, 45.0f),
            resumeTempCelsius = (prefs.getFloat(KEY_CHG_MAX_TEMP, 45.0f) - 5.0f).coerceAtLeast(30f),
            minVehicleVoltage = prefs.getFloat(KEY_CHG_MIN_VOLT, 11.8f),
            vehicleVoltageGuardEnabled = prefs.getBoolean(KEY_CHG_VOLT_GUARD, true)
        )

        val lastLat = prefs.getString(KEY_LAST_GPS_LAT, null)?.toDoubleOrNull()
        val lastLng = prefs.getString(KEY_LAST_GPS_LNG, null)?.toDoubleOrNull()
        val lastAt = prefs.getLong(KEY_LAST_GPS_AT, 0L)
        val lastAcc = prefs.getFloat(KEY_LAST_GPS_ACC, 999f)
        val lastGps = if (lastLat != null && lastLng != null && lastAt > 0L) {
            LastKnownGps(lastLat, lastLng, lastAcc, lastAt).takeIf { it.isValid() }
        } else {
            null
        }

        return CarAppConfig(
            activeServerMode = activeMode,
            personalProfile = personal,
            companyProfile = company,
            bleAuthId = authId!!,
            pairedBleAddress = prefs.getString(KEY_BLE_ADDRESS, null),
            pairedBleName = prefs.getString(KEY_BLE_NAME, null),
            onDemandLoggingEnabled = prefs.getBoolean(KEY_LOGGING_ENABLED, false),
            serviceKeepRunning = prefs.getBoolean(KEY_KEEP_RUNNING, false),
            chargerPolicy = chargerPolicy,
            driveGpsHistoryEnabled = prefs.getBoolean(KEY_DRIVE_GPS_HISTORY, true),
            wakeScreenOnLocationEnabled = prefs.getBoolean(KEY_WAKE_SCREEN_ON_LOCATION, false),
            lastKnownGps = lastGps
        )
    }

    companion object {
        private const val PREFS_NAME = "smartlink_car_config"
        const val DEFAULT_COMPANY_HOST = "222.122.43.87"
        const val DEFAULT_PORT = 19101

        private const val KEY_ACTIVE_MODE = "active_server_mode"
        private const val KEY_BLE_AUTH_ID = "ble_auth_id"
        private const val KEY_BLE_ADDRESS = "ble_address"
        private const val KEY_BLE_NAME = "ble_name"
        private const val KEY_LOGGING_ENABLED = "on_demand_logging"
        private const val KEY_KEEP_RUNNING = "service_keep_running"
        private const val KEY_DRIVE_GPS_HISTORY = "drive_gps_history_enabled"
        private const val KEY_WAKE_SCREEN_ON_LOCATION = "wake_screen_on_location_enabled"
        private const val KEY_LAST_GPS_LAT = "last_gps_lat"
        private const val KEY_LAST_GPS_LNG = "last_gps_lng"
        private const val KEY_LAST_GPS_ACC = "last_gps_acc"
        private const val KEY_LAST_GPS_AT = "last_gps_at"

        private const val KEY_CHG_ENABLED = "chg_enabled"
        private const val KEY_CHG_START_PCT = "chg_start_pct"
        private const val KEY_CHG_STOP_PCT = "chg_stop_pct"
        private const val KEY_CHG_MAX_TEMP = "chg_max_temp"
        private const val KEY_CHG_MIN_VOLT = "chg_min_volt"
        private const val KEY_CHG_VOLT_GUARD = "chg_volt_guard"
    }
}
