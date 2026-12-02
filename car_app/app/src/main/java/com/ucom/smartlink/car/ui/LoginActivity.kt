package com.ucom.smartlink.car.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ucom.smartlink.car.R
import com.ucom.smartlink.car.config.AppSettingsRepository
import com.ucom.smartlink.car.config.ServerMode
import com.ucom.smartlink.car.config.ServerProfile
import com.ucom.smartlink.car.databinding.ActivityLoginBinding
import com.ucom.smartlink.car.net.EzCarTcpClient
import com.ucom.smartlink.car.service.AppRuntime
import com.ucom.smartlink.car.service.ServiceWatchdogWorker
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLoginBinding
    private var selectedMode = ServerMode.COMPANY

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        proceedToMain()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val isEditMode = intent.getBooleanExtra(EXTRA_EDIT_MODE, false)
        binding.btnCloseLogin.visibility = if (isEditMode) View.VISIBLE else View.GONE
        binding.btnCloseLogin.setOnClickListener { finish() }

        val repo = AppRuntime.settings(this)
        selectedMode = repo.currentConfig().activeServerMode
        binding.toggleServerGroup.check(
            if (selectedMode == ServerMode.PERSONAL) R.id.btnSelectPersonal else R.id.btnSelectCompany
        )
        loadModeFields(selectedMode)

        binding.toggleServerGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMode = if (checkedId == R.id.btnSelectCompany) ServerMode.COMPANY else ServerMode.PERSONAL
            loadModeFields(selectedMode)
        }

        binding.btnLoginConnect.setOnClickListener {
            val profile = readProfileFromInputs(isLoggedIn = true) ?: return@setOnClickListener
            setBusy(true)
            lifecycleScope.launch {
                val res = EzCarTcpClient.verifyCredentials(profile)
                setBusy(false)
                res.onSuccess { msg ->
                    repo.setActiveServerMode(profile.mode)
                    repo.saveProfile(profile)
                    Toast.makeText(this@LoginActivity, msg, Toast.LENGTH_SHORT).show()
                    requestPermissionsAndStart()
                }.onFailure { err ->
                    Toast.makeText(
                        this@LoginActivity,
                        "로그인 확인 실패: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun loadModeFields(mode: ServerMode) {
        val cfg = AppRuntime.settings(this).currentConfig()
        val p = if (mode == ServerMode.PERSONAL) cfg.personalProfile else cfg.companyProfile
        binding.layoutServerEndpoint.visibility =
            if (mode == ServerMode.COMPANY) View.GONE else View.VISIBLE
        binding.etHost.setText(if (mode == ServerMode.COMPANY) "" else p.host)
        binding.etPort.setText(p.port.toString())
        binding.etUserId.setText(p.userId)
        binding.etPassword.setText(p.password)
    }

    private fun readProfileFromInputs(isLoggedIn: Boolean): ServerProfile? {
        val host = if (selectedMode == ServerMode.COMPANY) {
            AppSettingsRepository.DEFAULT_COMPANY_HOST
        } else {
            binding.etHost.text?.toString()?.trim().orEmpty()
        }
        val port = if (selectedMode == ServerMode.COMPANY) {
            AppSettingsRepository.DEFAULT_PORT
        } else {
            binding.etPort.text?.toString()?.trim()?.toIntOrNull() ?: AppSettingsRepository.DEFAULT_PORT
        }
        val userId = binding.etUserId.text?.toString()?.trim().orEmpty()
        val password = binding.etPassword.text?.toString().orEmpty()
        if (host.isBlank() || userId.isBlank() || password.isBlank()) {
            Toast.makeText(
                this,
                if (selectedMode == ServerMode.COMPANY) {
                    "아이디와 비밀번호를 모두 입력하세요."
                } else {
                    "서버 주소, 아이디, 비밀번호를 모두 입력하세요."
                },
                Toast.LENGTH_SHORT
            ).show()
            return null
        }
        return ServerProfile(
            mode = selectedMode,
            host = host,
            port = port.coerceIn(1, 65535),
            userId = userId,
            password = password,
            isLoggedIn = isLoggedIn
        )
    }

    private fun setBusy(busy: Boolean) {
        binding.progressLogin.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnLoginConnect.isEnabled = !busy
        binding.btnCloseLogin.isEnabled = !busy
    }

    private fun requestPermissionsAndStart() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms += Manifest.permission.BLUETOOTH_SCAN
            perms += Manifest.permission.BLUETOOTH_CONNECT
        } else {
            perms += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            proceedToMain()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun proceedToMain() {
        ServiceWatchdogWorker.schedule(this)
        ServiceWatchdogWorker.startBridgeService(this)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    companion object {
        const val EXTRA_EDIT_MODE = "extra_edit_mode"
    }
}
