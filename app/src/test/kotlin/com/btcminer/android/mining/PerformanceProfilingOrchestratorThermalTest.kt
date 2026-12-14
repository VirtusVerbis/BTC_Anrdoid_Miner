package com.btcminer.android.mining

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PerformanceProfilingOrchestratorThermalTest {

    private val hotSnap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(88.0),
        cpuTempsC = listOf(90.0),
        gpussTempsC = emptyList(),
        gpuTempsC = emptyList(),
        skinC = null,
        batterySysfsC = null,
        cpuCurKhz = null,
        cpuMaxKhz = null,
        gpuCurHz = null,
        gpuMaxHz = null,
    )

    private val cpuTrial = PerformanceProfilingTrial(
        id = "cpu-8",
        phase = PerformanceProfilingPhase.CPU,
        kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
        label = "8 cores",
        maxWorkerThreads = 8,
    )

    @Test
    fun idleCooldown_doesNotAdvanceStableTicksWhileCpuStillHot() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val orchestrator = PerformanceProfilingOrchestrator(context)
        val state = PerformanceProfilingRunState(
            bundleId = "profile_unit_thermal",
            focus = PerformanceProfilingFocus.CPU,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            startedAtMs = System.currentTimeMillis(),
            frozenConfigJson = "{}",
            envelope = PerformanceProfilingFrozenEnvelope(38, 75, 75),
            planCpuTrials = listOf(cpuTrial),
            gpuModes = emptyList(),
            gpuLocalSizeMin = 32,
            gpuLocalSizeMax = 128,
            estimatedGpuSteps = 0,
            cpuTrialIndex = 0,
            gpuModeIndex = 0,
            gpuModeStates = emptyList(),
            pendingGpuTrials = emptyList(),
            currentTrial = cpuTrial,
            warmupStartedAtMs = 0L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 5,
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
        orchestrator.resumeRun(state.bundleId)
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        repeat(3) {
            orchestrator.onThrottleTick(
                status = idle,
                batteryTempC = 28.0,
                batteryKnown = true,
                snapshot = hotSnap,
                connectionLost = false,
                engineIdleForStableCount = true,
            )
        }
        assertEquals(0, orchestrator.activeState()?.stableInRangeTicks)
        assertEquals(PerformanceProfilingRunStatus.THERMAL_PAUSED, orchestrator.activeState()?.status)
        repeat(5) {
            orchestrator.onThrottleTick(
                status = idle,
                batteryTempC = 28.0,
                batteryKnown = true,
                snapshot = hotSnap,
                connectionLost = false,
                engineIdleForStableCount = true,
            )
        }
        assertEquals(0, orchestrator.activeState()?.stableInRangeTicks)
    }
}