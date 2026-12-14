package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingAnalyzerTest {

    @Test
    fun isMeaningfullyBetter_fivePercent() {
        assertFalse(PerformanceProfilingAnalyzer.isMeaningfullyBetter(104.0, 100.0))
        assertTrue(PerformanceProfilingAnalyzer.isMeaningfullyBetter(105.0, 100.0))
        assertTrue(PerformanceProfilingAnalyzer.isMeaningfullyBetter(10.0, 0.0))
    }

    @Test
    fun buildTrialResult_validRequiresFullMeasureAndNoCliff() {
        val measureMs = PerformanceProfilingConstants.MEASURE_MS
        val agg = PerformanceProfilingAnalyzer.MeasureAggregate(
            measureMs = measureMs,
            cpuSustainedHs = 1000.0,
            gpuSustainedHs = 0.0,
            cpuPeakHs = 1100.0,
            gpuPeakHs = 0.0,
        )
        val ok = PerformanceProfilingAnalyzer.buildTrialResult(
            trialId = "t",
            phase = PerformanceProfilingPhase.CPU,
            aggregate = agg,
            measureMs = measureMs,
            cliffDuringMeasure = false,
            connectionStable = true,
            hashOutputObserved = true,
        )
        assertTrue(ok.valid)
        val hot = PerformanceProfilingAnalyzer.buildTrialResult(
            trialId = "t2",
            phase = PerformanceProfilingPhase.CPU,
            aggregate = agg,
            measureMs = measureMs,
            cliffDuringMeasure = true,
            connectionStable = true,
            hashOutputObserved = true,
        )
        assertFalse(hot.valid)
        assertTrue(hot.fastButInvalid)
    }

    @Test
    fun buildTrialResult_zeroHash_invalidNoHashOutput() {
        val measureMs = PerformanceProfilingConstants.MEASURE_MS
        val agg = PerformanceProfilingAnalyzer.MeasureAggregate(
            measureMs = measureMs,
            cpuSustainedHs = 0.0,
            gpuSustainedHs = 0.0,
            cpuPeakHs = 0.0,
            gpuPeakHs = 0.0,
        )
        val result = PerformanceProfilingAnalyzer.buildTrialResult(
            trialId = "z",
            phase = PerformanceProfilingPhase.CPU,
            aggregate = agg,
            measureMs = measureMs,
            cliffDuringMeasure = false,
            connectionStable = true,
            hashOutputObserved = false,
        )
        assertFalse(result.valid)
        assertEquals("no_hash_output", result.invalidReason)
    }
}