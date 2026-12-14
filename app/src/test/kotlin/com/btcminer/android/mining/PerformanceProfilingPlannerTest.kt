package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProfilingPlannerTest {

    @Test
    fun buildCpuTrials_flavorTimesCores() {
        val trials = PerformanceProfilingPlanner.buildCpuTrialsForFlavors(
            maxCpuCores = 4,
            flavors = listOf(CpuSha256Flavor.SCALAR, CpuSha256Flavor.SCALAR_MIDSTATE),
        )
        assertEquals(8, trials.size)
        assertTrue(trials.all { it.phase == PerformanceProfilingPhase.CPU })
    }

    @Test
    fun initialGpuProbes_distinctSorted() {
        val probes = PerformanceProfilingPlanner.initialGpuLocalSizeProbes(32, 256)
        assertEquals(listOf(32, 128, 256), probes)
    }

    @Test
    fun buildPlan_gpuFocusHasGpuEstimates() {
        val plan = PerformanceProfilingPlanner.buildPlan(
            focus = PerformanceProfilingFocus.GPU,
            maxCpuCores = 2,
            deviceMaxLocalSizeX = 128,
        )
        assertTrue(plan.cpuTrials.isEmpty())
        assertEquals(GpuSha256Mode.entries.size, plan.gpuModes.size)
        assertTrue(plan.estimatedGpuTrialSlots > 0)
    }

    @Test
    fun gpuHashesTrials_fourOptions() {
        val trials = PerformanceProfilingPlanner.gpuHashesTrials(GpuSha256Mode.GPU_FULL, 64, 0)
        assertEquals(4, trials.size)
    }
}