package com.ucom.smartlink.car.service

import android.content.Context
import com.ucom.smartlink.car.config.AppSettingsRepository
import com.ucom.smartlink.car.config.ServerMode
import com.ucom.smartlink.car.log.OnDemandLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LinkPhase(val label: String) {
    IDLE("대기 중"),
    CONNECTING("연결 중"),
    AUTHENTICATING("인증 중"),
    CONNECTED("연결 완료"),
    RECONNECTING("재연결 대기"),
    DISCONNECTED("연결 끊김"),
    AUTH_ERROR("인증 실패"),
    ERROR("연결 안 됨")
}

data class BridgeRuntimeStatus(
    val serverMode: ServerMode = ServerMode.COMPANY,
    val serverPhase: LinkPhase = LinkPhase.IDLE,
    val serverDetail: String = "서버 대기 중",
    val blePhase: LinkPhase = LinkPhase.IDLE,
    val bleDetail: String = "차량 BT 미연결",
    val bleDeviceLabel: String = "-",
    val chargerSummary: String = "충전 대기"
)

object AppRuntime {
    @Volatile
    private var settingsRepo: AppSettingsRepository? = null

    @Volatile
    private var logger: OnDemandLogger? = null

    private val _statusFlow = MutableStateFlow(BridgeRuntimeStatus())
    val statusFlow: StateFlow<BridgeRuntimeStatus> = _statusFlow.asStateFlow()

    @Synchronized
    fun settings(context: Context): AppSettingsRepository {
        return settingsRepo ?: AppSettingsRepository(context.applicationContext).also {
            settingsRepo = it
            val log = logger(context)
            log.setEnabled(it.currentConfig().onDemandLoggingEnabled)
        }
    }

    @Synchronized
    fun logger(context: Context): OnDemandLogger {
        return logger ?: OnDemandLogger(context.applicationContext).also {
            logger = it
        }
    }

    fun updateStatus(transform: (BridgeRuntimeStatus) -> BridgeRuntimeStatus) {
        _statusFlow.value = transform(_statusFlow.value)
    }
}
