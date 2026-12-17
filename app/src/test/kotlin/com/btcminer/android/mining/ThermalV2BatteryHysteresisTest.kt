package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalV2BatteryHysteresisTest {

    @Test
    fun stepSleepMs_belowLo_decreases() {
        val v = ThermalV2BatteryHysteresis.stepSleepMs(8_000L, 30.0, maxBatteryTempC = 38, capMs = 10_000L)
        assertEquals(3_000L, v)
    }

    @Test
    fun stepSleepMs_deadBand_holds() {
        val v = ThermalV2BatteryHysteresis.stepSleepMs(2_000L, 36.0, maxBatteryTempC = 38, capMs = 10_000L)
        assertEquals(2_000L, v)
    }

    @Test
    fun stepSleepMs_aboveHi_increases() {
        val v = ThermalV2BatteryHysteresis.stepSleepMs(0L, 36.5, maxBatteryTempC = 38, capMs = 10_000L)
        assertEquals(1_000L, v)
    }

    @Test
    fun stepSleepMs_atMax_returnsCap() {
        val v = ThermalV2BatteryHysteresis.stepSleepMs(0L, 40.0, maxBatteryTempC = 38, capMs = 5_000L)
        assertEquals(5_000L, v)
    }

    @Test
    fun guardrails_activeAboveHi() {
        assertTrue(ThermalV2BatteryHysteresis.guardrailsActive(36.5, 38, batteryRisingFast = false))
        assertFalse(ThermalV2BatteryHysteresis.guardrailsActive(34.0, 38, batteryRisingFast = false))
    }
}