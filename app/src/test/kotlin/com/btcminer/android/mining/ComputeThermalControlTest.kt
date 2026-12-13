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
    fun emaCliffControlTempC_dampensSingleSpike() {
        val prev = 45.0
        val filtered = ComputeThermalControl.emaCliffControlTempC(80.0, prev)
        assertTrue(filtered < 75.0)
        assertTrue(filtered > prev)
    }

    @Test
    fun emaCliffControlTempC_tracksSustainedRise() {
        var filtered = ComputeThermalControl.emaCliffControlTempC(70.0, null)
        repeat(10) {
            filtered = ComputeThermalControl.emaCliffControlTempC(72.0, filtered)
        }
        assertTrue(filtered >= 71.0)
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
    fun autoTune_atMax_singleTickDoesNotRamp() {
        val userMax = 75
        val prev = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 5_000L)
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = userMax.toDouble(),
            userMaxC = userMax,
            autoTuningEnabled = true,
            previous = prev,
            tuning = tuning,
        )
        assertEquals(5_000L, r.sleepForEngineMs)
        assertEquals(1, r.state.atMaxStreak)
        assertEquals(MiningForegroundService.AUTO_TUNING_DIRECTION_NONE, r.state.direction)
    }

    @Test
    fun autoTune_atMax_rampsUntilSustainThenFullThrottle() {
        val userMax = 75
        var state = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 5_000L)
        val sustain = MiningConfig.COMPUTE_CLIFF_FULL_THROTTLE_SUSTAIN_SECONDS
        repeat(sustain - 1) {
            val r = ComputeThermalControl.stepThermalThrottle(
                tempC = userMax.toDouble(),
                userMaxC = userMax,
                autoTuningEnabled = true,
                previous = state,
                tuning = tuning,
            )
            assertTrue(r.sleepForEngineMs < tuning.throttleSleepMs)
            assertEquals(it + 1, r.state.atMaxStreak)
            state = r.state
        }
        val full = ComputeThermalControl.stepThermalThrottle(
            tempC = userMax.toDouble(),
            userMaxC = userMax,
            autoTuningEnabled = true,
            previous = state,
            tuning = tuning,
        )
        assertEquals(tuning.throttleSleepMs, full.sleepForEngineMs)
        assertEquals(sustain, full.state.atMaxStreak)
    }

    @Test
    fun autoTune_atMax_hybridBlocksFullUntilGateOpens() {
        val userMax = 75
        val blocked = ComputeHybridCliffGate.Context(
            allowsFullCliffThrottle = false,
            deferHuntBandRamp = false,
        )
        var state = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 5_000L)
        val sustain = MiningConfig.COMPUTE_CLIFF_FULL_THROTTLE_SUSTAIN_SECONDS
        repeat(sustain) {
            val r = ComputeThermalControl.stepThermalThrottle(
                tempC = userMax.toDouble(),
                userMaxC = userMax,
                autoTuningEnabled = true,
                previous = state,
                tuning = tuning,
                hybrid = blocked,
            )
            assertTrue(r.sleepForEngineMs < tuning.throttleSleepMs)
            state = r.state
        }
    }

    @Test
    fun autoTune_huntBand_deferredWhenHybridSaysSo() {
        val userMax = 75
        val defer = ComputeHybridCliffGate.Context(
            allowsFullCliffThrottle = false,
            deferHuntBandRamp = true,
        )
        val tempInBand = userMax * 0.96
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = tempInBand,
            userMaxC = userMax,
            autoTuningEnabled = true,
            previous = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 0L),
            tuning = tuning,
            hybrid = defer,
        )
        assertEquals(0L, r.sleepForEngineMs)
        assertEquals(MiningForegroundService.AUTO_TUNING_DIRECTION_NONE, r.state.direction)
    }

    @Test
    fun autoTune_fastDecay_wellBelowTargetLo() {
        val userMax = 75
        val targetLo = userMax * tuning.targetLoRatio
        val tempC = targetLo - MiningConfig.COMPUTE_AUTO_TUNE_FAST_DECAY_MARGIN_C - 1.0
        val prev = ComputeThermalControl.ThermalThrottleState(throttleSleepMs = 50_000L)
        val r = ComputeThermalControl.stepThermalThrottle(
            tempC = tempC,
            userMaxC = userMax,
            autoTuningEnabled = true,
            previous = prev,
            tuning = tuning,
        )
        val expectedStep = tuning.stepDownMs * MiningConfig.COMPUTE_AUTO_TUNE_FAST_DECAY_MULTIPLIER
        assertEquals(50_000L - expectedStep, r.sleepForEngineMs)
        assertEquals(0, r.state.atMaxStreak)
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