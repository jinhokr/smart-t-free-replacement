package com.ucom.smartlink.user.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import com.ucom.smartlink.user.R
import com.ucom.smartlink.user.UserApplication
import com.ucom.smartlink.user.config.CarSwitchState
import com.ucom.smartlink.user.config.ServerMode
import com.ucom.smartlink.user.databinding.ActivitySettingsBinding
import com.ucom.smartlink.user.protocol.CarOptionsState
import com.ucom.smartlink.user.service.ConnectionStage
import com.ucom.smartlink.user.service.UserSessionManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private lateinit var session: UserSessionManager

    private var suppressServerToggle = false
    private var suppressOptionLoad = false
    private var suppressBcmSwitches = false
    private var suppressUiPrefs = false
    private var buttonConfigExpanded = false

    private var selectedLowBatLevel = 0
    private var selectedStartupTimeMin = 10
    private var selectedTurboTimeMin = 1
    private var selectedWarmingUpMin = 0
    private var selectedAlertTimeSec = 30

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enablePersistentNotification(true)
        } else {
            suppressUiPrefs = true
            binding.swPersistentNotification.isChecked = false
            suppressUiPrefs = false
            Toast.makeText(this, "알림 권한이 허용되어야 상단 알림바를 고정할 수 있습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        session = (application as UserApplication).sessionManager

        binding.btnBack.setOnClickListener { finish() }
        setupServerControls()
        setupBcmSwitchControls()
        setupVehicleOptionControls()
        setupUiCustomizationControls()
        setupAppManagementControls()
        observeSettingsState()
    }

    override fun onResume() {
        super.onResume()
        refreshServerCard()
        refreshUiCustomizationCard()
        applyBcmSwitchesToUi(session.carSwitches.value)
        applyVehicleOptionsToUi(session.carOptions.value, session.stage.value)
    }

    private fun setupServerControls() {
        binding.toggleSettingsServer.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressServerToggle) return@addOnButtonCheckedListener
            val targetMode = if (checkedId == R.id.btnSelectCompany) ServerMode.COMPANY else ServerMode.PERSONAL
            val targetProfile = session.settings.readProfile(targetMode)
            if (!targetProfile.isLoggedIn || !targetProfile.hasValidEndpointAndAccount()) {
                refreshServerCard()
                startActivity(
                    Intent(this, LoginActivity::class.java)
                        .putExtra(LoginActivity.EXTRA_EDIT_MODE, true)
                        .putExtra(LoginActivity.EXTRA_INITIAL_MODE, targetMode.storageKey)
                )
                return@addOnButtonCheckedListener
            }
            session.switchServerAndReconnect(targetMode)
            refreshServerCard()
            Toast.makeText(this, "${targetMode.displayName}로 전환합니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnEditAccount.setOnClickListener {
            startActivity(
                Intent(this, LoginActivity::class.java)
                    .putExtra(LoginActivity.EXTRA_EDIT_MODE, true)
            )
        }
    }

    private fun setupBcmSwitchControls() {
        bindBcmSwitch(binding.swBcmMute, "CAR_MUTE", "차량 무음") { st, v -> st.copy(muteMode = v, hasSavedState = true) }
        bindBcmSwitch(binding.swBcmValet, "CAR_VALET", "발렛(기능 정지)") { st, v -> st.copy(valetMode = v, hasSavedState = true) }
        bindBcmSwitch(binding.swBcmImpact, "CAR_IMPACT", "충격 감지") { st, v -> st.copy(impactEnabled = v, hasSavedState = true) }
        bindBcmSwitch(binding.swBcmAutoLock, "CAR_AUTOLOCK", "자동 경계") { st, v -> st.copy(autoLock = v, hasSavedState = true) }
        bindBcmSwitch(binding.swBcmTurbo, "CAR_TURBO", "터보 기능") { st, v -> st.copy(turboMode = v, hasSavedState = true) }
        bindBcmSwitch(binding.swBcmSmartDoor, "CAR_SMARTDOOR", "스마트 도어") { st, v -> st.copy(smartDoor = v, hasSavedState = true) }
    }

    private fun bindBcmSwitch(
        sw: MaterialSwitch,
        controlName: String,
        title: String,
        updater: (CarSwitchState, Boolean) -> CarSwitchState
    ) {
        sw.setOnCheckedChangeListener { _, isChecked ->
            if (suppressBcmSwitches) return@setOnCheckedChangeListener
            if (session.stage.value != ConnectionStage.READY) {
                suppressBcmSwitches = true
                sw.isChecked = !isChecked
                suppressBcmSwitches = false
                Toast.makeText(this, "차량앱 접속 완료 후 변경할 수 있습니다.", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            val label = "$title ${if (isChecked) "켜기" else "끄기"}"
            val sent = session.sendControl(controlName, if (isChecked) "O" else "F", label)
            if (sent) {
                val mode = session.activeProfile.value.mode
                val next = updater(session.settings.loadCarSwitches(mode), isChecked)
                session.settings.saveCarSwitches(mode, next)
            } else {
                suppressBcmSwitches = true
                sw.isChecked = !isChecked
                suppressBcmSwitches = false
            }
        }
    }

    private fun setupVehicleOptionControls() {
        binding.toggleLowBat.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressOptionLoad) return@addOnButtonCheckedListener
            selectedLowBatLevel = when (checkedId) {
                R.id.btnLowBatLow -> 1
                R.id.btnLowBatMid -> 2
                R.id.btnLowBatHigh -> 3
                else -> 0
            }
        }

        binding.toggleStartupTime.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressOptionLoad) return@addOnButtonCheckedListener
            selectedStartupTimeMin = if (checkedId == R.id.btnStartup20m) 20 else 10
        }

        binding.toggleTurboTime.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressOptionLoad) return@addOnButtonCheckedListener
            selectedTurboTimeMin = if (checkedId == R.id.btnTurbo2m) 2 else 1
        }

        binding.toggleWarmingUp.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressOptionLoad) return@addOnButtonCheckedListener
            selectedWarmingUpMin = when (checkedId) {
                R.id.btnWarm7 -> 7
                R.id.btnWarm10 -> 10
                R.id.btnWarm15 -> 15
                else -> 0
            }
        }

        binding.toggleAlertTime.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressOptionLoad) return@addOnButtonCheckedListener
            selectedAlertTimeSec = if (checkedId == R.id.btnAlert60) 60 else 30
        }

        binding.btnSaveVehicleOptions.setOnClickListener {
            val base = session.carOptions.value
            val next = base.copy(
                isLoaded = true,
                startupTimeMin = selectedStartupTimeMin,
                alertTimeSec = selectedAlertTimeSec,
                turboTimeMin = selectedTurboTimeMin,
                warmingUpMin = selectedWarmingUpMin,
                lowBatLevel = selectedLowBatLevel
            )
            session.settings.saveCarOptions(session.activeProfile.value.mode, next)
            val sent = session.sendOptionChange(next)
            if (sent) {
                Toast.makeText(this, "차량에 옵션을 전송했습니다.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    this,
                    "설정을 기억해 두었습니다. 차량 연결 후 다시 '저장'하면 차량에 반영됩니다.",
                    Toast.LENGTH_SHORT
                ).show()
            }
            applyVehicleOptionsToUi(next, session.stage.value)
        }
    }

    private fun setupUiCustomizationControls() {
        binding.tvButtonConfigHeader.setOnClickListener {
            buttonConfigExpanded = !buttonConfigExpanded
            binding.layoutButtonConfigBody.visibility = if (buttonConfigExpanded) View.VISIBLE else View.GONE
            binding.tvButtonConfigHeader.text =
                if (buttonConfigExpanded) "메인 화면 버튼 구성  ▾" else "메인 화면 버튼 구성  ▸"
        }

        binding.swShowTrunk.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            session.settings.updateUiPreferences { it.copy(showTrunkButton = isChecked) }
        }
        binding.swShowValet.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            session.settings.updateUiPreferences { it.copy(showValetButton = isChecked) }
        }
        binding.swShowLocation.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            session.settings.updateUiPreferences { it.copy(showLocationButton = isChecked) }
        }
        binding.swShowAux1.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            session.settings.updateUiPreferences { it.copy(showAux1Button = isChecked) }
            updateAuxVisibility(isChecked, binding.swShowAux2.isChecked)
        }
        binding.swShowAux2.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            session.settings.updateUiPreferences { it.copy(showAux2Button = isChecked) }
            updateAuxVisibility(binding.swShowAux1.isChecked, isChecked)
        }
        binding.btnSaveAuxLabels.setOnClickListener {
            val a1 = binding.etAux1Label.text?.toString()?.trim().orEmpty().ifEmpty { "AUX 1" }
            val a2 = binding.etAux2Label.text?.toString()?.trim().orEmpty().ifEmpty { "AUX 2" }
            session.settings.updateUiPreferences { it.copy(aux1Label = a1, aux2Label = a2) }
            Toast.makeText(this, "AUX 버튼 이름이 저장되었습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupAppManagementControls() {
        binding.swPersistentNotification.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiPrefs) return@setOnCheckedChangeListener
            if (!isChecked) {
                enablePersistentNotification(false)
                return@setOnCheckedChangeListener
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                enablePersistentNotification(true)
            }
        }

        binding.btnReconnect.setOnClickListener {
            session.connectActiveProfile()
            Toast.makeText(this, "서버에 다시 연결합니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("로그아웃")
                .setMessage("현재 서버 연결을 종료하고 로그인 화면으로 이동합니다.")
                .setPositiveButton("로그아웃") { _, _ ->
                    session.logoutCurrentServer()
                    startActivity(
                        Intent(this, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                    finish()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        binding.btnResetApp.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("전체 설정 초기화")
                .setMessage("저장된 모든 서버 계정과 화면 설정을 삭제하고 초기화합니다.")
                .setPositiveButton("초기화") { _, _ ->
                    session.resetAllSettings()
                    startActivity(
                        Intent(this, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                    finish()
                }
                .setNegativeButton("취소", null)
                .show()
        }
    }

    private fun observeSettingsState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        session.carOptions,
                        session.carSwitches,
                        session.stage
                    ) { opts, switches, stage ->
                        Triple(opts, switches, stage)
                    }.collect { (opts, switches, stage) ->
                        applyVehicleOptionsToUi(opts, stage)
                        applyBcmSwitchesToUi(switches)
                    }
                }
                launch {
                    session.toastEvent.collect { ev ->
                        Toast.makeText(this@SettingsActivity, ev.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun applyBcmSwitchesToUi(state: CarSwitchState) {
        suppressBcmSwitches = true
        binding.swBcmMute.isChecked = state.muteMode
        binding.swBcmValet.isChecked = state.valetMode
        binding.swBcmImpact.isChecked = state.impactEnabled
        binding.swBcmAutoLock.isChecked = state.autoLock
        binding.swBcmTurbo.isChecked = state.turboMode
        binding.swBcmSmartDoor.isChecked = state.smartDoor
        suppressBcmSwitches = false
    }

    private fun applyVehicleOptionsToUi(opts: CarOptionsState, stage: ConnectionStage) {
        suppressOptionLoad = true
        selectedLowBatLevel = opts.lowBatLevel
        selectedStartupTimeMin = opts.startupTimeMin
        selectedTurboTimeMin = opts.turboTimeMin
        selectedWarmingUpMin = opts.warmingUpMin
        selectedAlertTimeSec = opts.alertTimeSec

        binding.toggleLowBat.check(
            when (opts.lowBatLevel) {
                1 -> R.id.btnLowBatLow
                2 -> R.id.btnLowBatMid
                3 -> R.id.btnLowBatHigh
                else -> R.id.btnLowBatOff
            }
        )
        binding.toggleStartupTime.check(
            if (opts.startupTimeMin == 20) R.id.btnStartup20m else R.id.btnStartup10m
        )
        binding.toggleTurboTime.check(
            if (opts.turboTimeMin == 2) R.id.btnTurbo2m else R.id.btnTurbo1m
        )
        binding.toggleWarmingUp.check(
            when (opts.warmingUpMin) {
                7 -> R.id.btnWarm7
                10 -> R.id.btnWarm10
                15 -> R.id.btnWarm15
                else -> R.id.btnWarm0
            }
        )
        binding.toggleAlertTime.check(
            if (opts.alertTimeSec == 60) R.id.btnAlert60 else R.id.btnAlert30
        )
        suppressOptionLoad = false

        val summary =
            "저전압 ${opts.lowBatDisplayName()} · 시동 ${opts.startupTimeMin}분 · 터보 ${opts.turboTimeMin}분 · 예열 ${opts.warmingUpDisplayName()} · 경보 ${opts.alertTimeSec}초"
        binding.tvOptionSyncHint.text = when {
            stage == ConnectionStage.READY -> "차량 BCM 동기화 완료 · $summary"
            opts.isLoaded -> "마지막 저장값 유지 중 · $summary"
            else -> "차량앱 접속 완료 후 현재 옵션을 불러옵니다"
        }
    }

    private fun refreshServerCard() {
        val active = session.settings.currentConfig().activeProfile()
        binding.tvActiveServerInfo.text = active.displaySummary()
        suppressServerToggle = true
        binding.toggleSettingsServer.check(
            if (active.mode == ServerMode.COMPANY) R.id.btnSelectCompany else R.id.btnSelectPersonal
        )
        suppressServerToggle = false
    }

    private fun refreshUiCustomizationCard() {
        val prefs = session.settings.currentConfig().uiPreferences
        suppressUiPrefs = true
        binding.swShowTrunk.isChecked = prefs.showTrunkButton
        binding.swShowValet.isChecked = prefs.showValetButton
        binding.swShowLocation.isChecked = prefs.showLocationButton
        binding.swShowAux1.isChecked = prefs.showAux1Button
        binding.swShowAux2.isChecked = prefs.showAux2Button
        binding.etAux1Label.setText(prefs.aux1Label)
        binding.etAux2Label.setText(prefs.aux2Label)
        binding.swPersistentNotification.isChecked = prefs.persistentNotificationEnabled
        suppressUiPrefs = false
        updateAuxVisibility(prefs.showAux1Button, prefs.showAux2Button)
    }

    private fun updateAuxVisibility(showAux1: Boolean, showAux2: Boolean) {
        binding.tilAux1Label.visibility = if (showAux1) View.VISIBLE else View.GONE
        binding.tilAux2Label.visibility = if (showAux2) View.VISIBLE else View.GONE
        binding.btnSaveAuxLabels.visibility = if (showAux1 || showAux2) View.VISIBLE else View.GONE
    }

    private fun enablePersistentNotification(enabled: Boolean) {
        session.settings.updateUiPreferences { it.copy(persistentNotificationEnabled = enabled) }
        session.syncKeepAliveServiceState()
    }
}
