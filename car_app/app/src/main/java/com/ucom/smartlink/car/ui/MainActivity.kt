package com.ucom.smartlink.car.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ucom.smartlink.car.R
import com.ucom.smartlink.car.databinding.ActivityMainBinding
import com.ucom.smartlink.car.service.AppRuntime
import com.ucom.smartlink.car.service.LinkPhase
import com.ucom.smartlink.car.service.ServiceWatchdogWorker
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var logExpanded = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updateSurvivalBanner()
        val cfg = AppRuntime.settings(this).currentConfig()
        val active = cfg.activeProfile()
        if (active.isLoggedIn && active.hasValidEndpointAndAccount()) {
            ServiceWatchdogWorker.startBridgeService(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val settings = AppRuntime.settings(this)
        val cfg = settings.currentConfig()
        val active = cfg.activeProfile()
        if (!active.isLoggedIn || !active.hasValidEndpointAndAccount()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        val logger = AppRuntime.logger(this)
        binding.switchLogCapture.isChecked = cfg.onDemandLoggingEnabled
        updateLogHeaderUi(cfg.onDemandLoggingEnabled)

        binding.layoutLogHeader.setOnClickListener {
            logExpanded = !logExpanded
            updateLogHeaderUi(settings.currentConfig().onDemandLoggingEnabled)
        }

        binding.switchLogCapture.setOnCheckedChangeListener { _, isChecked ->
            settings.setOnDemandLogging(isChecked)
            logger.setEnabled(isChecked)
            updateLogHeaderUi(isChecked)
        }

        binding.btnOpenSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnCopyLog.setOnClickListener {
            val txt = logger.exportText()
            if (txt.isBlank()) {
                Toast.makeText(this, "복사할 로그가 없습니다.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SmartLinkCarLog", txt))
            Toast.makeText(this, "로그가 클립보드에 복사되었습니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLog.setOnClickListener {
            logger.clear()
        }

        binding.btnFixSurvival.setOnClickListener {
            requestMissingPermissions()
        }

        ServiceWatchdogWorker.schedule(this)
        ServiceWatchdogWorker.startBridgeService(this)

        observeState()
    }

    override fun onResume() {
        super.onResume()
        val cfg = AppRuntime.settings(this).currentConfig()
        val active = cfg.activeProfile()
        if (!active.isLoggedIn || !active.hasValidEndpointAndAccount()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        binding.tvServerSubtitle.text = active.displaySummary()
        binding.switchLogCapture.isChecked = cfg.onDemandLoggingEnabled
        updateLogHeaderUi(cfg.onDemandLoggingEnabled)
        updateSurvivalBanner()
    }

    private fun updateLogHeaderUi(loggingEnabled: Boolean) {
        binding.tvLogToggleTitle.text = if (logExpanded) "진단 로그 ▾" else "진단 로그 ▸"
        binding.layoutLogBody.visibility = if (logExpanded) View.VISIBLE else View.GONE
        binding.tvLogActivePill.visibility = if (loggingEnabled) View.VISIBLE else View.GONE
    }

    private fun observeState() {
        val logger = AppRuntime.logger(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AppRuntime.statusFlow.collect { status ->
                        binding.tvServerBadge.text = status.serverPhase.label
                        applyBadgeStyle(binding.tvServerBadge, status.serverPhase)
                        binding.tvServerDetail.text = status.serverDetail

                        binding.tvBleBadge.text = status.blePhase.label
                        applyBadgeStyle(binding.tvBleBadge, status.blePhase)
                        binding.tvBleDetail.text = status.bleDetail
                        binding.tvBleDeviceLabel.text = "등록 기기: ${status.bleDeviceLabel}"
                    }
                }
                launch {
                    logger.linesFlow.collect { lines ->
                        if (lines.isEmpty()) {
                            val on = AppRuntime.settings(this@MainActivity).currentConfig().onDemandLoggingEnabled
                            binding.tvLogContent.text = if (on) {
                                "로그 수집 대기 중..."
                            } else {
                                "로그 수집이 꺼져 있습니다 (배터리 절약 모드). 필요 시 위 스위치를 켜세요."
                            }
                        } else {
                            binding.tvLogContent.text = lines.joinToString("\n")
                            if (logExpanded) {
                                binding.scrollLog.post {
                                    binding.scrollLog.fullScroll(View.FOCUS_DOWN)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun applyBadgeStyle(view: android.widget.TextView, phase: LinkPhase) {
        val (bgRes, fgRes) = when (phase) {
            LinkPhase.CONNECTED -> R.color.sl_ok_bg to R.color.sl_ok
            LinkPhase.CONNECTING, LinkPhase.AUTHENTICATING, LinkPhase.RECONNECTING ->
                R.color.sl_warn_bg to R.color.sl_warn
            LinkPhase.DISCONNECTED, LinkPhase.AUTH_ERROR, LinkPhase.ERROR ->
                R.color.sl_err_bg to R.color.sl_err
            LinkPhase.IDLE -> R.color.sl_neutral_bg to R.color.sl_neutral
        }
        view.setBackgroundColor(ContextCompat.getColor(this, bgRes))
        view.setTextColor(ContextCompat.getColor(this, fgRes))
    }

    private fun updateSurvivalBanner() {
        val missingPerms = missingRuntimePermissions()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBat = pm.isIgnoringBatteryOptimizations(packageName)

        when {
            missingPerms.isNotEmpty() -> {
                binding.cardSurvivalBanner.visibility = View.VISIBLE
                binding.tvSurvivalBanner.text = "차량 BT 연결 및 상태 알림을 위해 권한 허용이 필요합니다."
                binding.btnFixSurvival.setOnClickListener { requestMissingPermissions() }
            }
            !ignoringBat -> {
                binding.cardSurvivalBanner.visibility = View.VISIBLE
                binding.tvSurvivalBanner.text = "백그라운드 종료 방지를 위해 설정에서 배터리 최적화 예외를 켜주세요."
                binding.btnFixSurvival.setOnClickListener {
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            else -> binding.cardSurvivalBanner.visibility = View.GONE
        }
    }

    private fun missingRuntimePermissions(): List<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            required += Manifest.permission.BLUETOOTH_SCAN
            required += Manifest.permission.BLUETOOTH_CONNECT
        } else {
            required += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        return required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestMissingPermissions() {
        val missing = missingRuntimePermissions()
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        }
    }
}
