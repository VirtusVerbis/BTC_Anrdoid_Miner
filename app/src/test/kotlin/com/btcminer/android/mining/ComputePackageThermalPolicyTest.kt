package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputePackageThermalPolicyTest {

    private val maxHz = 1_100_000_000L

    @Test
    fun stress_lowClkAndCpuContrib_rampsSleep() {
        val cur = 222_000_000L
        val r = ComputePackageThermalPolicy.step(
            gpuEnabled = true,
            cpuMiningActive = true,
            gpuHealthy = true,
            gpuCurHz = cur,
            gpuMaxHz = maxHz,
            cpuThermalContribMs = 2_000L,
            previous = ComputePackageThermalPolicy.State(),
        )
        assertEquals(MiningForegroundService.AUTO_TUNING_STEP_UP_MS, r.sleepForEngineMs)
        assertTrue(r.state.stressActive)
    }

    @Test
    fun noOp_whenGpuNotHealthy() {
        val r = ComputePackageThermalPolicy.step(
            gpuEnabled = true,
            cpuMiningActive = true,
            gpuHealthy = false,
            gpuCurHz = 222_000_000L,
            gpuMaxHz = maxHz,
            cpuThermalContribMs = 2_000L,
            previous = ComputePackageThermalPolicy.State(sleepMs = 5_000L, stressActive = true),
        )
        assertEquals(0L, r.sleepForEngineMs)
        assertFalse(r.state.stressActive)
    }

    @Test
    fun noRamp_withoutCpuThermalContrib() {
        val r = ComputePackageThermalPolicy.step(
            gpuEnabled = true,
            cpuMiningActive = true,
            gpuHealthy = true,
            gpuCurHz = 222_000_000L,
            gpuMaxHz = maxHz,
            cpuThermalContribMs = 0L,
            previous = ComputePackageThermalPolicy.State(),
        )
        assertEquals(0L, r.sleepForEngineMs)
    }

    @Test
    fun recover_aboveRecoverRatio_decays() {
        val cur = (maxHz * 0.6).toLong()
        val prev = ComputePackageThermalPolicy.State(
            sleepMs = 3_000L,
            stressActive = true,
        )
        val r = ComputePackageThermalPolicy.step(
            gpuEnabled = true,
            cpuMiningActive = true,
            gpuHealthy = true,
            gpuCurHz = cur,
            gpuMaxHz = maxHz,
            cpuThermalContribMs = 1_000L,
            previous = prev,
        )
        assertEquals(0L, r.sleepForEngineMs)
        assertFalse(r.state.stressActive)
    }
}