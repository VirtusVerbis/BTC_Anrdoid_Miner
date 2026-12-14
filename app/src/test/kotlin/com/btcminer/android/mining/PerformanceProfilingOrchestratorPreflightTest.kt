package com.btcminer.android.mining

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PerformanceProfilingOrchestratorPreflightTest {

    private val coolSnap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(35.0),
        cpuTempsC = listOf(40.0),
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
    fun preflight_persistsSixtiethStableTickWithoutMiningState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val orchestrator = PerformanceProfilingOrchestrator(context)
        val trial = PerformanceProfilingTrial(
            id = "cpu-0",
            phase = PerformanceProfilingPhase.CPU,
            kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
            label = "4 cores",
            maxWorkerThreads = 4,
        )
        val state = PerformanceProfilingRunState(
            bundleId = "profile_unit_preflight",
            focus = PerformanceProfilingFocus.CPU,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            startedAtMs = System.currentTimeMillis(),
            frozenConfigJson = "{}",
            envelope = PerformanceProfilingFrozenEnvelope(38, 75, 75),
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
            stableInRangeTicks = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS - 1,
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
        PerformanceProfilingFileStore(context).also { store ->
            store.saveState(state)
        }
        orchestrator.resumeRun(state.bundleId)
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        orchestrator.onThrottleTick(
            status = idle,
            batteryTempC = 27.0,
            batteryKnown = true,
            snapshot = coolSnap,
            connectionLost = false,
            engineIdleForStableCount = true,
        )
        val after = orchestrator.activeState()
        assertNotNull(after)
        assertEquals(PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS, after!!.stableInRangeTicks)
        assertEquals(PerformanceProfilingRunStatus.PREFLIGHT, after.status)
    }
}