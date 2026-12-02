package com.ucom.smartlink.user.service

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.ucom.smartlink.user.config.AlarmEntry
import com.ucom.smartlink.user.config.CarSwitchState
import com.ucom.smartlink.user.config.ServerMode
import com.ucom.smartlink.user.config.ServerProfile
import com.ucom.smartlink.user.config.UserSettingsRepository
import com.ucom.smartlink.user.net.TcpStage
import com.ucom.smartlink.user.net.UserTcpClient
import com.ucom.smartlink.user.protocol.CarGpsPoint
import com.ucom.smartlink.user.protocol.CarOptionsState
import com.ucom.smartlink.user.protocol.ServerMessage
import com.ucom.smartlink.user.protocol.UserProtocolCodec
import com.ucom.smartlink.user.protocol.VehicleStatusState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class ConnectionStage(val label: String) {
    DISCONNECTED("연결 안 됨"),
    CONNECTING_SERVER("서버 연결 중"),
    CHECKING_CAR("차량앱 확인 중"),
    CAR_OFFLINE("차량앱 오프라인"),
    CAR_BT_DISCONNECTED("차량 BT 미연결"),
    READY("접속 완료"),
    AUTH_ERROR("인증 실패")
}

data class BannerFeedback(
    val message: String,
    val isError: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

class UserSessionManager(context: Context) {
    private val appContext = context.applicationContext
    val settings = UserSettingsRepository(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val tcpClient = UserTcpClient(
        scope = scope,
        onStageChanged = ::handleTcpStageChanged,
        onPacketReceived = ::handlePacketReceived
    )

    private val initialConfig = settings.currentConfig()

    private val _stage = MutableStateFlow(ConnectionStage.DISCONNECTED)
    val stage: StateFlow<ConnectionStage> = _stage.asStateFlow()

    private val _stageDetail = MutableStateFlow("서버 연결 대기 중")
    val stageDetail: StateFlow<String> = _stageDetail.asStateFlow()

    private val _activeProfile = MutableStateFlow(initialConfig.activeProfile())
    val activeProfile: StateFlow<ServerProfile> = _activeProfile.asStateFlow()

    private val _vehicleStatus = MutableStateFlow(VehicleStatusState(isFresh = false))
    val vehicleStatus: StateFlow<VehicleStatusState> = _vehicleStatus.asStateFlow()

    private val _carOptions = MutableStateFlow(initialConfig.savedCarOptions)
    val carOptions: StateFlow<CarOptionsState> = _carOptions.asStateFlow()

    private val _carSwitches = MutableStateFlow(initialConfig.savedCarSwitches)
    val carSwitches: StateFlow<CarSwitchState> = _carSwitches.asStateFlow()

    private val _inFlightCommand = MutableStateFlow<String?>(null)
    val inFlightCommand: StateFlow<String?> = _inFlightCommand.asStateFlow()

    private val _toastEvent = MutableSharedFlow<BannerFeedback>(extraBufferCapacity = 12)
    val toastEvent: SharedFlow<BannerFeedback> = _toastEvent.asSharedFlow()

    private val _alarmHistory = MutableStateFlow(settings.loadAlarmHistory())
    val alarmHistory: StateFlow<List<AlarmEntry>> = _alarmHistory.asStateFlow()

    private val _carLocation = MutableStateFlow<CarGpsPoint?>(null)
    val carLocation: StateFlow<CarGpsPoint?> = _carLocation.asStateFlow()

    private val _foregroundActive = MutableStateFlow(false)
    private var idleDisconnectJob: Job? = null
    private var commandTimeoutJob: Job? = null
    private var locationTimeoutJob: Job? = null
    private var pendingLocationCallback: ((Result<CarGpsPoint>) -> Unit)? = null
    private var lastAutoRefreshMillis: Long = 0L

    fun onForegroundChanged(isForeground: Boolean) {
        _foregroundActive.value = isForeground
        if (isForeground) {
            idleDisconnectJob?.cancel()
            idleDisconnectJob = null
            val config = settings.currentConfig()
            val profile = config.activeProfile()
            _activeProfile.value = profile
            if (!profile.hasValidEndpointAndAccount() || !profile.isLoggedIn) {
                return
            }
            if (!tcpClient.isConnectedAndLoggedIn) {
                if (_stage.value == ConnectionStage.DISCONNECTED || _stage.value == ConnectionStage.AUTH_ERROR) {
                    connectActiveProfile()
                } else {
                    tcpClient.triggerImmediateReconnect()
                }
            } else {
                val now = System.currentTimeMillis()
                if (now - lastAutoRefreshMillis >= AUTO_REFRESH_COOLDOWN_MS) {
                    refreshStatus(isAuto = true)
                }
            }
        } else {
            val persistent = settings.currentConfig().uiPreferences.persistentNotificationEnabled
            if (!persistent) {
                idleDisconnectJob?.cancel()
                idleDisconnectJob = scope.launch {
                    delay(BACKGROUND_GRACE_MS)
                    if (!_foregroundActive.value && !settings.currentConfig().uiPreferences.persistentNotificationEnabled) {
                        disconnect(sendLogout = true)
                    }
                }
            }
        }
    }

    fun connectActiveProfile() {
        val profile = settings.currentConfig().activeProfile()
        _activeProfile.value = profile
        _carOptions.value = settings.loadCarOptions(profile.mode)
        _carSwitches.value = settings.loadCarSwitches(profile.mode)
        if (!profile.hasValidEndpointAndAccount() || !profile.isLoggedIn) {
            _stage.value = ConnectionStage.DISCONNECTED
            _stageDetail.value = "로그인이 필요합니다"
            return
        }
        _vehicleStatus.value = VehicleStatusState(isFresh = false)
        clearInFlight()
        tcpClient.start(profile)
    }

    fun switchServerAndReconnect(mode: ServerMode) {
        val next = settings.switchServerMode(mode)
        _activeProfile.value = next
        _carOptions.value = settings.loadCarOptions(mode)
        _carSwitches.value = settings.loadCarSwitches(mode)
        _carLocation.value = null
        if (next.hasValidEndpointAndAccount() && next.isLoggedIn) {
            connectActiveProfile()
        } else {
            disconnect(sendLogout = true)
        }
    }

    fun syncKeepAliveServiceState() {
        val cfg = settings.currentConfig()
        val persistent = cfg.uiPreferences.persistentNotificationEnabled
        val profile = cfg.activeProfile()
        if (persistent && profile.isLoggedIn && profile.hasValidEndpointAndAccount()) {
            idleDisconnectJob?.cancel()
            UserKeepAliveService.start(appContext)
            if (!tcpClient.isConnectedAndLoggedIn) {
                connectActiveProfile()
            }
        } else {
            UserKeepAliveService.stop(appContext)
            if (!_foregroundActive.value) {
                disconnect(sendLogout = true)
            }
        }
    }

    fun disconnect(sendLogout: Boolean = false) {
        clearInFlight()
        cancelLocationRequest(Result.failure(IllegalStateException("연결이 종료되었습니다.")))
        tcpClient.stop(sendLogout = sendLogout)
        _vehicleStatus.value = VehicleStatusState(isFresh = false)
        // Preserve persisted saved options & switches so offline screen never resets to defaults!
        val mode = _activeProfile.value.mode
        _carOptions.value = settings.loadCarOptions(mode)
        _carSwitches.value = settings.loadCarSwitches(mode)
        _stage.value = ConnectionStage.DISCONNECTED
        _stageDetail.value = "연결 종료됨"
    }

    fun logoutCurrentServer() {
        settings.logoutActiveServer()
        settings.updateUiPreferences { it.copy(persistentNotificationEnabled = false) }
        UserKeepAliveService.stop(appContext)
        disconnect(sendLogout = true)
        _activeProfile.value = settings.currentConfig().activeProfile()
    }

    fun resetAllSettings() {
        UserKeepAliveService.stop(appContext)
        disconnect(sendLogout = true)
        settings.resetAll()
        val cfg = settings.currentConfig()
        _activeProfile.value = cfg.activeProfile()
        _carOptions.value = cfg.savedCarOptions
        _carSwitches.value = cfg.savedCarSwitches
        _alarmHistory.value = emptyList()
    }

    fun clearAlarmHistory() {
        settings.clearAlarmHistory()
        _alarmHistory.value = emptyList()
    }

    fun refreshStatus(isAuto: Boolean = false): Boolean {
        val profile = _activeProfile.value
        if (!tcpClient.isConnectedAndLoggedIn || !profile.hasValidEndpointAndAccount()) {
            if (!isAuto) {
                emitToast("서버에 연결된 후 다시 시도해 주세요", isError = true)
            }
            return false
        }
        if (_inFlightCommand.value != null) return false

        lastAutoRefreshMillis = System.currentTimeMillis()
        if (!_vehicleStatus.value.isFresh || _stage.value == ConnectionStage.CAR_OFFLINE) {
            _stage.value = ConnectionStage.CHECKING_CAR
            _stageDetail.value = "${profile.mode.displayName} · 차량앱 상태 확인 중..."
        }
        beginInFlight(
            label = if (isAuto) "차량 상태 확인 중..." else "최신 상태 조회 중...",
            timeoutMs = NORMAL_COMMAND_TIMEOUT_MS
        )
        scope.launch {
            val ok = tcpClient.sendCommandJson(
                UserProtocolCodec.buildReqCarStatusJson(
                    userId = profile.userId,
                    carDataMask = UserProtocolCodec.CARDATA_STATUS_AND_OPTION
                )
            )
            if (!ok) {
                clearInFlight()
                emitToast("서버 전송에 실패했습니다", isError = true, recordAlarm = !isAuto, alarmTitle = "상태 조회 실패")
            }
        }
        return true
    }

    fun requestCarLocation(onResult: (Result<CarGpsPoint>) -> Unit) {
        val profile = _activeProfile.value
        if (!tcpClient.isConnectedAndLoggedIn || !profile.hasValidEndpointAndAccount()) {
            val err = IllegalStateException("서버에 연결된 후 위치를 조회해 주세요.")
            onResult(Result.failure(err))
            return
        }
        if (_stage.value == ConnectionStage.CAR_OFFLINE) {
            onResult(Result.failure(IllegalStateException("차량앱이 오프라인 상태입니다.")))
            return
        }
        pendingLocationCallback = onResult
        locationTimeoutJob?.cancel()
        locationTimeoutJob = scope.launch {
            delay(LOCATION_TIMEOUT_MS)
            val cb = pendingLocationCallback
            if (cb != null) {
                pendingLocationCallback = null
                cb(Result.failure(IllegalStateException("차량폰 위치 응답 시간이 초과되었습니다.")))
            }
        }
        scope.launch {
            val ok = tcpClient.sendCommandJson(
                UserProtocolCodec.buildReqCarStatusJson(
                    userId = profile.userId,
                    carDataMask = UserProtocolCodec.CARDATA_LOCATION
                )
            )
            if (!ok) {
                cancelLocationRequest(Result.failure(IllegalStateException("위치 조회 요청 전송에 실패했습니다.")))
            }
        }
    }

    fun sendControl(controlName: String, controlValue: String, displayLabel: String): Boolean {
        val profile = _activeProfile.value
        if (!tcpClient.isConnectedAndLoggedIn) {
            emitToast("서버 연결이 준비되지 않았습니다", isError = true)
            return false
        }
        if (_stage.value != ConnectionStage.READY) {
            emitToast("차량앱 접속 완료 후 실행해 주세요", isError = true)
            return false
        }
        val currentStatus = _vehicleStatus.value
        if (currentStatus.isKeyOnLocked() && isMainDriveControl(controlName)) {
            emitToast("시동/키 ON 중에는 안전을 위해 잠겨 있습니다", isError = true)
            return false
        }
        if (_inFlightCommand.value != null) {
            return false
        }

        val timeoutMs = if (controlName == "CAR_REMOTESTARTUP" || controlName == "CAR_DOORLOCK") {
            CONTROL_COMMAND_TIMEOUT_MS
        } else {
            NORMAL_COMMAND_TIMEOUT_MS
        }
        beginInFlight("$displayLabel 전달 중...", timeoutMs)
        scope.launch {
            val ok = tcpClient.sendCommandJson(
                UserProtocolCodec.buildRemoteControlJson(
                    userId = profile.userId,
                    controlName = controlName,
                    controlValue = controlValue
                )
            )
            if (!ok) {
                clearInFlight()
                emitToast("$displayLabel 전송에 실패했습니다", isError = true, recordAlarm = true, alarmTitle = displayLabel)
            }
        }
        return true
    }

    fun sendOptionChange(nextOptions: CarOptionsState): Boolean {
        val profile = _activeProfile.value
        if (!tcpClient.isConnectedAndLoggedIn || _stage.value != ConnectionStage.READY) {
            emitToast("차량앱 접속 완료 상태에서 저장해 주세요", isError = true)
            return false
        }
        if (_inFlightCommand.value != null) return false

        val normalized = nextOptions.copy(isLoaded = true)
        settings.saveCarOptions(profile.mode, normalized)
        _carOptions.value = normalized

        beginInFlight("차량 옵션 저장 중...", NORMAL_COMMAND_TIMEOUT_MS)
        scope.launch {
            val ok = tcpClient.sendCommandJson(
                UserProtocolCodec.buildChangeOptionJson(profile.userId, normalized)
            )
            if (!ok) {
                clearInFlight()
                emitToast("차량 옵션 전송에 실패했습니다", isError = true, recordAlarm = true, alarmTitle = "차량 옵션 저장 실패")
            }
        }
        return true
    }

    private fun handleTcpStageChanged(tcpStage: TcpStage, detail: String) {
        scope.launch {
            val profile = _activeProfile.value
            when (tcpStage) {
                TcpStage.DISCONNECTED -> {
                    clearInFlight()
                    _stage.value = ConnectionStage.DISCONNECTED
                    _stageDetail.value = detail
                }
                TcpStage.CONNECTING, TcpStage.AUTHENTICATING -> {
                    _stage.value = ConnectionStage.CONNECTING_SERVER
                    _stageDetail.value = detail
                }
                TcpStage.RECONNECTING -> {
                    clearInFlight()
                    _vehicleStatus.value = VehicleStatusState(isFresh = false)
                    _stage.value = ConnectionStage.CONNECTING_SERVER
                    _stageDetail.value = "${profile.mode.displayName} · $detail"
                }
                TcpStage.AUTH_ERROR -> {
                    clearInFlight()
                    _stage.value = ConnectionStage.AUTH_ERROR
                    _stageDetail.value = detail
                    emitToast(detail, isError = true, recordAlarm = true, alarmTitle = "서버 인증 오류")
                }
                TcpStage.CONNECTED -> {
                    _stage.value = ConnectionStage.CHECKING_CAR
                    _stageDetail.value = "${profile.mode.displayName} 연결됨 · 차량앱 확인 중..."
                    refreshStatus(isAuto = true)
                }
            }
        }
    }

    private suspend fun handlePacketReceived(json: JSONObject) = withContext(Dispatchers.Main.immediate) {
        when (val msg = UserProtocolCodec.parseServerMessage(json)) {
            is ServerMessage.ForceLogOut -> {
                clearInFlight()
                emitToast(
                    "다른 기기에서 접속해 로그아웃되었습니다",
                    isError = true,
                    recordAlarm = true,
                    alarmTitle = "강제 로그아웃"
                )
                disconnect(sendLogout = false)
            }
            is ServerMessage.NotiEvent -> {
                val isRemoteStartSuccess =
                    msg.eventName.equals("RemoteStartup", ignoreCase = true) &&
                        msg.eventValue.equals("Success", ignoreCase = true)
                UserProtocolCodec.formatNotiBanner(msg)?.let { banner ->
                    val isErr = msg.eventValue.equals("Fail", ignoreCase = true)
                    emitToast(banner, isError = isErr, recordAlarm = true, alarmTitle = "차량 알림")
                }
                if (isRemoteStartSuccess) {
                    vibrateTwice()
                    schedulePostStartRefresh()
                }
            }
            is ServerMessage.StatusResponse -> handleStatusResponse(msg)
            is ServerMessage.Other -> Unit
        }
    }

    private fun handleStatusResponse(msg: ServerMessage.StatusResponse) {
        if (pendingLocationCallback != null && (msg.gps != null || !msg.ok)) {
            locationTimeoutJob?.cancel()
            locationTimeoutJob = null
            val cb = pendingLocationCallback
            pendingLocationCallback = null
            if (msg.gps != null) {
                _carLocation.value = msg.gps
                cb?.invoke(Result.success(msg.gps))
                return
            } else if (!msg.ok) {
                cb?.invoke(Result.failure(IllegalStateException(UserProtocolCodec.mapErrorMessage(msg.errorCode, msg.reason))))
                return
            }
        } else if (msg.gps != null) {
            _carLocation.value = msg.gps
        }

        val pendingLabel = _inFlightCommand.value
        clearInFlight()

        val profile = _activeProfile.value
        if (!msg.ok && msg.errorCode == 99) {
            _stage.value = ConnectionStage.CAR_OFFLINE
            _stageDetail.value = "${profile.mode.displayName} 연결됨 · 차량앱 오프라인"
            emitToast(
                UserProtocolCodec.mapErrorMessage(msg.errorCode, msg.reason),
                isError = true,
                recordAlarm = true,
                alarmTitle = "차량 연결 오류"
            )
            return
        }

        if (msg.carBtConnected) {
            _stage.value = ConnectionStage.READY
            _stageDetail.value = "${profile.mode.displayName} · 차량 BT 정상"
        } else {
            _stage.value = ConnectionStage.CAR_BT_DISCONNECTED
            _stageDetail.value = "${profile.mode.displayName} · 차량 BT 미연결"
        }

        val prev = _vehicleStatus.value
        msg.status?.let { incoming ->
            val merged = incoming.copy(
                tempC = if (incoming.tempC <= -100 && prev.isFresh) prev.tempC else incoming.tempC,
                voltageV = if (incoming.voltageV < 0f && prev.isFresh) prev.voltageV else incoming.voltageV
            )
            _vehicleStatus.value = merged
            settings.saveCachedSnapshot(merged.compactSnapshotText(), merged.updatedAtMillis)

            val switchState = merged.toSwitchState()
            _carSwitches.value = switchState
            settings.saveCarSwitches(profile.mode, switchState)

            if (prev.isRemoteCranking() && merged.isRemoteRunning()) {
                vibrateTwice()
                emitToast("시동완료!", isError = false, recordAlarm = true, alarmTitle = "원격 시동")
            }
        }

        msg.options?.let { incomingOpts ->
            settings.saveCarOptions(profile.mode, incomingOpts)
            _carOptions.value = incomingOpts
        }

        if (!msg.ok) {
            val errMsg = UserProtocolCodec.mapErrorMessage(msg.errorCode, msg.reason)
            emitToast(errMsg, isError = true, recordAlarm = true, alarmTitle = "제어 실패")
        } else if (msg.cmd.equals("RemoteControl", ignoreCase = true) && pendingLabel != null) {
            val clean = pendingLabel.removeSuffix(" 전달 중...")
            emitToast("$clean 완료", isError = false, recordAlarm = true, alarmTitle = clean)
            if (clean.contains("시동 켜기")) {
                schedulePostStartRefresh()
            }
        } else if (msg.cmd.equals("ChangeOption", ignoreCase = true)) {
            emitToast("차량 옵션이 저장되었습니다", isError = false, recordAlarm = true, alarmTitle = "옵션 저장")
        }
    }

    private fun schedulePostStartRefresh() {
        scope.launch {
            delay(1_200L)
            if (tcpClient.isConnectedAndLoggedIn && _inFlightCommand.value == null) {
                refreshStatus(isAuto = true)
            }
        }
    }

    private fun isMainDriveControl(controlName: String): Boolean = controlName in setOf(
        "CAR_DOORLOCK",
        "CAR_TRUNK",
        "CAR_REMOTESTARTUP",
        "CAR_VALET",
        "CAR_AUX_1",
        "CAR_AUX_2"
    )

    private fun emitToast(
        message: String,
        isError: Boolean,
        recordAlarm: Boolean = false,
        alarmTitle: String = "알림"
    ) {
        _toastEvent.tryEmit(BannerFeedback(message = message, isError = isError))
        if (recordAlarm) {
            val updated = settings.appendAlarmHistory(
                AlarmEntry(title = alarmTitle, detail = message, isError = isError)
            )
            _alarmHistory.value = updated
        }
    }

    private fun cancelLocationRequest(result: Result<CarGpsPoint>) {
        locationTimeoutJob?.cancel()
        locationTimeoutJob = null
        val cb = pendingLocationCallback
        pendingLocationCallback = null
        cb?.invoke(result)
    }

    private fun vibrateTwice() {
        runCatching {
            val pattern = longArrayOf(0L, 140L, 110L, 180L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(VibratorManager::class.java)
                vm?.defaultVibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(pattern, -1)
                }
            }
        }
    }

    private fun beginInFlight(label: String, timeoutMs: Long) {
        _inFlightCommand.value = label
        commandTimeoutJob?.cancel()
        commandTimeoutJob = scope.launch {
            delay(timeoutMs)
            if (_inFlightCommand.value == label) {
                _inFlightCommand.value = null
                if (_stage.value == ConnectionStage.CHECKING_CAR) {
                    _stage.value = ConnectionStage.CAR_OFFLINE
                    _stageDetail.value = "${_activeProfile.value.mode.displayName} · 차량앱 응답 없음"
                }
                emitToast("차량앱 응답이 없습니다 · 다시 시도해 주세요", isError = true, recordAlarm = true, alarmTitle = "응답 시간 초과")
            }
        }
    }

    private fun clearInFlight() {
        commandTimeoutJob?.cancel()
        commandTimeoutJob = null
        _inFlightCommand.value = null
    }

    companion object {
        private const val NORMAL_COMMAND_TIMEOUT_MS = 14_000L
        private const val CONTROL_COMMAND_TIMEOUT_MS = 22_000L
        private const val LOCATION_TIMEOUT_MS = 12_000L
        private const val BACKGROUND_GRACE_MS = 20_000L
        private const val AUTO_REFRESH_COOLDOWN_MS = 4_000L
    }
}
