package com.ucom.smartlink.user.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.ucom.smartlink.user.R
import com.ucom.smartlink.user.config.UserSettingsRepository
import com.ucom.smartlink.user.databinding.ActivitySignupBinding
import com.ucom.smartlink.user.net.UserTcpClient
import com.ucom.smartlink.user.protocol.UserProtocolCodec
import kotlinx.coroutines.launch

class SignupActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySignupBinding
    private lateinit var host: String
    private var port: Int = UserSettingsRepository.DEFAULT_PORT

    private var checkedAvailableId: String? = null
    private var submitting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySignupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        host = intent.getStringExtra(EXTRA_HOST).orEmpty().ifBlank { UserSettingsRepository.COMPANY_DEFAULT_HOST }
        port = intent.getIntExtra(EXTRA_PORT, UserSettingsRepository.DEFAULT_PORT)
        binding.tvSignupEndpoint.text = "대상 서버: 기존 서버"

        binding.btnBackSignup.setOnClickListener { finish() }
        binding.etSignupId.doAfterTextChanged {
            if (it?.toString()?.trim() != checkedAvailableId) {
                checkedAvailableId = null
                binding.tvIdCheckStatus.visibility = View.GONE
            }
        }
        binding.btnCheckId.setOnClickListener { checkIdDuplicate() }
        binding.btnSubmitSignup.setOnClickListener { submitSignup() }
    }

    private fun checkIdDuplicate() {
        val userId = binding.etSignupId.text?.toString()?.trim().orEmpty()
        if (userId.length < 3) {
            showIdStatus("아이디는 3자 이상 입력해 주세요.", isOk = false)
            return
        }
        binding.btnCheckId.isEnabled = false
        lifecycleScope.launch {
            val res = UserTcpClient.sendAccountRequest(
                host = host,
                port = port,
                requestJson = UserProtocolCodec.buildCheckIdJson(userId)
            )
            binding.btnCheckId.isEnabled = true
            res.onSuccess { json ->
                val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true)
                if (ok) {
                    checkedAvailableId = userId
                    showIdStatus("사용 가능한 아이디입니다.", isOk = true)
                } else {
                    checkedAvailableId = null
                    showIdStatus(
                        json.optString("REASON", "이미 사용 중인 아이디입니다."),
                        isOk = false
                    )
                }
            }.onFailure { ex ->
                showIdStatus(ex.message ?: "중복 확인에 실패했습니다.", isOk = false)
            }
        }
    }

    private fun submitSignup() {
        if (submitting) return
        val userId = binding.etSignupId.text?.toString()?.trim().orEmpty()
        val pw = binding.etSignupPw.text?.toString().orEmpty()
        val pwConfirm = binding.etSignupPwConfirm.text?.toString().orEmpty()
        val name = binding.etSignupName.text?.toString()?.trim().orEmpty()
        val phone = binding.etSignupPhone.text?.toString()?.trim().orEmpty()
        val email = binding.etSignupEmail.text?.toString()?.trim().orEmpty()
        val carType = binding.etSignupCarType.text?.toString()?.trim().orEmpty()
        val carNumber = binding.etSignupCarNumber.text?.toString()?.trim().orEmpty()

        val err = when {
            userId.length < 3 -> "아이디는 3자 이상 입력해 주세요."
            checkedAvailableId != userId -> "아이디 '중복 확인'을 먼저 완료해 주세요."
            pw.length < 6 -> "비밀번호는 6자 이상 입력해 주세요."
            pw != pwConfirm -> "비밀번호 확인이 일치하지 않습니다."
            name.length < 2 -> "이름을 2자 이상 입력해 주세요."
            phone.length < 8 -> "휴대폰 번호를 정확히 입력해 주세요."
            !email.contains("@") -> "이메일 형식을 확인해 주세요."
            carType.isEmpty() -> "차종을 입력해 주세요."
            carNumber.length < 4 -> "차량번호를 입력해 주세요."
            else -> null
        }
        if (err != null) {
            showError(err)
            return
        }

        submitting = true
        binding.tvSignupError.visibility = View.GONE
        binding.btnSubmitSignup.isEnabled = false
        binding.btnSubmitSignup.text = "가입 요청 중..."

        lifecycleScope.launch {
            val req = UserProtocolCodec.buildAddUserJson(
                userId = userId,
                password = pw,
                userName = name,
                telephone = phone,
                email = email,
                carType = carType,
                carNumber = carNumber
            )
            val res = UserTcpClient.sendAccountRequest(host, port, req)
            submitting = false
            binding.btnSubmitSignup.isEnabled = true
            binding.btnSubmitSignup.text = "가입 완료"

            res.onSuccess { json ->
                val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true)
                if (ok) {
                    setResult(
                        RESULT_OK,
                        Intent()
                            .putExtra(EXTRA_SIGNED_UP_ID, userId)
                            .putExtra(EXTRA_SIGNED_UP_PW, pw)
                    )
                    finish()
                } else {
                    val rawReason = json.optString("REASON", "").trim()
                    val reason = if (rawReason.isEmpty() || rawReason.equals("NONE", ignoreCase = true)) {
                        "회원가입에 실패했습니다. 이미 가입된 휴대폰 번호인지 확인해 주세요."
                    } else {
                        rawReason
                    }
                    showError(reason)
                }
            }.onFailure { ex ->
                showError(ex.message ?: "회원가입 요청 중 오류가 발생했습니다.")
            }
        }
    }

    private fun showIdStatus(text: String, isOk: Boolean) {
        binding.tvIdCheckStatus.text = text
        binding.tvIdCheckStatus.setTextColor(
            ContextCompat.getColor(this, if (isOk) R.color.sl_ok else R.color.sl_err)
        )
        binding.tvIdCheckStatus.visibility = View.VISIBLE
    }

    private fun showError(msg: String) {
        binding.tvSignupError.text = msg
        binding.tvSignupError.visibility = View.VISIBLE
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_HOST = "extra_host"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_SIGNED_UP_ID = "extra_signed_up_id"
        const val EXTRA_SIGNED_UP_PW = "extra_signed_up_pw"
    }
}
