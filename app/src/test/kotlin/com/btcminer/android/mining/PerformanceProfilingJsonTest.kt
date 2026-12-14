package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PerformanceProfilingJsonTest {

    @Test
    fun referenceBaseline_roundTrip() {
        val ref = PerformanceProfilingReferenceBaseline(
            cpu = PerformanceProfilingDomainBaseline(
                sustainedHs = 1200.0,
                windowSec = 60,
                configFingerprint = "a|b",
                source = PerformanceProfilingBaselineSource.PROFILER_TRIAL,
                updatedAtMs = 1L,
            ),
            gpu = null,
        )
        val parsed = PerformanceProfilingJson.parseReferenceBaseline(
            PerformanceProfilingJson.referenceBaselineToJson(ref),
        )
        assertEquals(1200.0, parsed.cpu!!.sustainedHs, 0.001)
    }

    @Test
    fun runState_roundTrip() {
        val trial = PerformanceProfilingTrial(
            id = "t1",
            phase = PerformanceProfilingPhase.CPU,
            kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
            label = "test",
            maxWorkerThreads = 2,
            cpuSha256Flavor = CpuSha256Flavor.SCALAR,
        )
        val state = PerformanceProfilingRunState(
            bundleId = "profile_test",
            focus = PerformanceProfilingFocus.CPU,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            startedAtMs = 100L,
            frozenConfigJson = "{}",
            envelope = PerformanceProfilingFrozenEnvelope(30, 75, 75),
            planCpuTrials = listOf(trial),
            gpuModes = emptyList(),
            gpuLocalSizeMin = 32,
            gpuLocalSizeMax = 128,
            estimatedGpuSteps = 0,
            cpuTrialIndex = 0,
            gpuModeIndex = 0,
            gpuModeStates = emptyList(),
            pendingGpuTrials = emptyList(),
            currentTrial = trial,
            warmupStartedAtMs = 0L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 0,
            referenceCpuHs = 0.0,
            referenceGpuHs = 0.0,
            runBestCpuHs = 0.0,
            runBestGpuHs = 0.0,
            bestValidCpuResult = null,
            bestValidGpuResult = null,
            bestValidCpuTrial = null,
            bestValidGpuTrial = null,
            fastInvalidCpu = emptyList(),
            fastInvalidGpu = emptyList(),
            completedCpuSteps = 0,
            completedGpuSteps = 0,
            results = emptyList(),
            discarded = false,
        )
        val parsed = PerformanceProfilingRunStateCodec.fromJson(PerformanceProfilingRunStateCodec.toJson(state))
        assertNotNull(parsed)
        assertEquals("profile_test", parsed!!.bundleId)
        assertEquals(1, parsed.planCpuTrials.size)
        assertEquals(GpuSha256Mode.GPU_FULL, GpuSha256Mode.GPU_FULL)
    }
}