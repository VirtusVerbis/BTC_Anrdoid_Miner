package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalV2ShadowCoordinatorTest {

    private val now = 60_000L

    @Test
    fun batteryBinding_raisesBothActuatorsWhenDualMining() {
        var state = ThermalV2ShadowCoordinator.State()
        val base = ThermalV2ShadowCoordinator.Input(
            nowMs = now,
            batteryTempC = 39.0,
            maxBatteryTempC = 38,
            cpuControlTempC = 70.0,
            gpuControlTempC = 65.0,
            cpuSetpointC = 88.0,
            gpuSetpointC = 70.0,
            cpuMaxKhz = 2_000_000L,
            gpuCurHz = 800_000_000L,
            gpuMaxHz = 900_000_000L,
            dualMining = true,
        )
        lateinit var last: ThermalV2ShadowCoordinator.Result
        repeat(25) { i ->
            last = ThermalV2ShadowCoordinator.step(state, base.copy(nowMs = now + i * 1000L))
            state = last.state
        }
        assertEquals(ThermalV2ShadowCoordinator.Binding.BATT, last.binding)
        assertTrue(last.uCpuMs > 0L)
        assertTrue(last.uGpuMs > 0L)
    }

    @Test
    fun rateLimit_doesNotJumpMoreThan500msPerTick() {
        val hot = ThermalV2ShadowCoordinator.Input(
            nowMs = now,
            batteryTempC = 50.0,
            maxBatteryTempC = 38,
            cpuControlTempC = null,
            gpuControlTempC = null,
            cpuSetpointC = null,
            gpuSetpointC = null,
            cpuMaxKhz = null,
            gpuCurHz = null,
            gpuMaxHz = null,
            dualMining = false,
        )
        val first = ThermalV2ShadowCoordinator.step(ThermalV2ShadowCoordinator.State(), hot)
        val delta = first.uCpuMs - 0L
        assertTrue(delta <= 500L)
        assertTrue(first.uCpuMs <= MiningConfig.THROTTLE_ENGINE_CHUNK_CAP_MS.toLong())
    }

    @Test
    fun gpuClockStress_prefersGpuClkBinding() {
        val tickMs = MiningConfig.COMPUTE_OS_CAP_BASELINE_MS + 5_000L
        val state = ThermalV2ShadowCoordinator.State(
            sessionStartedAtMs = 1_000L,
            sessionGpuMaxHzBaseline = 1_000_000_000L,
            sessionCpuMaxKhzBaseline = 2_000_000L,
        )
        val input = ThermalV2ShadowCoordinator.Input(
            nowMs = tickMs,
            batteryTempC = 30.0,
            maxBatteryTempC = 38,
            cpuControlTempC = 60.0,
            gpuControlTempC = 60.0,
            cpuSetpointC = 90.0,
            gpuSetpointC = 72.0,
            cpuMaxKhz = 2_000_000L,
            gpuCurHz = 400_000_000L,
            gpuMaxHz = 1_000_000_000L,
            dualMining = true,
        )
        val r = ThermalV2ShadowCoordinator.step(state, input)
        assertEquals(ThermalV2ShadowCoordinator.Binding.GPU_CLK, r.binding)
        assertTrue(r.uGpuMs > 0L)
    }
}