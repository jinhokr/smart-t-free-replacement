package com.ucom.smartlink.car.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ucom.smartlink.car.R
import com.ucom.smartlink.car.config.BleAuthIdUtils
import com.ucom.smartlink.car.config.ChargerPolicy
import com.ucom.smartlink.car.config.ServerMode
import com.ucom.smartlink.car.databinding.ActivitySettingsBinding
import com.ucom.smartlink.car.service.AppRuntime
import com.ucom.smartlink.car.service.BridgeRuntimeStatus
import com.ucom.smartlink.car.service.CarBridgeForegroundService
import com.ucom.smartlink.car.service.LinkPhase
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private var bridgeService: CarBridgeForegroundService? = null
    private var scanObserverJob: Job? = null
    private var advancedExpanded = false
    private var suppressToggleCallback = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshChecklist()
    }

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bridgeService = (service as? CarBridgeForegroundService.LocalBinder)?.service()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val repo = AppRuntime.settings(this)

        binding.btnBackMain.setOnClickListener { finish() }

        binding.toggleSettingsServer.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressToggleCallback) return@addOnButtonCheckedListener
            val targetMode = if (checkedId == R.id.btnSwitchCompany) ServerMode.COMPANY else ServerMode.PERSONAL
            if (targetMode != repo.currentConfig().activeServerMode) {
                switchServer(targetMode)
            }
        }

        binding.btnEditCredentials.setOnClickListener {
            startActivity(
                Intent(this, LoginActivity::class.java).putExtra(
                    LoginActivity.EXTRA_EDIT_MODE,
                    true
                )
            )
        }

        binding.btnScanBle.setOnClickListener {
            openBleScanDialog()
        }

        binding.switchChargerEnabled.setOnCheckedChangeListener { _, isChecked ->
            val current = repo.currentConfig().chargerPolicy
            if (current.enabled != isChecked) {
                repo.saveChargerPolicy(current.copy(enabled = isChecked))
                bridgeService?.applyCurrentConfig()
            }
        }

        binding.switchDriveGpsHistory.setOnCheckedChangeListener { _, isChecked ->
            val current = repo.currentConfig().driveGpsHistoryEnabled
            if (current != isChecked) {
                repo.setDriveGpsHistoryEnabled(isChecked)
                bridgeService?.applyCurrentConfig()
                populateFields()
            }
        }

        binding.switchWakeScreenOnLocation.setOnCheckedChangeListener { _, isChecked ->
            if (suppressToggleCallback) return@setOnCheckedChangeListener
            val current = repo.currentConfig().wakeScreenOnLocationEnabled
            if (current != isChecked) {
                repo.setWakeScreenOnLocationEnabled(isChecked)
                bridgeService?.applyCurrentConfig()
                populateFields()
                if (isChecked && !Settings.canDrawOverlays(this)) {
                    showLocationWakePermissionGuide()
                }
            }
        }

        binding.tvWakeScreenSummary.setOnClickListener {
            if (repo.currentConfig().wakeScreenOnLocationEnabled && !Settings.canDrawOverlays(this)) {
                showLocationWakePermissionGuide()
            }
        }

        binding.tvAdvancedToggle.setOnClickListener {
            advancedExpanded = !advancedExpanded
            binding.tvAdvancedToggle.text = if (advancedExpanded) {
                "고급 설정 (BLE 인증 ID · 충전 수치) ▾"
            } else {
                "고급 설정 (BLE 인증 ID · 충전 수치) ▸"
            }
            binding.layoutAdvancedBody.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
        }

        binding.btnGenerateAuthId.setOnClickListener {
            binding.etBleAuthId.setText(BleAuthIdUtils.generateRandom8Hex())
        }
        binding.btnSaveAuthId.setOnClickListener {
            val raw = binding.etBleAuthId.text?.toString().orEmpty()
            if (!BleAuthIdUtils.isValid(raw)) {
                Toast.makeText(this, "16진수 8자리(0-9, a-f)를 입력하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            repo.setBleAuthId(raw)
            bridgeService?.applyCurrentConfig()
            Toast.makeText(this, "BLE 인증 ID를 저장하고 재연결합니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnSaveChargerPolicy.setOnClickListener {
            val start = binding.etStartPct.text?.toString()?.toIntOrNull() ?: 55
            val stop = binding.etStopPct.text?.toString()?.toIntOrNull() ?: 85
            val maxTemp = binding.etMaxTemp.text?.toString()?.toFloatOrNull() ?: 45.0f
            if (start >= stop) {
                Toast.makeText(this, "시작 %는 중지 %보다 작아야 합니다.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nextPolicy = ChargerPolicy(
                enabled = binding.switchChargerEnabled.isChecked,
                startChargePercent = start.coerceIn(15, 90),
                stopChargePercent = stop.coerceIn(30, 100),
                maxTempCelsius = maxTemp.coerceIn(35f, 60f),
                resumeTempCelsius = (maxTemp.coerceIn(35f, 60f) - 5.0f).coerceAtLeast(30f),
                minVehicleVoltage = 11.8f,
                vehicleVoltageGuardEnabled = binding.switchVoltageGuard.isChecked
            )
            repo.saveChargerPolicy(nextPolicy)
            bridgeService?.applyCurrentConfig()
            Toast.makeText(this, "충전 설정을 저장했습니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnRequestBatteryOpt.setOnClickListener {
            requestBatteryOptimizationExemption()
        }
        binding.btnRequestPermissions.setOnClickListener {
            requestAllNeededPermissions()
        }
        binding.btnOpenAppDetails.setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }

        binding.btnReconnectNow.setOnClickListener {
            bridgeService?.applyCurrentConfig()
            Toast.makeText(this, "서버 및 차량 BT 재연결을 시작합니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("로그아웃")
                .setMessage("현재 서버 연결을 종료하고 로그인 화면으로 돌아갑니다.")
                .setPositiveButton("로그아웃") { _, _ ->
                    repo.logoutActiveServer()
                    startService(Intent(this, CarBridgeForegroundService::class.java).apply {
                        action = CarBridgeForegroundService.ACTION_STOP_SERVICE
                    })
                    startActivity(Intent(this, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    })
                    finish()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        binding.btnResetSettings.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("설정 초기화")
                .setMessage("모든 서버 계정과 차량 등록 정보를 초기화할까요?")
                .setPositiveButton("초기화") { _, _ ->
                    repo.resetAllSettings()
                    startService(Intent(this, CarBridgeForegroundService::class.java).apply {
                        action = CarBridgeForegroundService.ACTION_STOP_SERVICE
                    })
                    startActivity(Intent(this, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    })
                    finish()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        binding.btnExitService.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("완전 종료")
                .setMessage("백그라운드 연결 유지 서비스가 완전히 종료됩니다. 정말 종료할까요?")
                .setPositiveButton("완전 종료") { _, _ ->
                    startService(Intent(this, CarBridgeForegroundService::class.java).apply {
                        action = CarBridgeForegroundService.ACTION_STOP_SERVICE
                    })
                    finishAffinity()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppRuntime.statusFlow.collect { st ->
                    binding.tvChargerLiveSummary.text = "현재: ${st.chargerSummary}"
                    updateBleBadge(st)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        bindService(
            Intent(this, CarBridgeForegroundService::class.java),
            serviceConn,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onResume() {
        super.onResume()
        populateFields()
        refreshChecklist()
    }

    override fun onStop() {
        scanObserverJob?.cancel()
        bridgeService?.stopBleScan()
        runCatching { unbindService(serviceConn) }
        bridgeService = null
        super.onStop()
    }

    private fun switchServer(mode: ServerMode) {
        val repo = AppRuntime.settings(this)
        val cfg = repo.currentConfig()
        val target = if (mode == ServerMode.PERSONAL) cfg.personalProfile else cfg.companyProfile
        if (!target.hasValidEndpointAndAccount()) {
            Toast.makeText(
                this,
                "${mode.displayName} 계정이 비어 있습니다. 먼저 계정을 입력하세요.",
                Toast.LENGTH_SHORT
            ).show()
            repo.setActiveServerMode(mode)
            startActivity(
                Intent(this, LoginActivity::class.java).putExtra(
                    LoginActivity.EXTRA_EDIT_MODE,
                    true
                )
            )
            return
        }
        repo.setLoggedIn(mode, true)
        bridgeService?.switchServerMode(mode)
        populateFields()
        Toast.makeText(this, "${mode.displayName}로 전환했습니다.", Toast.LENGTH_SHORT).show()
    }

    private fun populateFields() {
        val cfg = AppRuntime.settings(this).currentConfig()
        val active = cfg.activeProfile()

        suppressToggleCallback = true
        binding.toggleSettingsServer.check(
            if (active.mode == ServerMode.COMPANY) R.id.btnSwitchCompany else R.id.btnSwitchPersonal
        )
        suppressToggleCallback = false

        binding.tvActiveServerInfo.text = active.displaySummary()
        val status = AppRuntime.statusFlow.value
        updateBleBadge(status, cfg.pairedBleName, cfg.pairedBleAddress)
        binding.etBleAuthId.setText(cfg.bleAuthId)

        val p = cfg.chargerPolicy
        binding.switchChargerEnabled.isChecked = p.enabled
        binding.etStartPct.setText(p.startChargePercent.toString())
        binding.etStopPct.setText(p.stopChargePercent.toString())
        binding.etMaxTemp.setText(p.maxTempCelsius.toInt().toString())
        binding.switchVoltageGuard.isChecked = p.vehicleVoltageGuardEnabled

        binding.switchDriveGpsHistory.isChecked = cfg.driveGpsHistoryEnabled
        val lastGps = cfg.lastKnownGps
        binding.tvDriveGpsSummary.text = if (!cfg.driveGpsHistoryEnabled) {
            "사용 안 함 (실시간 위치만 조회, 주차 중 GPS 대기 0%)"
        } else if (lastGps != null) {
            val fmt = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.getDefault())
            "시동 중 야외 GPS 저장 → 지하에서도 직전 위치 안내\n최근 저장: ${fmt.format(java.util.Date(lastGps.recordedAtMillis))}"
        } else {
            "시동 중 마지막 야외 GPS를 저장해 지하에서도 직전 위치를 안내합니다."
        }

        suppressToggleCallback = true
        binding.switchWakeScreenOnLocation.isChecked = cfg.wakeScreenOnLocationEnabled
        suppressToggleCallback = false
        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvWakeScreenSummary.text = when {
            !cfg.wakeScreenOnLocationEnabled ->
                "꺼짐 (화면 꺼짐 위치 제한이 강한 샤오미 등 일부 기기에서만 권장)"
            overlayGranted ->
                "켜짐 · '다른 앱 위에 표시' 허용됨 (조회 완료 후 자동 소등)"
            else ->
                "켜짐 · '다른 앱 위에 표시' 권한 필요 (여기를 눌러 설정)"
        }
    }

    private fun openBleScanDialog() {
        val svc = bridgeService
        if (svc == null) {
            Toast.makeText(this, "서비스 연결 중입니다. 잠시 후 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        val missingScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) !=
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
        }
        if (missingScan) {
            requestAllNeededPermissions()
            return
        }

        val labels = mutableListOf("주변 EasyFree01 검색 중... (연결할 모듈을 눌러 선택하세요)")
        val addresses = mutableListOf<Pair<String, String>>()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)

        val dialog = AlertDialog.Builder(this)
            .setTitle("차량 BLE 모듈 찾기 (탭하여 연결)")
            .setAdapter(adapter) { _, which ->
                if (which in addresses.indices) {
                    val (addr, name) = addresses[which]
                    svc.connectScannedDevice(addr, name)
                    populateFields()
                    Toast.makeText(this, "$name ($addr) 연결을 시작합니다.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("닫기") { _, _ ->
                svc.stopBleScan()
                scanObserverJob?.cancel()
            }
            .setOnDismissListener {
                svc.stopBleScan()
                scanObserverJob?.cancel()
            }
            .show()

        val flow = svc.scanBleDevices {
            runOnUiThread {
                if (addresses.isEmpty() && dialog.isShowing) {
                    labels.clear()
                    labels.add("주변에서 EasyFree01 기기를 찾지 못했습니다.")
                    adapter.notifyDataSetChanged()
                }
            }
        }
        scanObserverJob?.cancel()
        scanObserverJob = lifecycleScope.launch {
            flow.collect { list ->
                val cfg = AppRuntime.settings(this@SettingsActivity).currentConfig()
                val liveStatus = AppRuntime.statusFlow.value
                labels.clear()
                addresses.clear()
                if (list.isEmpty()) {
                    labels.add("주변 EasyFree01 검색 중... (찾은 항목을 누르면 바로 연결됩니다)")
                } else {
                    list.forEach { dev ->
                        val isPaired = cfg.pairedBleAddress.equals(dev.address, ignoreCase = true)
                        val isConnected = isPaired && liveStatus.blePhase == LinkPhase.CONNECTED
                        val tag = when {
                            isConnected -> "[연결 완료 ✓] "
                            isPaired -> "[등록됨 · 탭하여 재연결] "
                            else -> "[연결하기] "
                        }
                        labels.add("$tag${dev.name} (${dev.address}) · ${dev.rssi} dBm")
                        addresses.add(dev.address to dev.name)
                    }
                }
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun updateBleBadge(
        st: BridgeRuntimeStatus,
        pairedNameOverride: String? = null,
        pairedAddressOverride: String? = null
    ) {
        val cfg = AppRuntime.settings(this).currentConfig()
        val pairedAddress = pairedAddressOverride ?: cfg.pairedBleAddress
        val pairedName = pairedNameOverride ?: cfg.pairedBleName
        binding.tvPairedDeviceInfo.text = when {
            pairedAddress.isNullOrBlank() ->
                "등록된 차량 BT 기기가 없습니다.\n아래 버튼으로 모듈을 선택하세요."
            st.blePhase == LinkPhase.CONNECTED ->
                "연결 완료 ✓ · ${pairedName ?: "EasyFree01"} ($pairedAddress)"
            st.blePhase == LinkPhase.CONNECTING || st.blePhase == LinkPhase.RECONNECTING ->
                "연결 중... · ${pairedName ?: "EasyFree01"} ($pairedAddress)"
            else ->
                "등록됨 (대기 중) · ${pairedName ?: "EasyFree01"} ($pairedAddress)"
        }
        when (st.blePhase) {
            LinkPhase.CONNECTED -> {
                binding.tvBleLiveBadge.text = "연결 완료 ✓"
                binding.tvBleLiveBadge.setBackgroundResource(R.drawable.bg_status_pill_ok)
                binding.tvBleLiveBadge.setTextColor(getColor(R.color.sl_ok))
            }
            LinkPhase.CONNECTING, LinkPhase.AUTHENTICATING, LinkPhase.RECONNECTING -> {
                binding.tvBleLiveBadge.text = "연결 중"
                binding.tvBleLiveBadge.setBackgroundResource(R.drawable.bg_status_pill_warn)
                binding.tvBleLiveBadge.setTextColor(getColor(R.color.sl_warn))
            }
            LinkPhase.IDLE, LinkPhase.DISCONNECTED, LinkPhase.AUTH_ERROR, LinkPhase.ERROR -> {
                binding.tvBleLiveBadge.text = if (pairedAddress.isNullOrBlank()) "미등록" else "연결 대기"
                binding.tvBleLiveBadge.setBackgroundResource(R.drawable.bg_status_pill_neutral)
                binding.tvBleLiveBadge.setTextColor(getColor(R.color.sl_text_secondary))
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "이미 배터리 최적화 예외가 적용되어 있습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showLocationWakePermissionGuide() {
        AlertDialog.Builder(this)
            .setTitle("화면 깨우기 권한 안내")
            .setMessage(
                "백그라운드 위치 조회 시 화면을 잠깐 깨우려면 '다른 앱 위에 표시' 권한이 필요합니다.\n\n" +
                    "※ 샤오미(HyperOS/MIUI) 기기는 앱 정보 → 기타 권한에서 '백그라운드에서 팝업 창 실행' 및 '잠금 화면에 표시'도 함께 켜주세요."
            )
            .setPositiveButton("권한 설정 열기") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }.onFailure {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun requestAllNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms += Manifest.permission.BLUETOOTH_SCAN
            perms += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        permLauncher.launch(perms.toTypedArray())
    }

    private fun refreshChecklist() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batOk = pm.isIgnoringBatteryOptimizations(packageName)
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            locOk
        }
        val notiOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        binding.tvChecklistStatus.text = buildString {
            appendLine("• 알림 권한: ${if (notiOk) "허용됨" else "미허용 (권장)"}")
            appendLine("• 블루투스 권한: ${if (btOk) "허용됨" else "미허용 (필수)"}")
            appendLine("• 배터리 최적화 예외: ${if (batOk) "적용됨" else "미적용 (필수)"}")
            append("• 위치 권한 (내차 위치 조회용): ${if (locOk) "허용됨" else "미허용 (선택)"}")
        }
    }
}
