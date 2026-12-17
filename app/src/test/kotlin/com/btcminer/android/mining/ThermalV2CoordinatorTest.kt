package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalV2CoordinatorTest {

    private val now = 60_000L
    private val chunkCapMs = 10_000L

    private fun baseInput(
        batteryTempC: Double = 30.0,
        maxBatteryTempC: Int = 38,
        dualMining: Boolean = true,
    ) = ThermalV2Coordinator.Input(
        nowMs = now,
        batteryTempC = batteryTempC,
        batteryKnown = true,
        maxBatteryTempC = maxBatteryTempC,
        chunkCapMs = chunkCapMs,
        cpuControlTempC = 70.0,
        gpuControlTempC = 65.0,
        cpuSetpointC = 88.0,
        gpuSetpointC = 70.0,
        cpuMaxKhz = 2_000_000L,
        gpuCurHz = 800_000_000L,
        gpuMaxHz = 900_000_000L,
        dualMining = dualMining,
    )

    @Test
    fun batteryDominant_raisesBothActuatorsWhenDualMining() {
        var state = ThermalV2Coordinator.State()
        val base = baseInput(batteryTempC = 39.0, maxBatteryTempC = 38)
        lateinit var last: ThermalV2Coordinator.Result
        repeat(25) { i ->
            last = ThermalV2Coordinator.step(state, base.copy(nowMs = now + i * 1000L))
            state = last.state
        }
        assertEquals(ThermalV2Coordinator.Binding.BATT, last.domCpu)
        assertEquals(ThermalV2Coordinator.Binding.BATT, last.domGpu)
        assertTrue(last.uCpuMs > 0L)
        assertTrue(last.uGpuMs > 0L)
        assertTrue(last.laneTargets.batt > 0L)
        assertTrue(last.guardrailsActive)
    }

    @Test
    fun hotBatteryWithGpuClockStress_battStillDominatesBothDomains() {
        val tickMs = MiningConfig.COMPUTE_OS_CAP_BASELINE_MS + 5_000L
        val state = ThermalV2Coordinator.State(
            sessionStartedAtMs = 1_000L,
            sessionGpuMaxHzBaseline = 1_000_000_000L,
            sessionCpuMaxKhzBaseline = 2_000_000L,
        )
        val input = baseInput(batteryTempC = 39.0, maxBatteryTempC = 38).copy(
            nowMs = tickMs,
            cpuControlTempC = 60.0,
            gpuControlTempC = 60.0,
            gpuCurHz = 400_000_000L,
            gpuMaxHz = 1_000_000_000L,
        )
        lateinit var last: ThermalV2Coordinator.Result
        var s = state
        repeat(30) { i ->
            last = ThermalV2Coordinator.step(s, input.copy(nowMs = tickMs + i * 1000L))
            s = last.state
        }
        assertTrue(last.laneTargets.gpuClk > 0L)
        assertTrue(last.laneTargets.batt >= last.laneTargets.gpuClk)
        assertEquals(ThermalV2Coordinator.Binding.BATT, last.domCpu)
        assertEquals(ThermalV2Coordinator.Binding.BATT, last.domGpu)
        assertTrue(last.uCpuMs >= last.laneTargets.batt)
        assertTrue(last.uGpuMs >= last.laneTargets.batt)
    }

    @Test
    fun rateLimit_doesNotJumpMoreThan500msPerTick() {
        val hot = baseInput(batteryTempC = 50.0, maxBatteryTempC = 38, dualMining = false).copy(
            cpuControlTempC = null,
            gpuControlTempC = null,
            cpuSetpointC = null,
            gpuSetpointC = null,
            cpuMaxKhz = null,
            gpuCurHz = null,
            gpuMaxHz = null,
        )
        val first = ThermalV2Coordinator.step(ThermalV2Coordinator.State(), hot)
        val delta = first.uCpuMs - 0L
        assertTrue(delta <= 500L)
        assertTrue(first.uCpuMs <= chunkCapMs)
    }

    @Test
    fun gpuClockStress_doesNotApplyGpuSleepWhenBatteryCool() {
        val tickMs = MiningConfig.COMPUTE_OS_CAP_BASELINE_MS + 5_000L
        val state = ThermalV2Coordinator.State(
            sessionStartedAtMs = 1_000L,
            sessionGpuMaxHzBaseline = 1_000_000_000L,
            sessionCpuMaxKhzBaseline = 2_000_000L,
        )
        val input = baseInput(batteryTempC = 30.0).copy(
            nowMs = tickMs,
            gpuCurHz = 400_000_000L,
            gpuMaxHz = 1_000_000_000L,
        )
        val r = ThermalV2Coordinator.step(state, input)
        assertFalse(r.guardrailsActive)
        assertEquals(0L, r.uGpuMs)
        assertEquals(ThermalV2Coordinator.Binding.NONE, r.domGpu)
        assertTrue(r.laneTargets.gpuClk > 0L)
        assertEquals("HUNT", r.mode)
    }

    @Test
    fun coldBattery_huntMode_zeroApply() {
        val r = ThermalV2Coordinator.step(ThermalV2Coordinator.State(), baseInput(batteryTempC = 32.0))
        assertEquals(0L, r.uCpuMs)
        assertEquals(0L, r.uGpuMs)
        assertEquals("HUNT", r.mode)
    }
}