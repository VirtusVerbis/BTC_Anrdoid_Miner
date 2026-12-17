package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalEarlyDiagnosticsTest {

    @Test
    fun formatLogLine_includesPrecisionRawEarlyBlockWhenRawAtLeast2s() {
        val step = ComputeEarlyWarning.StepResult(
            state = ComputeEarlyWarning.State(precursorSleepMs = 1500L, osCapSleepMs = 500L),
            sleepMs = 2500L,
            atFullCliff = false,
            precursorActive = true,
            outlierFullCliff = false,
        )
        val snap = ThermalEarlyDiagnostics.snapshotFromStep(
            domain = "CPU",
            step = step,
            effectiveSleepMs = 2000L,
            cliffTempC = 82.0,
            top3MeanC = 80.0,
            cliffSleepMs = 500L,
        )
        val line = ThermalEarlyDiagnostics.formatLogLine(snap)
        assertTrue(line.contains("domain=CPU"))
        assertTrue(line.contains("raw=2500"))
        assertTrue(line.contains("eff=2000"))
        assertTrue(line.contains("precisionRawEarlyBlock=1"))
    }

    @Test
    fun signature_changesWhenEffectiveSleepChanges() {
        val step = ComputeEarlyWarning.StepResult(
            state = ComputeEarlyWarning.State(),
            sleepMs = 0L,
            atFullCliff = false,
            precursorActive = false,
            outlierFullCliff = false,
        )
        val a = ThermalEarlyDiagnostics.snapshotFromStep("GPU", step, 0L, 70.0, 68.0, 0L)
        val b = a.copy(effectiveSleepMs = 1000L)
        assertTrue(ThermalEarlyDiagnostics.signature(a) != ThermalEarlyDiagnostics.signature(b))
    }

    @Test
    fun rawEarlyBlockThreshold_matchesMiningConfig() {
        assertEquals(2000L, MiningConfig.PRECISION_EARLY_SLEEP_OUTER_BLOCK_MS)
    }
}