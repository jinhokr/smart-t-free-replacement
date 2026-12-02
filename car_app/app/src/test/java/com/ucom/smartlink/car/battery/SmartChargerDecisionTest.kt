package com.ucom.smartlink.car.battery

import com.ucom.smartlink.car.config.ChargerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartChargerDecisionTest {
    private val engine = SmartChargerDecisionEngine()
    private val policy = ChargerPolicy(
        enabled = true,
        startChargePercent = 55,
        stopChargePercent = 85,
        maxTempCelsius = 45.0f,
        resumeTempCelsius = 40.0f,
        minVehicleVoltage = 11.8f,
        vehicleVoltageGuardEnabled = true,
        emergencyLowPhonePercent = 20
    )

    @Test
    fun highTempTriggersCutoffAndLockoutUntilCooled() {
        val hot = engine.evaluate(policy, 50, 46.0f, 12.6f, currentChargerOn = true, thermalLockoutActive = false)
        assertEquals(SmartChargerDecisionEngine.Action.TURN_OFF, hot.action)
        assertTrue(hot.nextThermalLockout)

        // Still above 40°C resume threshold -> stays off even at low battery
        val cooling = engine.evaluate(policy, 48, 42.0f, 12.6f, currentChargerOn = false, thermalLockoutActive = true)
        assertEquals(SmartChargerDecisionEngine.Action.HOLD, cooling.action)
        assertTrue(cooling.nextThermalLockout)

        // Cooled to 39.5°C -> releases lockout and starts charging
        val cooled = engine.evaluate(policy, 48, 39.5f, 12.6f, currentChargerOn = false, thermalLockoutActive = true)
        assertEquals(SmartChargerDecisionEngine.Action.TURN_ON, cooled.action)
        assertFalse(cooled.nextThermalLockout)
    }

    @Test
    fun vehicleLowVoltageProtectsCarBatteryUnlessPhoneCritical() {
        val lowVolt = engine.evaluate(policy, 50, 25.0f, 11.6f, currentChargerOn = true, thermalLockoutActive = false)
        assertEquals(SmartChargerDecisionEngine.Action.TURN_OFF, lowVolt.action)

        val emergency = engine.evaluate(policy, 18, 25.0f, 11.6f, currentChargerOn = false, thermalLockoutActive = false)
        assertEquals(SmartChargerDecisionEngine.Action.TURN_ON, emergency.action)
    }

    @Test
    fun formatSummaryDoesNotCrashWithPercentInReason() {
        val dec = engine.evaluate(policy, 100, 27.3f, -1.0f, currentChargerOn = null, thermalLockoutActive = false)
        val summary = engine.formatSummary(100, 27.3f, dec)
        assertTrue(summary.contains("100%"))
        assertTrue(summary.contains("27.3°C"))
    }
}
