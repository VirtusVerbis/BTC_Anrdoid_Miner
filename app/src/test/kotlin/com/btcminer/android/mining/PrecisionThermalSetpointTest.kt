package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrecisionThermalSetpointTest {

    @Test
    fun resolve_usesDefaultsWithoutCalibration() {
        val r = PrecisionThermalSetpoint.resolve(
            ComputeThermalControl.Domain.CPU,
            userMaxC = 80,
            summary = null,
        )
        assertEquals(MiningConfig.PRECISION_DELTA_CPU_DEFAULT_C, r.deltaC, 0.001)
        assertEquals(80.0 - MiningConfig.PRECISION_DELTA_CPU_DEFAULT_C, r.setpointC, 0.001)
        assertEquals(null, r.calibrationBundleId)
    }

    @Test
    fun resolve_usesSpreadFromCalibration() {
        val summary = ThermalCalibrationSummary(
            bundleId = "test_bundle",
            deviceManufacturer = "",
            deviceModel = "",
            deviceProduct = "",
            durationMs = 180_000L,
            tickCount = 100,
            shadowStopTicks = 0,
            shadowThrottleTicks = 0,
            recommendedMaxCpuTempC = 75,
            recommendedMaxGpuTempC = 75,
            recommendationNote = "",
            zoneStats = emptyList(),
            cpuP95ControlC = 78.0,
            cpuP50ControlC = 72.0,
            cpuSpreadControlC = 6.0,
            cpuMaxControlC = 80.0,
            gpuP95ControlC = Double.NaN,
            gpuMaxControlC = Double.NaN,
            osCapCpu = null,
            osCapGpu = null,
            jsonlFileName = "",
        )
        val r = PrecisionThermalSetpoint.resolve(ComputeThermalControl.Domain.CPU, 82, summary)
        assertTrue(r.deltaC >= MiningConfig.PRECISION_DELTA_MIN_C)
        assertTrue(r.deltaC <= MiningConfig.PRECISION_DELTA_MAX_CPU_C)
        assertEquals("test_bundle", r.calibrationBundleId)
    }
}