package com.btcminer.android.mining

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingEnvelopeTest {

    @Test
    fun stepStableTicks_resetsWhenOutOfRange() {
        assertEquals(0, PerformanceProfilingEnvelope.stepStableTicks(10, false))
        assertEquals(11, PerformanceProfilingEnvelope.stepStableTicks(10, true))
    }

    @Test
    fun canAutoResume_requiresThreshold() {
        assertFalse(PerformanceProfilingEnvelope.canAutoResume(10))
        assertTrue(PerformanceProfilingEnvelope.canAutoResume(PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS))
    }

    @Test
    fun inOperatingRange_ignoresHotCpuWhileIdleDuringCpuTrial_whenNotPreStartGate() {
        val envelope = PerformanceProfilingFrozenEnvelope(
            maxBatteryTempC = 38,
            maxCpuTempC = 75,
            maxGpuTempC = 75,
        )
        val hotSnap = DeviceTelemetryReader.Snapshot(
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
        val trial = PerformanceProfilingTrial(
            id = "cpu-0",
            phase = PerformanceProfilingPhase.CPU,
            kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
            label = "4 cores",
            maxWorkerThreads = 4,
        )
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        val cooldownInput = PerformanceProfilingEnvelope.tickInput(
            trial = trial,
            status = idle,
            batteryTempC = 27.0,
            batteryKnown = true,
            snapshot = hotSnap,
            forUpcomingEngineStart = false,
        )
        assertTrue(PerformanceProfilingEnvelope.inOperatingRange(envelope, cooldownInput))

        val preStartInput = PerformanceProfilingEnvelope.tickInput(
            trial = trial,
            status = idle,
            batteryTempC = 27.0,
            batteryKnown = true,
            snapshot = hotSnap,
            forUpcomingEngineStart = true,
        )
        assertFalse(PerformanceProfilingEnvelope.inOperatingRange(envelope, preStartInput))
    }

    @Test
    fun preStartGate_blocksStableWhileCpuStillHotForUpcomingTrial() {
        val envelope = PerformanceProfilingFrozenEnvelope(38, 75, 75)
        val hotSnap = DeviceTelemetryReader.Snapshot(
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
        val trial = PerformanceProfilingTrial(
            id = "cpu-8",
            phase = PerformanceProfilingPhase.CPU,
            kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
            label = "8 cores",
            maxWorkerThreads = 8,
        )
        val idle = MiningStatus(state = MiningStatus.State.Idle)
        val preStart = PerformanceProfilingEnvelope.tickInput(
            trial, idle, 28.0, true, hotSnap, forUpcomingEngineStart = true,
        )
        assertFalse(PerformanceProfilingEnvelope.inOperatingRange(envelope, preStart))
        assertEquals(0, PerformanceProfilingEnvelope.stepStableTicks(5, false))
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}