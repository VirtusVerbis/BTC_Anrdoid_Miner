package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalCalibrationAnalyzerTest {

    @Test
    fun top3Mean_usesHottestThree() {
        val mean = ThermalCalibrationAnalyzer.top3Mean(listOf(40.0, 90.0, 50.0, 85.0, 30.0))
        assertEquals((90.0 + 85.0 + 50.0) / 3.0, mean, 0.01)
    }

    @Test
    fun recommendCaps_fromP95() {
        val (cpu, gpu, _) = ThermalCalibrationAnalyzer.recommendCaps(
            cpuP95 = 72.0,
            gpuP95 = 68.0,
            hasCpuZones = true,
            hasGpuZones = true,
            osCapCpu = null,
            osCapGpu = null,
        )
        assertEquals(67, cpu)
        assertEquals(63, gpu)
    }

    @Test
    fun detectOsCap_findsSustainedDrop() {
        val series = (0L..10L).map { sec ->
            val mhz = if (sec >= 4) 3000.0 else 4000.0
            sec * 1000 to mhz
        }
        val event = ThermalCalibrationAnalyzer.detectOsCap(
            series,
            baselineEndMs = 3000L,
        ) { 70.0 to 80.0 }
        assertNotNull(event)
        assertTrue(event!!.firstOffsetMs >= 4000L)
        assertEquals(4000.0, event.maxMhzBefore, 0.01)
    }

    @Test
    fun detectOsCap_ignoresBriefDip() {
        val series = listOf(
            0L to 4000.0,
            1000L to 4000.0,
            2000L to 3500.0,
            3000L to 4000.0,
        )
        assertNull(
            ThermalCalibrationAnalyzer.detectOsCap(series, baselineEndMs = 1500L) { 0.0 to 0.0 },
        )
    }

    @Test
    fun recommendEarlyPeak_clampsAndUsesZoneMax() {
        val peak = ThermalCalibrationAnalyzer.recommendEarlyFullThrottlePeakC(
            cpuMaxControlC = 98.0,
            recommendedMaxCpuC = 82,
            hasCpuZones = true,
        )
        assertEquals(95, peak)
    }

    @Test
    fun percentile50_and_spread_fromSeries() {
        val values = (1..100).map { it.toDouble() }
        val p50 = ThermalCalibrationAnalyzer.percentile50(values)
        val p95 = ThermalCalibrationAnalyzer.percentile95(values)
        assertEquals(50.0, p50, 0.01)
        assertEquals(95.0, p95, 0.01)
        assertEquals(45.0, p95 - p50, 0.01)
    }

    @Test
    fun recommendCaps_clampsToSliderMax() {
        val (cpu, _, _) = ThermalCalibrationAnalyzer.recommendCaps(
            cpuP95 = 100.0,
            gpuP95 = 50.0,
            hasCpuZones = true,
            hasGpuZones = false,
            osCapCpu = null,
            osCapGpu = null,
        )
        assertEquals(MiningConfig.COMPUTE_TEMP_SLIDER_MAX, cpu)
    }
}