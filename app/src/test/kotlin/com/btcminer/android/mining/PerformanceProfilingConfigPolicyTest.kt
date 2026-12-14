package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingConfigPolicyTest {

    private fun baseConfig() = MiningConfig(
        stratumUrl = "pool.example.com",
        stratumPort = 3333,
        stratumUser = "user",
        stratumPass = "x",
        maxWorkerThreads = 0,
        gpuEnabled = false,
    )

    @Test
    fun cpuTrial_enablesAtLeastOneCore_whenUserCoresZero() {
        val trial = PerformanceProfilingTrial(
            id = "t1",
            phase = PerformanceProfilingPhase.CPU,
            kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
            label = "test",
            maxWorkerThreads = 2,
            cpuSha256Flavor = CpuSha256Flavor.SCALAR,
        )
        val effective = PerformanceProfilingConfigPolicy.engineConfigForTrial(baseConfig(), trial)
        assertEquals(2, effective.maxWorkerThreads)
        assertFalse(effective.gpuEnabled)
        assertTrue(effective.hasActiveHashingConfig())
    }

    @Test
    fun gpuTrial_enablesGpu_whenUserDisabled() {
        val trial = PerformanceProfilingTrial(
            id = "g1",
            phase = PerformanceProfilingPhase.GPU,
            kind = PerformanceProfilingTrialKind.GPU_LOCAL_SIZE_PROBE,
            label = "test",
            gpuSha256Mode = GpuSha256Mode.GPU_FULL,
            gpuLocalSizeX = 64,
        )
        val effective = PerformanceProfilingConfigPolicy.engineConfigForTrial(baseConfig(), trial)
        assertTrue(effective.gpuEnabled)
        assertEquals(0, effective.maxWorkerThreads)
        assertTrue(effective.hasActiveHashingConfig())
    }

    @Test
    fun focusNeedsVulkan() {
        assertTrue(PerformanceProfilingConfigPolicy.focusIsRunnable(PerformanceProfilingFocus.CPU, false))
        assertFalse(PerformanceProfilingConfigPolicy.focusIsRunnable(PerformanceProfilingFocus.GPU, false))
        assertTrue(PerformanceProfilingConfigPolicy.focusIsRunnable(PerformanceProfilingFocus.GPU, true))
        assertFalse(PerformanceProfilingConfigPolicy.focusIsRunnable(PerformanceProfilingFocus.BOTH, false))
    }
}