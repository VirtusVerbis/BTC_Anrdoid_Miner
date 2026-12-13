package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeThermalControlTest {

    private val tuning = ComputeThermalControl.ThermalTuningConstants(
        throttleSleepMs = 100_000L,
        stepUpMs = 1_000L,
        stepDownMs = 5_000L,
        sleepMaxMs = 100_000L,
        targetLoRatio = 0.90,
        targetHiRatio = 0.95,
    )

    private val sampleSnap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(60.0, 70.0),
        cpuTempsC = listOf(65.0),
        gpussTempsC = emptyList(),
        gpuTempsC = emptyList(),
        skinC = null,
        batterySysfsC = null,
        cpuCurKhz = null,
        cpuMaxKhz = null,
        gpuCurHz = null,
        gpuMaxHz = null,
    )

    @Test
    fun controlTempC_cpuMaxOfZones() {
        assertEquals(70.0, ComputeThermalControl.controlTempC(sampleSnap, ComputeThermalControl.Domain.CPU)!!, 0.001)
        assertNull(ComputeThermalControl.controlTempC(sampleSnap, ComputeThermalControl.Domain.GPU))
    }

    @Test
    fun domainTempStats_avgAndPeak() {
        val stats = ComputeThermalControl.domainTempStats(sampleSnap, ComputeThermalControl.Domain.CPU)!!
        assertEquals(65.0, stats.avgC, 0.001)
        assertEquals(70.0, stats.peakC, 0.001)
    }

    @Test
    fun cliffControlTempC_usesMaxOfAvgAndTop3() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 65.0, peakC = 70.0)
        assertEquals(96.0, ComputeThermalControl.cliffControlTempC(stats, 96.0), 0.001)
        assertEquals(65.0, ComputeThermalControl.cliffControlTempC(stats, 60.0), 0.001)
    }

    @Test
    fun binaryThrottle_activeAboveMax() {
        val prev = ComputeThermalControl.ThermalThrottleState()
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = 76.0,
            userMaxC = 75,
            autoTuningEnabled = false,
            previous = prev,
            tuning = tuning,
        )
        assertTrue(r.state.lastThrottleActive)
        assertEquals(100_000L, r.sleepForEngineMs)
    }

    @Test
    fun binaryThrottle_clearsBelow90PercentMax() {
        val prev = ComputeThermalControl.ThermalThrottleState(lastThrottleActive = true)
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = 67.0,
            userMaxC = 75,
            autoTuningEnabled = false,
            previous = prev,
            tuning = tuning,
        )
        assertFalse(r.state.lastThrottleActive)
        assertEquals(0L, r.sleepForEngineMs)
    }

    @Test
    fun autoTune_increasesSleepInUpperBand() {
        val prev = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 0L)
        val userMax = 75
        val tempInBand = userMax * 0.96
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = tempInBand,
            userMaxC = userMax,
            autoTuningEnabled = true,
            previous = prev,
            tuning = tuning,
        )
        assertEquals(1_000L, r.state.throttleSleepMs)
        assertEquals(MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING, r.state.direction)
    }

    @Test
    fun emergencyStop_avg_requiresSevenTicks() {
        var state = ComputeThermalControl.ComputeEmergencyStopState()
        val stats = ComputeThermalControl.DomainTempStats(avgC = 91.0, peakC = 95.0)
        repeat(MiningConfig.COMPUTE_EMERGENCY_AVG_SECONDS - 1) {
            val r = ComputeThermalControl.stepComputeEmergencyStop(stats, state)
            assertFalse(r.shouldStop)
            state = r.state
        }
        val stop = ComputeThermalControl.stepComputeEmergencyStop(stats, state)
        assertTrue(stop.shouldStop)
        assertEquals(91.0, stop.stopTempC!!, 0.001)
    }

    @Test
    fun emergencyStop_hysteresis_resetsStreak() {
        var state = ComputeThermalControl.ComputeEmergencyStopState(avgStreak = 5)
        val cool = ComputeThermalControl.DomainTempStats(avgC = 80.0, peakC = 85.0)
        val r = ComputeThermalControl.stepComputeEmergencyStop(cool, state)
        assertFalse(r.shouldStop)
        assertEquals(0, r.state.avgStreak)
    }

    @Test
    fun emergencyStop_highPeakLowAvg_doesNotStop() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 71.0, peakC = 103.0)
        val r = ComputeThermalControl.stepComputeEmergencyStop(stats, ComputeThermalControl.ComputeEmergencyStopState())
        assertFalse(r.shouldStop)
    }

    @Test
    fun computeThermalConstants() {
        assertEquals(92, MiningConfig.COMPUTE_TEMP_SLIDER_MAX)
        assertEquals(90, MiningConfig.COMPUTE_EMERGENCY_AVG_STOP_C)
        assertEquals(7, MiningConfig.COMPUTE_EMERGENCY_AVG_SECONDS)
        assertEquals(12, MiningConfig.COMPUTE_EARLY_OUTLIER_PEAK_SECONDS)
    }
}