package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingCooldownTest {

    private val envelope = PerformanceProfilingFrozenEnvelope(maxBatteryTempC = 38, maxCpuTempC = 75, maxGpuTempC = 75)

    private val coolBattery = 27.0
    private val hotSnap = DeviceTelemetryReader.Snapshot(
        access = DeviceTelemetryReader.SysfsAccess.OK,
        cpussTempsC = listOf(70.0, 76.0),
        cpuTempsC = listOf(74.0),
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
        id = "cpu-0",
        phase = PerformanceProfilingPhase.CPU,
        kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
        label = "4 cores",
        maxWorkerThreads = 4,
    )

    @Test
    fun thermalPaused_hotCpu_listsCpuCooling_notStableCount() {
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        val waits = PerformanceProfilingCooldown.evaluate(
            envelope = envelope,
            runStatus = PerformanceProfilingRunStatus.THERMAL_PAUSED,
            trial = cpuTrial,
            stableTicks = 12,
            status = idle,
            batteryTempC = coolBattery,
            batteryKnown = true,
            snapshot = hotSnap,
            connectionLost = false,
            engineRunning = false,
            engineIdleForStableCount = true,
        )
        val codes = waits.map { it.code }.toSet()
        assertTrue(codes.contains(PerformanceProfilingWaitItem.CODE_CPU))
        assertFalse(codes.contains(PerformanceProfilingWaitItem.CODE_STABLE))
    }

    @Test
    fun thermalPaused_coolCpu_listsStableWhileCounting() {
        val coolSnap = DeviceTelemetryReader.Snapshot(
            access = DeviceTelemetryReader.SysfsAccess.OK,
            cpussTempsC = listOf(40.0),
            cpuTempsC = listOf(42.0),
            gpussTempsC = emptyList(),
            gpuTempsC = emptyList(),
            skinC = null,
            batterySysfsC = null,
            cpuCurKhz = null,
            cpuMaxKhz = null,
            gpuCurHz = null,
            gpuMaxHz = null,
        )
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        val waits = PerformanceProfilingCooldown.evaluate(
            envelope = envelope,
            runStatus = PerformanceProfilingRunStatus.THERMAL_PAUSED,
            trial = cpuTrial,
            stableTicks = 12,
            status = idle,
            batteryTempC = coolBattery,
            batteryKnown = true,
            snapshot = coolSnap,
            connectionLost = false,
            engineRunning = false,
            engineIdleForStableCount = true,
        )
        assertTrue(waits.any { it.code == PerformanceProfilingWaitItem.CODE_STABLE })
    }

    @Test
    fun thermalPaused_hotBattery_listsBatteryOnly() {
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        val waits = PerformanceProfilingCooldown.evaluate(
            envelope = envelope,
            runStatus = PerformanceProfilingRunStatus.THERMAL_PAUSED,
            trial = cpuTrial,
            stableTicks = 0,
            status = idle,
            batteryTempC = 40.0,
            batteryKnown = true,
            snapshot = hotSnap,
            connectionLost = false,
            engineRunning = false,
            engineIdleForStableCount = true,
        )
        val codes = waits.map { it.code }
        assertTrue(codes.contains(PerformanceProfilingWaitItem.CODE_BATTERY_MAX))
        assertFalse(codes.contains(PerformanceProfilingWaitItem.CODE_STABLE))
    }

    @Test
    fun evaluate_listsEngineStoppingWhenNotIdle() {
        val idle = MiningStatus(state = MiningStatus.State.Mining, hashrateHs = 1.0)
        val waits = PerformanceProfilingCooldown.evaluate(
            envelope = envelope,
            runStatus = PerformanceProfilingRunStatus.PREFLIGHT,
            trial = cpuTrial,
            stableTicks = 0,
            status = idle,
            batteryTempC = coolBattery,
            batteryKnown = true,
            snapshot = hotSnap,
            connectionLost = false,
            engineRunning = true,
            engineIdleForStableCount = false,
        )
        assertTrue(waits.any { it.code == PerformanceProfilingWaitItem.CODE_ENGINE_STOPPING })
    }

    @Test
    fun formatLogLine_includesAllPending() {
        val line = PerformanceProfilingCooldown.formatLogLine(
            listOf(
                PerformanceProfilingWaitItem(
                    code = PerformanceProfilingWaitItem.CODE_STABLE,
                    stableTicks = 12,
                    stableTicksNeed = 60,
                ),
                PerformanceProfilingWaitItem(
                    code = PerformanceProfilingWaitItem.CODE_CPU,
                    domainAvgC = 74.0,
                    domainLimitC = 67.5,
                ),
            ),
        )
        assertTrue(line.contains("stable 12/60"))
        assertTrue(line.contains("cpu 74>=68"))
    }

    @Test
    fun formatCompactTicker_matchesLogPayloadWithoutPrefix() {
        val compact = PerformanceProfilingCooldown.formatCompactTicker(
            listOf(
                PerformanceProfilingWaitItem(
                    code = PerformanceProfilingWaitItem.CODE_STABLE,
                    stableTicks = 59,
                    stableTicksNeed = 60,
                ),
            ),
        )
        assertEquals("stable 59/60", compact)
    }
}