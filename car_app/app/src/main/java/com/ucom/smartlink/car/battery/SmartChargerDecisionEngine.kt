package com.ucom.smartlink.car.battery

import com.ucom.smartlink.car.config.ChargerPolicy
import java.util.Locale

/**
 * Pure Kotlin decision engine for BCM USB charger control (`XT+CHARGER1` / `XT+CHARGER0`)
 * with temperature lockout hysteresis and vehicle 12V battery voltage protection.
 */
class SmartChargerDecisionEngine {
    enum class Action {
        HOLD,
        TURN_ON,
        TURN_OFF
    }

    data class Decision(
        val action: Action,
        val reason: String,
        val nextThermalLockout: Boolean
    )

    fun evaluate(
        policy: ChargerPolicy,
        phonePercent: Int,
        phoneTempCelsius: Float,
        vehicleVoltageV: Float,
        currentChargerOn: Boolean?,
        thermalLockoutActive: Boolean
    ): Decision {
        if (!policy.enabled) {
            return Decision(Action.HOLD, "스마트 충전 비활성", false)
        }

        // 1. High-temperature safety cutoff + hysteresis lockout
        if (phoneTempCelsius >= policy.maxTempCelsius) {
            return if (currentChargerOn != false) {
                Decision(
                    Action.TURN_OFF,
                    "고온 보호 차단 (%.1f°C >= %.1f°C)".format(phoneTempCelsius, policy.maxTempCelsius),
                    nextThermalLockout = true
                )
            } else {
                Decision(
                    Action.HOLD,
                    "고온 차단 유지 (%.1f°C)".format(phoneTempCelsius),
                    nextThermalLockout = true
                )
            }
        }

        val lockout = if (thermalLockoutActive && phoneTempCelsius > policy.resumeTempCelsius) {
            return if (currentChargerOn != false) {
                Decision(
                    Action.TURN_OFF,
                    "냉각 대기 중 (%.1f°C > %.1f°C)".format(phoneTempCelsius, policy.resumeTempCelsius),
                    nextThermalLockout = true
                )
            } else {
                Decision(
                    Action.HOLD,
                    "냉각 대기 유지 (%.1f°C)".format(phoneTempCelsius),
                    nextThermalLockout = true
                )
            }
        } else {
            false
        }

        // 2. Vehicle 12V battery protection when parked (unless phone battery is critically low)
        if (policy.vehicleVoltageGuardEnabled &&
            vehicleVoltageV > 0.0f &&
            vehicleVoltageV < policy.minVehicleVoltage &&
            phonePercent > policy.emergencyLowPhonePercent
        ) {
            return if (currentChargerOn != false) {
                Decision(
                    Action.TURN_OFF,
                    "차량 배터리 보호 차단 (%.1fV < %.1fV, 폰 %d%%)".format(
                        vehicleVoltageV,
                        policy.minVehicleVoltage,
                        phonePercent
                    ),
                    nextThermalLockout = lockout
                )
            } else {
                Decision(
                    Action.HOLD,
                    "차량 저전압 보호 유지 (%.1fV)".format(vehicleVoltageV),
                    nextThermalLockout = lockout
                )
            }
        }

        // 3. Phone battery upper/lower hysteresis thresholds
        if (phonePercent >= policy.stopChargePercent) {
            return if (currentChargerOn != false) {
                Decision(
                    Action.TURN_OFF,
                    "목표 충전 상한 도달 (%d%% >= %d%%)".format(phonePercent, policy.stopChargePercent),
                    nextThermalLockout = lockout
                )
            } else {
                Decision(Action.HOLD, "완충 상한 대기 (%d%%)".format(phonePercent), nextThermalLockout = lockout)
            }
        }

        if (phonePercent <= policy.startChargePercent) {
            return if (currentChargerOn != true) {
                Decision(
                    Action.TURN_ON,
                    "충전 시작 (%d%% <= %d%%)".format(phonePercent, policy.startChargePercent),
                    nextThermalLockout = lockout
                )
            } else {
                Decision(Action.HOLD, "충전 중 (%d%%)".format(phonePercent), nextThermalLockout = lockout)
            }
        }

        return Decision(Action.HOLD, "유지 구간 (%d%%)".format(phonePercent), nextThermalLockout = lockout)
    }

    fun formatSummary(phonePercent: Int, phoneTempCelsius: Float, decision: Decision): String {
        val tempStr = String.format(Locale.US, "%.1f", phoneTempCelsius)
        return "${phonePercent}% / ${tempStr}°C\n${decision.reason}"
    }
}
