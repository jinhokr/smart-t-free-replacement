package com.ucom.smartlink.user.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.ucom.smartlink.user.R
import com.ucom.smartlink.user.UserApplication
import com.ucom.smartlink.user.config.UserUiPreferences
import com.ucom.smartlink.user.databinding.ActivityMainBinding
import com.ucom.smartlink.user.protocol.VehicleStatusState
import com.ucom.smartlink.user.service.ConnectionStage
import com.ucom.smartlink.user.service.UserSessionManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var session: UserSessionManager

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateTimeFormat = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = (application as UserApplication).sessionManager

        val active = session.settings.currentConfig().activeProfile()
        if (!active.isLoggedIn || !active.hasValidEndpointAndAccount()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClicks()
        observeSession()
    }

    override fun onResume() {
        super.onResume()
        val cfg = session.settings.currentConfig()
        val active = cfg.activeProfile()
        if (!active.isLoggedIn || !active.hasValidEndpointAndAccount()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        applyUiPreferences(cfg.uiPreferences)
        binding.tvHeaderServerSubtitle.text = "${active.mode.displayName} (${active.userId})"
    }

    private fun setupClicks() {
        binding.btnAlarmHistory.setOnClickListener {
            showAlarmHistoryDialog()
        }
        binding.btnOpenSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnRetryConnection.setOnClickListener {
            val st = session.stage.value
            if (st == ConnectionStage.AUTH_ERROR || st == ConnectionStage.DISCONNECTED) {
                session.connectActiveProfile()
            } else {
                session.refreshStatus(isAuto = false)
            }
        }
        binding.btnRefreshStatus.setOnClickListener {
            session.refreshStatus(isAuto = false)
        }
        binding.btnDoorLock.setOnClickListener {
            session.sendControl("CAR_DOORLOCK", "O", "문 잠금")
        }
        binding.btnDoorUnlock.setOnClickListener {
            session.sendControl("CAR_DOORLOCK", "F", "문 열림")
        }
        binding.btnTrunk.setOnClickListener {
            session.sendControl("CAR_TRUNK", "O", "트렁크 열림")
        }
        binding.btnEngineStart.setOnClickListener {
            session.sendControl("CAR_REMOTESTARTUP", "O", "시동 켜기")
        }
        binding.btnEngineStop.setOnClickListener {
            session.sendControl("CAR_REMOTESTARTUP", "F", "시동 끄기")
        }
        binding.btnValet.setOnClickListener {
            val nextValet = !session.vehicleStatus.value.valetMode
            session.sendControl(
                controlName = "CAR_VALET",
                controlValue = if (nextValet) "O" else "F",
                displayLabel = if (nextValet) "발렛(기능 정지) 켜기" else "발렛(기능 정지) 끄기"
            )
        }
        binding.btnCarLocation.setOnClickListener {
            startActivity(Intent(this, CarLocationActivity::class.java))
        }
        binding.btnAux1.setOnClickListener {
            val label = binding.btnAux1.text?.toString()?.ifBlank { "AUX 1" } ?: "AUX 1"
            session.sendControl("CAR_AUX_1", "O", label)
        }
        binding.btnAux2.setOnClickListener {
            val label = binding.btnAux2.text?.toString()?.ifBlank { "AUX 2" } ?: "AUX 2"
            session.sendControl("CAR_AUX_2", "O", label)
        }
    }

    private fun observeSession() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        session.stage,
                        session.stageDetail,
                        session.vehicleStatus,
                        session.inFlightCommand
                    ) { stage, detail, status, inFlight ->
                        UiModel(stage, detail, status, inFlight)
                    }.collect { ui ->
                        renderUi(ui)
                    }
                }
                launch {
                    session.toastEvent.collect { event ->
                        Toast.makeText(this@MainActivity, event.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun applyUiPreferences(prefs: UserUiPreferences) {
        binding.btnTrunk.visibility = if (prefs.showTrunkButton) View.VISIBLE else View.GONE

        val showFeatures = prefs.showValetButton || prefs.showLocationButton
        binding.rowFeatureButtons.visibility = if (showFeatures) View.VISIBLE else View.GONE
        binding.btnValet.visibility = if (prefs.showValetButton) View.VISIBLE else View.GONE
        binding.btnCarLocation.visibility = if (prefs.showLocationButton) View.VISIBLE else View.GONE

        val anyAux = prefs.showAux1Button || prefs.showAux2Button
        binding.rowAuxButtons.visibility = if (anyAux) View.VISIBLE else View.GONE
        binding.btnAux1.visibility = if (prefs.showAux1Button) View.VISIBLE else View.GONE
        binding.btnAux2.visibility = if (prefs.showAux2Button) View.VISIBLE else View.GONE
        binding.btnAux1.text = prefs.aux1Label
        binding.btnAux2.text = prefs.aux2Label
    }

    private fun renderUi(ui: UiModel) {
        val active = session.activeProfile.value
        binding.tvHeaderServerSubtitle.text = "${active.mode.displayName} (${active.userId})"
        binding.tvConnectionDetail.text = ui.inFlight ?: ui.detail
        binding.progressInFlight.visibility = if (ui.inFlight != null) View.VISIBLE else View.GONE

        renderSteps(ui.stage)

        val showRetry = ui.stage in setOf(
            ConnectionStage.CAR_OFFLINE,
            ConnectionStage.CAR_BT_DISCONNECTED,
            ConnectionStage.DISCONNECTED,
            ConnectionStage.AUTH_ERROR
        )
        binding.btnRetryConnection.visibility = if (showRetry && ui.inFlight == null) View.VISIBLE else View.GONE

        renderVehicleStatus(ui.status)
        renderControlsEnabled(ui.stage, ui.inFlight, ui.status)
    }

    private fun renderSteps(stage: ConnectionStage) {
        when (stage) {
            ConnectionStage.DISCONNECTED -> {
                styleStep(binding.tvStep1, StepTone.NEUTRAL)
                styleStep(binding.tvStep2, StepTone.NEUTRAL)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.AUTH_ERROR -> {
                styleStep(binding.tvStep1, StepTone.ERR)
                styleStep(binding.tvStep2, StepTone.NEUTRAL)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.CONNECTING_SERVER -> {
                styleStep(binding.tvStep1, StepTone.ACCENT)
                styleStep(binding.tvStep2, StepTone.NEUTRAL)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.CHECKING_CAR -> {
                styleStep(binding.tvStep1, StepTone.OK)
                styleStep(binding.tvStep2, StepTone.ACCENT)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.CAR_OFFLINE -> {
                styleStep(binding.tvStep1, StepTone.OK)
                styleStep(binding.tvStep2, StepTone.ERR)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.CAR_BT_DISCONNECTED -> {
                styleStep(binding.tvStep1, StepTone.OK)
                styleStep(binding.tvStep2, StepTone.WARN)
                styleStep(binding.tvStep3, StepTone.NEUTRAL)
            }
            ConnectionStage.READY -> {
                styleStep(binding.tvStep1, StepTone.OK)
                styleStep(binding.tvStep2, StepTone.OK)
                styleStep(binding.tvStep3, StepTone.OK)
            }
        }
    }

    private fun renderVehicleStatus(status: VehicleStatusState) {
        binding.tvDoorStatus.text = status.formatDoorSummary()
        binding.tvEngineStatus.text = status.formatEngineSummary()
        binding.tvVoltageTempSummary.text = "${status.formatVoltage()} · ${status.formatTemp()}"

        val doorColor = when {
            !status.isFresh -> R.color.sl_text_primary
            status.doorOpen -> R.color.sl_warn
            status.doorLocked -> R.color.sl_ok
            else -> R.color.sl_accent_tint
        }
        binding.tvDoorStatus.setTextColor(ContextCompat.getColor(this, doorColor))

        val engineColor = when {
            !status.isFresh -> R.color.sl_text_primary
            status.isRemoteRunning() -> R.color.sl_ok
            status.isRemoteCranking() -> R.color.sl_accent_tint
            status.engineOn || status.ig1On -> R.color.sl_warn
            else -> R.color.sl_text_primary
        }
        binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, engineColor))

        if (status.isFresh) {
            binding.tvStatusTimestamp.text = "확인 ${timeFormat.format(Date(status.updatedAtMillis))}"
        } else {
            val cached = session.settings.currentConfig().lastCachedSnapshot
            binding.tvStatusTimestamp.text = if (cached != null) {
                "최근 ${dateTimeFormat.format(Date(cached.updatedAtMillis))}"
            } else {
                "자동 확인 대기"
            }
        }
    }

    private fun renderControlsEnabled(stage: ConnectionStage, inFlight: String?, status: VehicleStatusState) {
        val ready = stage == ConnectionStage.READY && inFlight == null
        val keyOnLocked = status.isKeyOnLocked()
        binding.tvKeyOnLockNotice.visibility = if (ready && keyOnLocked) View.VISIBLE else View.GONE

        val canRefresh = stage in setOf(
            ConnectionStage.READY,
            ConnectionStage.CAR_OFFLINE,
            ConnectionStage.CAR_BT_DISCONNECTED
        ) && inFlight == null

        binding.btnRefreshStatus.isEnabled = canRefresh
        binding.btnRefreshStatus.alpha = if (canRefresh) 1f else 0.4f

        val driveControlsEnabled = ready && !keyOnLocked
        val driveControls = listOf<MaterialButton>(
            binding.btnDoorLock,
            binding.btnDoorUnlock,
            binding.btnTrunk,
            binding.btnEngineStart,
            binding.btnEngineStop,
            binding.btnValet,
            binding.btnAux1,
            binding.btnAux2
        )
        driveControls.forEach { btn ->
            btn.isEnabled = driveControlsEnabled
            btn.alpha = if (driveControlsEnabled) 1f else 0.42f
        }

        val canLocate = stage in setOf(
            ConnectionStage.READY,
            ConnectionStage.CAR_BT_DISCONNECTED
        )
        binding.btnCarLocation.isEnabled = canLocate
        binding.btnCarLocation.alpha = if (canLocate) 1f else 0.45f

        if (status.isFresh && status.valetMode) {
            binding.btnValet.text = "발렛: ON"
            binding.btnValet.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.sl_warn_bg))
        } else {
            binding.btnValet.text = "발렛 (기능 정지)"
            binding.btnValet.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.sl_surface))
        }
    }

    private fun showAlarmHistoryDialog() {
        val list = session.alarmHistory.value
        val message = if (list.isEmpty()) {
            "아직 기록된 알림이나 제어 내역이 없습니다."
        } else {
            list.joinToString("\n\n") { item ->
                val ts = if (item.timestampMillis > 0L) dateTimeFormat.format(Date(item.timestampMillis)) else ""
                val prefix = if (item.isError) "⚠ " else "• "
                "$prefix${item.title} ($ts)\n${item.detail}"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("알림 · 제어 기록")
            .setMessage(message)
            .setPositiveButton("닫기", null)
            .setNeutralButton("기록 지우기") { _, _ ->
                session.clearAlarmHistory()
                Toast.makeText(this, "알림 기록을 지웠습니다.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun styleStep(view: TextView, tone: StepTone) {
        val (bgRes, fgRes) = when (tone) {
            StepTone.NEUTRAL -> R.color.sl_neutral_bg to R.color.sl_neutral
            StepTone.ACCENT -> R.color.sl_accent_bg to R.color.sl_accent_tint
            StepTone.OK -> R.color.sl_ok_bg to R.color.sl_ok
            StepTone.WARN -> R.color.sl_warn_bg to R.color.sl_warn
            StepTone.ERR -> R.color.sl_err_bg to R.color.sl_err
        }
        view.setBackgroundColor(ContextCompat.getColor(this, bgRes))
        view.setTextColor(ContextCompat.getColor(this, fgRes))
    }

    private enum class StepTone { NEUTRAL, ACCENT, OK, WARN, ERR }

    private data class UiModel(
        val stage: ConnectionStage,
        val detail: String,
        val status: VehicleStatusState,
        val inFlight: String?
    )
}
