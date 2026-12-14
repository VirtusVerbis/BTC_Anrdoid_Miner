package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingLiveTelemetryTest {

    private val trial = PerformanceProfilingTrial(
        id = "t0",
        phase = PerformanceProfilingPhase.CPU,
        kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
        label = "4 cores",
        maxWorkerThreads = 4,
        cpuSha256Flavor = CpuSha256Flavor.SCALAR,
    )

    private val snap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(44.0, 58.0),
        cpuTempsC = listOf(38.8, 76.8),
        gpussTempsC = listOf(33.4),
        gpuTempsC = emptyList(),
        skinC = 31.8,
        batterySysfsC = 30.5,
        cpuCurKhz = 3_802_000L,
        cpuMaxKhz = 3_802_000L,
        gpuCurHz = 222_000_000L,
        gpuMaxHz = 1_100_000_000L,
    )

    @Test
    fun warmupBlock_matchesLogStyleLines() {
        val state = PerformanceProfilingRunState(
            bundleId = "b",
            focus = PerformanceProfilingFocus.CPU,
            status = PerformanceProfilingRunStatus.WARMUP,
            startedAtMs = 0L,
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
            warmupStartedAtMs = 2_000L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 60,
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
        val mining = MiningStatus(
            state = MiningStatus.State.Mining,
            hashrateHs = 1234.0,
            gpuHashrateHs = 0.0,
        )
        val block = PerformanceProfilingLiveTelemetry.formatWarmupBlock(
            state,
            mining,
            snap,
            nowMs = 4_500L,
        )
        val lines = block.lines()
        assertEquals("warmup 2s/5s", lines[0])
        assertTrue(lines[1].startsWith("Stats: CPU "))
        assertTrue(lines[1].contains("GPU "))
        assertTrue(lines[2].startsWith("Telemetry: cpuss="))
    }
}