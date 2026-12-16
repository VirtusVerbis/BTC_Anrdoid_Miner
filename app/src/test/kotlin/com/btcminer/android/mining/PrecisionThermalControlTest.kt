package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrecisionThermalControlTest {

    private val tuning = ComputeThermalControl.ThermalTuningConstants(
        throttleSleepMs = 100_000L,
        stepUpMs = 1_000L,
        stepDownMs = 5_000L,
        sleepMaxMs = 100_000L,
        targetLoRatio = 0.90,
        targetHiRatio = 0.95,
    )

    @Test
    fun pi_increasesSleepWhenAboveSetpoint() {
        val setpoint = PrecisionThermalSetpoint.Resolved(setpointC = 75.0, deltaC = 2.0, calibrationBundleId = null)
        val prev = PrecisionThermalControl.State(lastBaselineSleepMs = 5_000L, throttleSleepMs = 5_000L)
        val result = PrecisionThermalControl.step(
            domain = ComputeThermalControl.Domain.CPU,
            tempC = 78.0,
            userMaxC = 82,
            setpoint = setpoint,
            domainHs = 1.0e6,
            earlySleepMs = 0L,
            previous = prev,
            tuning = tuning,
        )
        assertTrue(result.sleepForEngineMs >= 5_000L)
        assertTrue(result.telemetry.outerMode == "PI" || result.telemetry.outerMode == "ESC")
    }

    @Test
    fun cliffAtMax_usesRampNotPi() {
        val setpoint = PrecisionThermalSetpoint.Resolved(setpointC = 75.0, deltaC = 2.0, calibrationBundleId = null)
        val prev = PrecisionThermalControl.State(
            throttleSleepMs = 5_000L,
            lastBaselineSleepMs = 5_000L,
            atMaxStreak = 1,
        )
        val result = PrecisionThermalControl.step(
            domain = ComputeThermalControl.Domain.CPU,
            tempC = 80.0,
            userMaxC = 80,
            setpoint = setpoint,
            domainHs = 1.0e6,
            earlySleepMs = 0L,
            previous = prev,
            tuning = tuning,
        )
        assertTrue(result.telemetry.atCliff)
        assertEquals("CLIFF", result.telemetry.outerMode)
    }

    @Test
    fun escPhaseAdvancesNearSetpoint() {
        val setpoint = PrecisionThermalSetpoint.Resolved(setpointC = 78.0, deltaC = 2.0, calibrationBundleId = null)
        var state = PrecisionThermalControl.State(lastBaselineSleepMs = 2_000L, throttleSleepMs = 2_000L)
        val phase0 = state.escPhaseRad
        repeat(5) {
            val result = PrecisionThermalControl.step(
                domain = ComputeThermalControl.Domain.GPU,
                tempC = 77.5,
                userMaxC = 82,
                setpoint = setpoint,
                domainHs = 2.0e6,
                earlySleepMs = 0L,
                previous = state,
                tuning = tuning,
            )
            state = result.state
        }
        assertTrue(state.escPhaseRad > phase0)
    }
}