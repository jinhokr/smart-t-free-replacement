package com.ucom.smartlink.car.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ucom.smartlink.car.R
import com.ucom.smartlink.car.battery.SmartChargerDecisionEngine
import com.ucom.smartlink.car.ble.BleEasyCarController
import com.ucom.smartlink.car.ble.BleProtocolCodec
import com.ucom.smartlink.car.ble.CarOptions
import com.ucom.smartlink.car.ble.ScannedBleDevice
import com.ucom.smartlink.car.config.ServerMode
import com.ucom.smartlink.car.location.LocationFixPolicy
import com.ucom.smartlink.car.location.OneShotLocationProvider
import com.ucom.smartlink.car.net.EzCarTcpClient
import com.ucom.smartlink.car.protocol.EzCar10Codec
import com.ucom.smartlink.car.protocol.EzCar10Crypto
import com.ucom.smartlink.car.ui.LocationWakeActivity
import com.ucom.smartlink.car.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Core always-on ForegroundService (`connectedDevice`) bridging:
 *   TCP EzCar10 Server <-> Priority BLE GATT Queue <-> BCM Hardware
 * plus Smart Charger control & WorkManager/Network survival.
 */
class CarBridgeForegroundService : Service() {
    inner class LocalBinder : Binder() {
        fun service(): CarBridgeForegroundService = this@CarBridgeForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var tcpClient: EzCarTcpClient
    private lateinit var bleController: BleEasyCarController
    private val chargerEngine = SmartChargerDecisionEngine()
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenWakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var activeUserId: String = ""

    @Volatile
    private var lastChargerOn: Boolean? = null

    @Volatile
    private var thermalLockout: Boolean = false

    @Volatile
    private var lastChargerEvalMs: Long = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            AppRuntime.logger(this@CarBridgeForegroundService).i(TAG, "Network available -> fast reconnect check")
            tcpClient.triggerImmediateReconnect()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250)
            if (level < 0) return
            val pct = (level * 100) / scale
            val tempC = tempTenths / 10.0f
            evaluateSmartCharger(pct, tempC, force = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        val logger = AppRuntime.logger(this)
        val settings = AppRuntime.settings(this)

        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartLinkCar::BridgeWakeLock").apply {
            setReferenceCounted(false)
        }
        @Suppress("DEPRECATION")
        screenWakeLock = pm.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "SmartLinkCar::LocationScreenWake"
        ).apply {
            setReferenceCounted(false)
        }

        bleController = BleEasyCarController(
            context = this,
            scope = serviceScope,
            logger = logger,
            onStateChanged = { phase, detail, devLabel ->
                AppRuntime.updateStatus {
                    it.copy(blePhase = phase, bleDetail = detail, bleDeviceLabel = devLabel)
                }
                refreshNotification()
                if (phase == LinkPhase.CONNECTED) {
                    lastChargerOn = null
                }
            },
            onStatusUpdated = { status ->
                syncDriveLocationTracking(status)
                if (tcpClient.isConnectedAndLoggedIn && activeUserId.isNotBlank()) {
                    serviceScope.launch {
                        val json = EzCar10Codec.buildUpdateCarStatusJson(
                            userId = activeUserId,
                            bleConnected = bleController.isAuthenticated,
                            status = status
                        )
                        tcpClient.sendJson(
                            EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES,
                            json
                        )
                    }
                }
            },
            onModuleEvent = { evt ->
                syncDriveLocationTracking(evt.status)
                if (tcpClient.isConnectedAndLoggedIn && activeUserId.isNotBlank()) {
                    serviceScope.launch {
                        val json = EzCar10Codec.buildNotiEventJson(
                            userId = activeUserId,
                            eventType = evt.eventType,
                            eventName = evt.eventName,
                            eventValue = evt.eventValue
                        )
                        tcpClient.sendJson(
                            EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES,
                            json
                        )
                    }
                }
            }
        )

        tcpClient = EzCarTcpClient(
            scope = serviceScope,
            logger = logger,
            onStateChanged = { phase, detail ->
                AppRuntime.updateStatus {
                    it.copy(serverPhase = phase, serverDetail = detail)
                }
                refreshNotification()
            },
            onServerRequest = { reqFlags, json ->
                handleServerRequest(reqFlags, json)
            }
        )

        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registerNetworkCallback()

        // Periodic 5-minute Smart Charger resync + config sync check
        serviceScope.launch {
            while (isActive) {
                delay(5 * 60 * 1000L)
                readBatteryAndEvaluate(force = true)
            }
        }

        logger.i(TAG, "CarBridgeForegroundService created (logging=${settings.currentConfig().onDemandLoggingEnabled})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()

        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                AppRuntime.settings(this).setServiceKeepRunning(false)
                ServiceWatchdogWorker.cancel(this)
                tcpClient.stop(sendLogout = true)
                bleController.stopConnectionLoop()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECONNECT_ALL, ACTION_START_OR_SYNC, null -> {
                applyCurrentConfig()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        isRunning = false
        OneShotLocationProvider.stopDriveTracking(this)
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(networkCallback)
        }
        tcpClient.stop(sendLogout = false)
        bleController.shutdown()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        releaseScreenWakeSafely()
        serviceScope.cancel()
        super.onDestroy()
    }

    fun applyCurrentConfig() {
        startForegroundCompat()
        val cfg = AppRuntime.settings(this).currentConfig()
        val profile = cfg.activeProfile()
        activeUserId = profile.userId

        AppRuntime.updateStatus {
            it.copy(serverMode = profile.mode)
        }

        if (profile.isLoggedIn && profile.hasValidEndpointAndAccount()) {
            AppRuntime.settings(this).setServiceKeepRunning(true)
            ServiceWatchdogWorker.schedule(this)
            tcpClient.start(profile)
        } else {
            tcpClient.stop(sendLogout = false)
        }

        if (!cfg.pairedBleAddress.isNullOrBlank() && hasBluetoothConnectPermission()) {
            bleController.startConnectionLoop(cfg.pairedBleAddress, cfg.bleAuthId)
        } else {
            bleController.stopConnectionLoop()
        }
        syncDriveLocationTracking(bleController.cachedStatus)
        readBatteryAndEvaluate(force = true)
    }

    private fun syncDriveLocationTracking(status: com.ucom.smartlink.car.ble.CarStatus) {
        val repo = AppRuntime.settings(this)
        val cfg = repo.currentConfig()
        val driving = status.engineOn || status.ig1On
        if (cfg.driveGpsHistoryEnabled && driving && OneShotLocationProvider.hasLocationPermission(this)) {
            OneShotLocationProvider.startDriveTracking(this) { fix ->
                repo.saveLastKnownGps(fix.lat, fix.lng, fix.accuracyM, fix.recordedAtMillis)
            }
        } else {
            OneShotLocationProvider.stopDriveTracking(this)
        }
    }

    fun switchServerMode(mode: ServerMode) {
        val repo = AppRuntime.settings(this)
        repo.setActiveServerMode(mode)
        applyCurrentConfig()
    }

    fun scanBleDevices(onFinished: () -> Unit): StateFlow<List<ScannedBleDevice>> {
        bleController.startScan(10_000L, onFinished)
        return bleController.scannedDevices
    }

    fun stopBleScan() {
        bleController.stopScan()
    }

    fun connectScannedDevice(address: String, name: String) {
        val repo = AppRuntime.settings(this)
        repo.savePairedBleDevice(address, name)
        bleController.stopScan()
        bleController.stopConnectionLoop()
        bleController.startConnectionLoop(address, repo.currentConfig().bleAuthId)
    }

    private suspend fun handleServerRequest(reqFlags: Int, json: JSONObject) {
        val cmd = json.optString("CMD", "")
        val cardata = json.optInt("CARDATA", 1)
        val logger = AppRuntime.logger(this)
        val wantsGpsHint = (cardata and 0x10) != 0
        acquireShortWakeLock(if (wantsGpsHint) 15_000L else 10_000L)

        try {
            when {
                cmd.equals("ReqCarTabStatus", ignoreCase = true) ||
                    cmd.equals("ReqCarStatus", ignoreCase = true) -> {
                    val wantsGps = (cardata and 0x10) != 0
                    val wantsStatusOrTab = (cardata and 0x03) != 0 || !wantsGps
                    val repo = AppRuntime.settings(this)
                    val cfg = repo.currentConfig()
                    val geoPoint = if (wantsGps) {
                        OneShotLocationProvider.fetchOnce(
                            context = this,
                            savedFallback = cfg.lastKnownGps,
                            useFallback = cfg.driveGpsHistoryEnabled,
                            timeoutMs = LocationFixPolicy.DEFAULT_QUERY_TIMEOUT_MS,
                            onBeforeActiveQuery = if (cfg.wakeScreenOnLocationEnabled) {
                                { wakeScreenForLocationQuery(logger) }
                            } else {
                                null
                            },
                            onAfterActiveQuery = if (cfg.wakeScreenOnLocationEnabled) {
                                { releaseScreenWakeSafely() }
                            } else {
                                null
                            },
                            onValidFix = { fix ->
                                if (cfg.driveGpsHistoryEnabled) {
                                    repo.saveLastKnownGps(fix.lat, fix.lng, fix.accuracyM, fix.recordedAtMillis)
                                }
                            }
                        ).also { pt ->
                            if (pt != null) {
                                val detail = pt.diagnostic.ifBlank {
                                    "provider=${pt.providerLabel}, acc=${pt.accuracyM.toInt()}m"
                                }
                                logger.i(
                                    TAG,
                                    "GPS ${if (pt.isCachedFallback) "직전저장" else "실시간"} 응답 ($detail)"
                                )
                            } else {
                                logger.w(
                                    TAG,
                                    "GPS 조회 실패 (권한=${OneShotLocationProvider.hasLocationPermission(this)}, 직전위치사용=${cfg.driveGpsHistoryEnabled})"
                                )
                            }
                        }
                    } else {
                        null
                    }
                    if (!wantsStatusOrTab) {
                        if (geoPoint != null) {
                            sendOkReply(
                                reqFlags,
                                cmd,
                                cardata,
                                bleController.cachedStatus,
                                bleController.cachedOptions,
                                includeBcmVersion = false,
                                gpsLat = geoPoint.lat,
                                gpsLng = geoPoint.lng,
                                gpsIsCached = geoPoint.isCachedFallback,
                                gpsTimestampMs = geoPoint.recordedAtMillis
                            )
                        } else {
                            sendErrorReply(reqFlags, cmd, cardata, 22, "차량폰 위치 권한 또는 GPS 신호가 없습니다")
                        }
                        return
                    }
                    val tabOnly = cmd.equals("ReqCarTabStatus", ignoreCase = true)
                    when (val res = bleController.requestStatus(tabOnly)) {
                        is BleEasyCarController.BleCommandResult.StatusOk -> {
                            sendOkReply(
                                reqFlags,
                                cmd,
                                cardata,
                                res.status,
                                bleController.cachedOptions,
                                includeBcmVersion = false,
                                gpsLat = geoPoint?.lat,
                                gpsLng = geoPoint?.lng,
                                gpsIsCached = geoPoint?.isCachedFallback ?: false,
                                gpsTimestampMs = geoPoint?.recordedAtMillis ?: 0L
                            )
                        }
                        is BleEasyCarController.BleCommandResult.TransportError -> {
                            sendErrorReply(reqFlags, cmd, cardata, res.err.code, res.err.message)
                        }
                        else -> sendErrorReply(reqFlags, cmd, cardata, 21, "상태 응답 오류")
                    }
                }

                cmd.equals("RemoteControl", ignoreCase = true) -> {
                    val ctrlName = json.optString("CONTROLNAME", "")
                    val ctrlVal = json.optString("CONTROLVALUE", "O")
                    if (ctrlName.isBlank()) return
                    logger.i(TAG, "RemoteControl $ctrlName=$ctrlVal")
                    when (val res = bleController.requestControl(ctrlName, ctrlVal)) {
                        is BleEasyCarController.BleCommandResult.ControlOk -> {
                            sendOkReply(reqFlags, cmd, cardata, res.ack.status, bleController.cachedOptions, includeBcmVersion = false)
                        }
                        is BleEasyCarController.BleCommandResult.ControlFailed -> {
                            sendErrorReply(reqFlags, cmd, cardata, res.ack.errorCode, "차량 제어 거부 (${res.ack.errorCode})")
                        }
                        is BleEasyCarController.BleCommandResult.TransportError -> {
                            sendErrorReply(reqFlags, cmd, cardata, res.err.code, res.err.message)
                        }
                        else -> Unit
                    }
                }

                cmd.equals("ChangeOption", ignoreCase = true) -> {
                    val optObj = json.optJSONObject("CAR_OPTION") ?: return
                    val nextOpts = CarOptions(
                        startupTimeMin = optObj.optInt("CAR_STARTUP_TIME", 10),
                        alertTimeSec = optObj.optInt("CAR_ALERT_TIME", 30),
                        turboTimeMin = optObj.optInt("CAR_TURBO_TIME", 1),
                        warmingUpMin = optObj.optInt("CAR_WARMINGUP", 0),
                        lowBatLevel = optObj.optInt("CAR_LOWBAT_TIME", 0),
                        bcmVersion = bleController.cachedOptions.bcmVersion
                    )
                    when (val res = bleController.requestOptionChange(nextOpts)) {
                        is BleEasyCarController.BleCommandResult.OptionOk -> {
                            sendOkReply(reqFlags, cmd, 4, bleController.cachedStatus, res.options, includeBcmVersion = true)
                        }
                        is BleEasyCarController.BleCommandResult.TransportError -> {
                            sendErrorReply(reqFlags, cmd, cardata, res.err.code, res.err.message)
                        }
                        else -> Unit
                    }
                }

                cmd.equals("ChangeSetting", ignoreCase = true) -> {
                    sendOkReply(reqFlags, cmd, 8, bleController.cachedStatus, bleController.cachedOptions, includeBcmVersion = false)
                }

                cmd.equals("UserCheck", ignoreCase = true) -> {
                    sendOkReply(reqFlags, cmd, 0, bleController.cachedStatus, bleController.cachedOptions, includeBcmVersion = false)
                }

                else -> logger.d(TAG, "Unhandled CMD=$cmd")
            }
        } finally {
            releaseShortWakeLock()
        }
    }

    private suspend fun sendOkReply(
        reqFlags: Int,
        cmd: String,
        cardata: Int,
        status: com.ucom.smartlink.car.ble.CarStatus,
        options: CarOptions,
        includeBcmVersion: Boolean,
        gpsLat: Double? = null,
        gpsLng: Double? = null,
        gpsIsCached: Boolean = false,
        gpsTimestampMs: Long = 0L
    ) {
        val okJson = EzCar10Codec.buildOkResponseJson(
            cmd = cmd,
            userId = activeUserId,
            carDataMask = cardata,
            bleConnected = bleController.isAuthenticated,
            status = status,
            options = options,
            includeBcmVersion = includeBcmVersion,
            gpsLat = gpsLat,
            gpsLng = gpsLng,
            gpsIsCached = gpsIsCached,
            gpsTimestampMs = gpsTimestampMs
        )
        val respFlags = reqFlags or EzCar10Crypto.FLAG_RESP_OK or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES
        tcpClient.sendJson(respFlags, okJson)
    }

    private suspend fun sendErrorReply(
        reqFlags: Int,
        cmd: String,
        cardata: Int,
        errorCode: Int,
        reason: String
    ) {
        val failJson = EzCar10Codec.buildErrorResponseJson(
            cmd = cmd,
            userId = activeUserId,
            carDataMask = cardata,
            bleConnected = bleController.isAuthenticated,
            errorCode = errorCode,
            reason = reason,
            status = bleController.cachedStatus
        )
        val respFlags = reqFlags or EzCar10Crypto.FLAG_RESP_FAIL or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES
        tcpClient.sendJson(respFlags, failJson)
    }

    private fun readBatteryAndEvaluate(force: Boolean) {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250) ?: 250) / 10.0f
        evaluateSmartCharger(pct, tempC, force)
    }

    private fun evaluateSmartCharger(phonePercent: Int, phoneTempC: Float, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastChargerEvalMs) < 25_000L) return
        lastChargerEvalMs = now

        val policy = AppRuntime.settings(this).currentConfig().chargerPolicy
        val volt = bleController.cachedStatus.voltageV
        val decision = chargerEngine.evaluate(
            policy = policy,
            phonePercent = phonePercent,
            phoneTempCelsius = phoneTempC,
            vehicleVoltageV = volt,
            currentChargerOn = if (force) null else lastChargerOn,
            thermalLockoutActive = thermalLockout
        )
        thermalLockout = decision.nextThermalLockout
        AppRuntime.updateStatus {
            it.copy(chargerSummary = chargerEngine.formatSummary(phonePercent, phoneTempC, decision))
        }
        if (decision.action != SmartChargerDecisionEngine.Action.HOLD && bleController.isAuthenticated) {
            val turnOn = decision.action == SmartChargerDecisionEngine.Action.TURN_ON
            serviceScope.launch {
                val ok = bleController.sendChargerCommand(turnOn)
                if (ok) {
                    lastChargerOn = turnOn
                    AppRuntime.logger(this@CarBridgeForegroundService)
                        .i(TAG, "SmartCharger -> ${if (turnOn) "ON" else "OFF"}: ${decision.reason}")
                }
            }
        }
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var flags = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (OneShotLocationProvider.hasLocationPermission(this)) {
                    flags = flags or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                flags
            } else {
                0
            }
            runCatching {
                if (fgsType != 0) startForeground(NOTIFICATION_ID, notification, fgsType)
                else startForeground(NOTIFICATION_ID, notification)
            }.onFailure {
                AppRuntime.logger(this).e(TAG, "startForeground failed: ${it.message}")
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SmartLink Car 연결 유지",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "차량 BLE 및 서버 통신을 백그라운드에서 유지합니다."
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun refreshNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val st = AppRuntime.statusFlow.value
        val intent = Intent(this, MainActivity::class.java)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_link_status)
            .setContentTitle("${getString(R.string.app_name)} (${st.serverMode.displayName})")
            .setContentText("서버: ${st.serverPhase.label} · 차량BT: ${st.blePhase.label}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm.registerNetworkCallback(req, networkCallback) }
    }

    private fun acquireShortWakeLock(timeoutMs: Long) {
        runCatching {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(timeoutMs)
            }
        }
    }

    private fun releaseShortWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun wakeScreenForLocationQuery(logger: com.ucom.smartlink.car.log.OnDemandLogger) {
        runCatching {
            if (screenWakeLock?.isHeld == false) {
                screenWakeLock?.acquire(2_500L)
            }
        }
        val launched = LocationWakeActivity.launch(this)
        logger.i(TAG, "GPS 위치 조회용 화면 깨우기 실행 (activityLaunched=$launched)")
    }

    private fun releaseScreenWakeSafely() {
        runCatching {
            if (screenWakeLock?.isHeld == true) {
                screenWakeLock?.release()
            }
        }
        LocationWakeActivity.finishIfActive()
    }

    companion object {
        private const val TAG = "SVC"
        private const val CHANNEL_ID = "smartlink_car_bridge"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START_OR_SYNC = "com.ucom.smartlink.car.ACTION_START_OR_SYNC"
        const val ACTION_RECONNECT_ALL = "com.ucom.smartlink.car.ACTION_RECONNECT_ALL"
        const val ACTION_STOP_SERVICE = "com.ucom.smartlink.car.ACTION_STOP_SERVICE"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
