package com.ucom.smartlink.user.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ucom.smartlink.user.R
import com.ucom.smartlink.user.UserApplication
import com.ucom.smartlink.user.config.ServerMode
import com.ucom.smartlink.user.config.ServerProfile
import com.ucom.smartlink.user.config.UserSettingsRepository
import com.ucom.smartlink.user.databinding.ActivityLoginBinding
import com.ucom.smartlink.user.net.UserTcpClient
import com.ucom.smartlink.user.protocol.UserProtocolCodec
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLoginBinding
    private var selectedMode: ServerMode = ServerMode.COMPANY
    private var editMode: Boolean = false
    private var isVerifying: Boolean = false

    private val signupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            val id = res.data?.getStringExtra(SignupActivity.EXTRA_SIGNED_UP_ID).orEmpty()
            val pw = res.data?.getStringExtra(SignupActivity.EXTRA_SIGNED_UP_PW).orEmpty()
            if (id.isNotBlank()) binding.etUserId.setText(id)
            if (pw.isNotBlank()) binding.etPassword.setText(pw)
            Toast.makeText(this, "회원가입 완료! '시작'을 눌러 로그인하세요.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val settings = (application as UserApplication).sessionManager.settings
        val config = settings.currentConfig()
        editMode = intent.getBooleanExtra(EXTRA_EDIT_MODE, false)
        selectedMode = ServerMode.fromKey(intent.getStringExtra(EXTRA_INITIAL_MODE))
            .takeIf { intent.hasExtra(EXTRA_INITIAL_MODE) }
            ?: config.activeServerMode

        binding.btnCancelLogin.visibility = if (editMode) View.VISIBLE else View.GONE
        binding.btnCancelLogin.setOnClickListener { finish() }

        binding.toggleServerMode.check(
            if (selectedMode == ServerMode.PERSONAL) R.id.btnServerPersonal else R.id.btnServerCompany
        )
        loadProfileFields(selectedMode)

        binding.toggleServerMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMode = if (checkedId == R.id.btnServerCompany) ServerMode.COMPANY else ServerMode.PERSONAL
            binding.tvLoginMessage.visibility = View.GONE
            loadProfileFields(selectedMode)
        }

        binding.btnLogin.setOnClickListener { submitLogin() }
        binding.btnOpenSignup.setOnClickListener { openSignup() }
        binding.btnFindId.setOnClickListener { showFindIdDialog() }
        binding.btnFindPw.setOnClickListener { showFindPwDialog() }
    }

    private fun loadProfileFields(mode: ServerMode) {
        val profile = (application as UserApplication).sessionManager.settings.readProfile(mode)
        binding.layoutServerEndpoint.visibility =
            if (mode == ServerMode.COMPANY) View.GONE else View.VISIBLE
        binding.etHost.setText(if (mode == ServerMode.COMPANY) "" else profile.host)
        binding.etPort.setText(profile.port.toString())
        binding.etUserId.setText(profile.userId)
        binding.etPassword.setText(profile.password)
        binding.layoutCompanyAccountActions.visibility =
            if (mode == ServerMode.COMPANY) View.VISIBLE else View.GONE
    }

    private fun currentEndpoint(): Pair<String, Int>? {
        if (selectedMode == ServerMode.COMPANY) {
            return UserSettingsRepository.COMPANY_DEFAULT_HOST to UserSettingsRepository.DEFAULT_PORT
        }
        val host = binding.etHost.text?.toString()?.trim().orEmpty()
        val port = binding.etPort.text?.toString()?.trim()?.toIntOrNull() ?: 0
        if (host.isEmpty() || port !in 1..65535) {
            showMessage("먼저 서버 주소와 포트를 확인해 주세요.")
            return null
        }
        return host to port
    }

    private fun openSignup() {
        val (host, port) = currentEndpoint() ?: return
        signupLauncher.launch(
            Intent(this, SignupActivity::class.java)
                .putExtra(SignupActivity.EXTRA_HOST, host)
                .putExtra(SignupActivity.EXTRA_PORT, port)
        )
    }

    private fun showFindIdDialog() {
        val (host, port) = currentEndpoint() ?: return
        val nameInput = EditText(this).apply { hint = "이름" }
        val phoneInput = EditText(this).apply {
            hint = "휴대폰 번호 (예: 01012345678)"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(nameInput)
            addView(phoneInput)
        }
        AlertDialog.Builder(this)
            .setTitle("아이디 찾기 (기존 서버)")
            .setView(box)
            .setPositiveButton("조회") { _, _ ->
                val name = nameInput.text.toString().trim()
                val phone = phoneInput.text.toString().trim()
                if (name.isEmpty() || phone.isEmpty()) {
                    Toast.makeText(this, "이름과 휴대폰 번호를 모두 입력하세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = UserTcpClient.sendAccountRequest(
                        host,
                        port,
                        UserProtocolCodec.buildFindIdJson(name, phone)
                    )
                    res.onSuccess { json ->
                        val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true)
                        val foundId = json.optString("ID", "").takeIf { !it.equals("NONE", ignoreCase = true) }.orEmpty()
                        val msg = when {
                            ok && foundId.isNotBlank() -> "찾은 아이디: $foundId"
                            ok -> "아이디 정보를 등록된 이메일로 전송하였습니다.\n메일함(스팸함 포함)을 확인해 주세요."
                            else -> cleanReason(json, "회원가입 당시의 정보를 확인하시고 다시 시도해 주세요.")
                        }
                        AlertDialog.Builder(this@LoginActivity)
                            .setTitle("아이디 찾기 결과")
                            .setMessage(msg)
                            .setPositiveButton("확인") { _, _ ->
                                if (ok && foundId.isNotBlank()) binding.etUserId.setText(foundId)
                            }
                            .show()
                    }.onFailure { ex ->
                        showMessage(ex.message ?: "아이디 조회 중 오류가 발생했습니다.")
                    }
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showFindPwDialog() {
        val (host, port) = currentEndpoint() ?: return
        val warnView = TextView(this).apply {
            text = "※ 조회 시 기존 비밀번호가 임시 비밀번호로 초기화되어\n가입 시 등록된 이메일로 전송됩니다."
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.sl_warn))
            setPadding(0, 0, 0, 20)
        }
        val idInput = EditText(this).apply { hint = "아이디" }
        val nameInput = EditText(this).apply { hint = "이름" }
        val phoneInput = EditText(this).apply {
            hint = "휴대폰 번호 (예: 01012345678)"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(warnView)
            addView(idInput)
            addView(nameInput)
            addView(phoneInput)
        }
        AlertDialog.Builder(this)
            .setTitle("비밀번호 찾기 (기존 서버)")
            .setView(box)
            .setPositiveButton("조회") { _, _ ->
                val id = idInput.text.toString().trim()
                val name = nameInput.text.toString().trim()
                val phone = phoneInput.text.toString().trim()
                if (id.isEmpty() || name.isEmpty() || phone.isEmpty()) {
                    Toast.makeText(this, "아이디, 이름, 휴대폰 번호를 모두 입력하세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = UserTcpClient.sendAccountRequest(
                        host,
                        port,
                        UserProtocolCodec.buildFindPwJson(id, name, phone)
                    )
                    res.onSuccess { json ->
                        val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true)
                        val foundPw = json.optString("PASSWORD", "").takeIf { !it.equals("NONE", ignoreCase = true) }.orEmpty()
                        val msg = when {
                            ok && foundPw.isNotBlank() -> "조회된 비밀번호: $foundPw"
                            ok -> "임시 비밀번호를 등록된 이메일로 전송하였습니다.\n메일함(스팸함 포함)을 확인해 주세요."
                            else -> cleanReason(json, "회원가입 당시의 정보를 확인하시고 다시 시도해 주세요.")
                        }
                        AlertDialog.Builder(this@LoginActivity)
                            .setTitle("비밀번호 찾기 결과")
                            .setMessage(msg)
                            .setPositiveButton("확인", null)
                            .show()
                    }.onFailure { ex ->
                        showMessage(ex.message ?: "비밀번호 조회 중 오류가 발생했습니다.")
                    }
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun cleanReason(json: org.json.JSONObject, fallback: String): String {
        val raw = json.optString("REASON", "").trim()
        return if (raw.isEmpty() || raw.equals("NONE", ignoreCase = true)) fallback else raw
    }

    private fun submitLogin() {
        if (isVerifying) return
        val host = if (selectedMode == ServerMode.COMPANY) {
            UserSettingsRepository.COMPANY_DEFAULT_HOST
        } else {
            binding.etHost.text?.toString()?.trim().orEmpty()
        }
        val port = if (selectedMode == ServerMode.COMPANY) {
            UserSettingsRepository.DEFAULT_PORT
        } else {
            binding.etPort.text?.toString()?.trim()?.toIntOrNull() ?: 0
        }
        val userId = binding.etUserId.text?.toString()?.trim().orEmpty()
        val password = binding.etPassword.text?.toString().orEmpty()

        val error = when {
            host.isEmpty() -> "서버 주소를 입력해 주세요."
            port !in 1..65535 -> "포트 번호를 확인해 주세요 (1~65535)."
            userId.isEmpty() -> "아이디를 입력해 주세요."
            password.isEmpty() -> "비밀번호를 입력해 주세요."
            else -> null
        }
        if (error != null) {
            showMessage(error)
            return
        }

        val profile = ServerProfile(
            mode = selectedMode,
            host = host,
            port = port,
            userId = userId,
            password = password,
            isLoggedIn = true
        )

        isVerifying = true
        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = "로그인 확인 중..."
        binding.tvLoginMessage.visibility = View.GONE

        lifecycleScope.launch {
            val result = UserTcpClient.verifyCredentials(profile)
            isVerifying = false
            binding.btnLogin.isEnabled = true
            binding.btnLogin.text = "시작"

            result.onSuccess {
                val session = (application as UserApplication).sessionManager
                session.settings.saveLoginProfile(profile)
                session.connectActiveProfile()
                if (!editMode) {
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                }
                finish()
            }.onFailure { ex ->
                showMessage(ex.message ?: "서버 로그인에 실패했습니다.")
            }
        }
    }

    private fun showMessage(msg: String) {
        binding.tvLoginMessage.text = msg
        binding.tvLoginMessage.visibility = View.VISIBLE
    }

    companion object {
        const val EXTRA_EDIT_MODE = "extra_edit_mode"
        const val EXTRA_INITIAL_MODE = "extra_initial_mode"
    }
}
