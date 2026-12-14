package com.btcminer.android.mining

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PerformanceProfilingOrchestratorThermalRetryTest {

    private val hotSnap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(92.0),
        cpuTempsC = listOf(95.0),
        gpussTempsC = emptyList(),
        gpuTempsC = emptyList(),
        skinC = null,
        batterySysfsC = null,
        cpuCurKhz = null,
        cpuMaxKhz = null,
        gpuCurHz = null,
        gpuMaxHz = null,
    )

    private fun cpuTrial(id: String) = PerformanceProfilingTrial(
        id = id,
        phase = PerformanceProfilingPhase.CPU,
        kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
        label = id,
        maxWorkerThreads = 8,
    )

    @Test
    fun thirdThermalAbort_skipsTrialAndAdvancesCpuIndex() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val t0 = cpuTrial("cpu-0")
        val t1 = cpuTrial("cpu-1")
        val state = PerformanceProfilingRunState(
            bundleId = "profile_unit_retry",
            focus = PerformanceProfilingFocus.CPU,
            status = PerformanceProfilingRunStatus.WARMUP,
            startedAtMs = System.currentTimeMillis(),
            frozenConfigJson = "{}",
            envelope = PerformanceProfilingFrozenEnvelope(38, 92, 75),
            planCpuTrials = listOf(t0, t1),
            gpuModes = emptyList(),
            gpuLocalSizeMin = 32,
            gpuLocalSizeMax = 128,
            estimatedGpuSteps = 0,
            cpuTrialIndex = 0,
            gpuModeIndex = 0,
            gpuModeStates = emptyList(),
            pendingGpuTrials = emptyList(),
            currentTrial = t0,
            warmupStartedAtMs = System.currentTimeMillis() - 1_000L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 0,
            thermalAbortCountForCurrentTrial = 2,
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
        PerformanceProfilingFileStore(context).saveState(state)
        val orchestrator = PerformanceProfilingOrchestrator(context)
        orchestrator.resumeRun(state.bundleId)
        val mining = MiningStatus(
            state = MiningStatus.State.Mining,
            hashrateHs = 1_000_000.0,
            gpuHashrateHs = 0.0,
        )
        orchestrator.onThrottleTick(
            status = mining,
            batteryTempC = 28.0,
            batteryKnown = true,
            snapshot = hotSnap,
            connectionLost = false,
            engineIdleForStableCount = false,
        )
        val after = orchestrator.activeState()
        assertNotEquals(null, after)
        assertEquals(1, after!!.cpuTrialIndex)
        assertEquals(1, after.completedCpuSteps)
        assertTrue(after.results.any { it.invalidReason == "thermal_retry_exhausted" })
        assertEquals(t1.id, after.currentTrial?.id)
        assertEquals(0, after.thermalAbortCountForCurrentTrial)
    }
}