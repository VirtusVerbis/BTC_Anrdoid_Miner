package com.btcminer.android.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiningConfigUnifiedThermalV2Test {

    @Test
    fun validate_failsWhenDualMiningWithoutBothAutoTunes() {
        val c = MiningConfig(
            unifiedThermalControlV2 = true,
            maxWorkerThreads = 4,
            gpuEnabled = true,
            autoTuningByCpuTemp = true,
            autoTuningByGpuTemp = false,
        )
        assertFalse(c.validateUnifiedThermalV2ForSave())
    }

    @Test
    fun validate_passesWhenDualMiningWithBothAutoTunes() {
        val c = MiningConfig(
            unifiedThermalControlV2 = true,
            maxWorkerThreads = 4,
            gpuEnabled = true,
            autoTuningByCpuTemp = true,
            autoTuningByGpuTemp = true,
        )
        assertTrue(c.validateUnifiedThermalV2ForSave())
    }

    @Test
    fun validate_ignoredWhenMasterOff() {
        val c = MiningConfig(
            unifiedThermalControlV2 = false,
            maxWorkerThreads = 4,
            gpuEnabled = true,
            autoTuningByCpuTemp = false,
            autoTuningByGpuTemp = false,
        )
        assertTrue(c.validateUnifiedThermalV2ForSave())
    }

    @Test
    fun validate_cpuOnlyNeedsCpuAutoTune() {
        val c = MiningConfig(
            unifiedThermalControlV2 = true,
            maxWorkerThreads = 4,
            gpuEnabled = false,
            autoTuningByCpuTemp = true,
            autoTuningByGpuTemp = false,
        )
        assertTrue(c.validateUnifiedThermalV2ForSave())
    }
}