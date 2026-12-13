package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalCalibrationApplyTest {

    @Test
    fun resolveGpuMaxAfterApply_neverLowers() {
        assertEquals(75, ThermalCalibrationApply.resolveGpuMaxAfterApply(75, 62))
        assertEquals(80, ThermalCalibrationApply.resolveGpuMaxAfterApply(75, 80))
    }
}