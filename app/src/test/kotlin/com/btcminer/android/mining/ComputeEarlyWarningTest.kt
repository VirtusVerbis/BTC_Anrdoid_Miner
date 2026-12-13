package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeEarlyWarningTest {

    private val fullMs = 240_000L

    @Test
    fun outlierPeak_sustainedYieldsFullThrottleNotStop() {
        var state = ComputeEarlyWarning.State(sessionStartedAtMs = 1L)
        val stats = ComputeThermalControl.DomainTempStats(avgC = 65.0, peakC = 92.0)
        val required = MiningConfig.COMPUTE_EARLY_OUTLIER_PEAK_SECONDS
        var result = ComputeEarlyWarning.StepResult(
            state,
            0L,
            false,
            false,
            outlierFullCliff = false,
        )
        repeat(required - 1) {
            result = ComputeEarlyWarning.stepCpu(
                stats = stats,
                top3MeanC = 80.0,
                userMaxC = 75,
                cpuMaxKhz = null,
                nowMs = 100_000L,
                previous = result.state,
                fullThrottleMs = fullMs,
                earlyFullThrottlePeakC = 90,
            )
            assertFalse(result.atFullCliff)
        }
        result = ComputeEarlyWarning.stepCpu(
            stats = stats,
            top3MeanC = 80.0,
            userMaxC = 75,
            cpuMaxKhz = null,
            nowMs = 100_000L,
            previous = result.state,
            fullThrottleMs = fullMs,
            earlyFullThrottlePeakC = 90,
        )
        assertTrue(result.atFullCliff)
        assertTrue(result.outlierFullCliff)
        assertEquals(fullMs, result.sleepMs)
    }

    @Test
    fun precursor_top3NearMax_rampsSleep() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 70.0, peakC = 78.0)
        val r = ComputeEarlyWarning.stepCpu(
            stats = stats,
            top3MeanC = 72.0,
            userMaxC = 75,
            cpuMaxKhz = null,
            nowMs = 5_000L,
            previous = ComputeEarlyWarning.State(sessionStartedAtMs = 0L),
            fullThrottleMs = fullMs,
        )
        assertTrue(r.precursorActive)
        assertEquals(MiningConfig.COMPUTE_EARLY_PRECURSOR_STEP_MS, r.sleepMs)
    }

    @Test
    fun spread_belowSliderMargin_doesNotPrecursor() {
        val userMax = 85
        val stats = ComputeThermalControl.DomainTempStats(avgC = 60.0, peakC = 74.0)
        val r = ComputeEarlyWarning.stepCpu(
            stats = stats,
            top3MeanC = 65.0,
            userMaxC = userMax,
            cpuMaxKhz = null,
            nowMs = 5_000L,
            previous = ComputeEarlyWarning.State(sessionStartedAtMs = 0L),
            fullThrottleMs = fullMs,
        )
        assertFalse(ComputeEarlyWarning.spreadPrecursorActive(stats, userMax))
        assertFalse(r.precursorActive)
    }

    @Test
    fun coupledGpuSleep_followsCpu() {
        assertEquals(
            60_000L,
            ComputeEarlyWarning.gpuEarlySleepMs(
                cpuEarlySleepMs = 60_000L,
                gpuEarlySleepMs = 30_000L,
                gpuHealthy = false,
            ),
        )
    }

    @Test
    fun gpuEarlySleepMs_healthy_skipsCpuMirror() {
        assertEquals(
            1_000L,
            ComputeEarlyWarning.gpuEarlySleepMs(
                cpuEarlySleepMs = 60_000L,
                gpuEarlySleepMs = 1_000L,
                gpuHealthy = true,
            ),
        )
    }

    @Test
    fun isGpuHealthyForEarlyDecoupling_falseWhenNearMaxTemp() {
        val early = ComputeEarlyWarning.StepResult(
            state = ComputeEarlyWarning.State(),
            sleepMs = 0L,
            atFullCliff = false,
            precursorActive = false,
            outlierFullCliff = false,
        )
        assertFalse(
            ComputeEarlyWarning.isGpuHealthyForEarlyDecoupling(
                gpuCliffControlTempC = 70.0,
                maxGpuTempC = 75,
                earlyGpu = early,
                gpuCurHz = 900_000_000L,
                gpuMaxHz = 1_100_000_000L,
            ),
        )
    }

    @Test
    fun isGpuHealthyForEarlyDecoupling_trueWhenCoolAndLowClk() {
        val early = ComputeEarlyWarning.StepResult(
            state = ComputeEarlyWarning.State(),
            sleepMs = 0L,
            atFullCliff = false,
            precursorActive = false,
            outlierFullCliff = false,
        )
        assertTrue(
            ComputeEarlyWarning.isGpuHealthyForEarlyDecoupling(
                gpuCliffControlTempC = 50.0,
                maxGpuTempC = 75,
                earlyGpu = early,
                gpuCurHz = 222_000_000L,
                gpuMaxHz = 1_100_000_000L,
            ),
        )
    }

    @Test
    fun effectiveEarly_cappedToCliffWhenAutoTuneOn_precursor() {
        val step = ComputeEarlyWarning.StepResult(
            state = ComputeEarlyWarning.State(precursorSleepMs = 5_000L, sessionStartedAtMs = 1L),
            sleepMs = 5_000L,
            atFullCliff = false,
            precursorActive = true,
            outlierFullCliff = false,
        )
        val effective = ComputeEarlyWarning.effectiveEarlySleepMs(
            step = step,
            cliffSleepMs = 1_000L,
            cliffTempC = 72.0,
            userMaxC = 85,
            autoTuningEnabled = true,
            fullThrottleMs = fullMs,
        )
        assertEquals(1_000L, effective)
    }

    @Test
    fun effectiveEarly_deferredBelowUserMaxWhenAutoTuneOn() {
        val state = ComputeEarlyWarning.State(precursorSleepMs = 5_000L, sessionStartedAtMs = 1L)
        val step = ComputeEarlyWarning.StepResult(
            state = state,
            sleepMs = fullMs,
            atFullCliff = true,
            precursorActive = true,
            outlierFullCliff = true,
        )
        val effective = ComputeEarlyWarning.effectiveEarlySleepMs(
            step = step,
            cliffSleepMs = 12_000L,
            cliffTempC = 72.0,
            userMaxC = 85,
            autoTuningEnabled = true,
            fullThrottleMs = fullMs,
        )
        assertTrue(effective < fullMs)
        assertEquals(12_000L, effective)
    }

    @Test
    fun stepGpu_osCapDrop_rampsSleepAfterBaselineWindow() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 55.0, peakC = 58.0)
        val baselineHz = 1_100_000_000L
        val droppedHz = (baselineHz * 0.85).toLong()
        var state = ComputeEarlyWarning.State(
            sessionStartedAtMs = 1L,
            sessionGpuMaxHzBaseline = baselineHz,
        )
        val afterBaselineMs = MiningConfig.COMPUTE_OS_CAP_BASELINE_MS + 5_000L
        val r = ComputeEarlyWarning.stepGpu(
            stats = stats,
            top3MeanC = 56.0,
            userMaxC = 75,
            gpuMaxHz = droppedHz,
            nowMs = afterBaselineMs,
            previous = state,
            fullThrottleMs = fullMs,
        )
        assertEquals(MiningForegroundService.AUTO_TUNING_STEP_UP_MS, r.state.osCapSleepMs)
        assertTrue(r.precursorActive)
    }

    @Test
    fun stepGpu_osCapRecovery_decaysSleep() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 55.0, peakC = 58.0)
        val baselineHz = 1_100_000_000L
        var state = ComputeEarlyWarning.State(
            sessionStartedAtMs = 1L,
            sessionGpuMaxHzBaseline = baselineHz,
            osCapSleepMs = 3_000L,
        )
        val afterBaselineMs = MiningConfig.COMPUTE_OS_CAP_BASELINE_MS + 5_000L
        val r = ComputeEarlyWarning.stepGpu(
            stats = stats,
            top3MeanC = 56.0,
            userMaxC = 75,
            gpuMaxHz = baselineHz,
            nowMs = afterBaselineMs,
            previous = state,
            fullThrottleMs = fullMs,
        )
        assertEquals(0L, r.state.osCapSleepMs)
    }

    @Test
    fun glitch_singleHotPeak_doesNotAdvanceOutlierStreak() {
        val stats = ComputeThermalControl.DomainTempStats(avgC = 60.0, peakC = 101.0)
        val r = ComputeEarlyWarning.stepCpu(
            stats = stats,
            top3MeanC = 70.0,
            userMaxC = 75,
            cpuMaxKhz = null,
            nowMs = 100_000L,
            previous = ComputeEarlyWarning.State(sessionStartedAtMs = 0L),
            fullThrottleMs = fullMs,
        )
        assertEquals(0, r.state.outlierPeakStreak)
    }
}