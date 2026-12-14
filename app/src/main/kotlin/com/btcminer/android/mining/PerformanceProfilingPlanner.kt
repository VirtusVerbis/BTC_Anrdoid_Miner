package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.CpuShaCapabilities
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig
import kotlin.math.max

object PerformanceProfilingPlanner {

    data class Plan(
        val focus: PerformanceProfilingFocus,
        val cpuTrials: List<PerformanceProfilingTrial>,
        val gpuModes: List<GpuSha256Mode>,
        val gpuLocalSizeMin: Int,
        val gpuLocalSizeMax: Int,
        val estimatedGpuTrialSlots: Int,
    ) {
        val totalCpuSteps: Int get() = cpuTrials.size
        val totalGpuStepsEstimate: Int get() = estimatedGpuTrialSlots
    }

    fun buildPlan(
        focus: PerformanceProfilingFocus,
        maxCpuCores: Int,
        deviceMaxLocalSizeX: Int,
    ): Plan {
        val cpuTrials = if (focus == PerformanceProfilingFocus.GPU) {
            emptyList()
        } else {
            buildCpuTrials(maxCpuCores)
        }
        val gpuModes = if (focus == PerformanceProfilingFocus.CPU) {
            emptyList()
        } else {
            GpuSha256Mode.entries.toList()
        }
        val minLs = MiningConfig.GPU_LOCAL_SIZE_X_MIN
        val maxLs = MiningConfig.clampGpuLocalSizeX(deviceMaxLocalSizeX, deviceMaxLocalSizeX)
        val perMode = PerformanceProfilingConstants.MAX_GPU_LOCAL_SIZE_PROBES_PER_MODE +
            PerformanceProfilingConstants.GPU_HASHES_PER_THREAD_OPTIONS
        val estimatedGpu = gpuModes.size * perMode
        return Plan(focus, cpuTrials, gpuModes, minLs, maxLs, estimatedGpu)
    }

    fun buildCpuTrials(maxCpuCores: Int): List<PerformanceProfilingTrial> {
        val flavors = CpuSha256Flavor.entries.filter { CpuShaCapabilities.isSelectable(it) }
        return buildCpuTrialsForFlavors(maxCpuCores, flavors)
    }

    fun buildCpuTrialsForFlavors(maxCpuCores: Int, flavors: List<CpuSha256Flavor>): List<PerformanceProfilingTrial> {
        val cores = max(1, maxCpuCores)
        val trials = mutableListOf<PerformanceProfilingTrial>()
        var idx = 0
        for (flavor in flavors) {
            for (n in 1..cores) {
                idx++
                trials += PerformanceProfilingTrial(
                    id = "cpu_${idx}_${flavor.name}_$n",
                    phase = PerformanceProfilingPhase.CPU,
                    kind = PerformanceProfilingTrialKind.CPU_CORES_FLAVOR,
                    label = "${flavor.name} · $n cores",
                    maxWorkerThreads = n,
                    cpuSha256Flavor = flavor,
                )
            }
        }
        return trials
    }

    /** First probes for a GPU mode: lowest, highest, middle (step-aligned). */
    fun initialGpuLocalSizeProbes(minLs: Int, maxLs: Int): List<Int> {
        if (minLs >= maxLs) return listOf(minLs)
        val mid = alignedMid(minLs, maxLs)
        return listOf(minLs, maxLs, mid).distinct().sorted()
    }

    fun alignedMid(low: Int, high: Int): Int {
        val step = MiningConfig.GPU_LOCAL_SIZE_X_STEP
        val midRaw = (low + high) / 2
        val aligned = (midRaw / step) * step
        return aligned.coerceIn(low, high).let { if (it < low + step && high - low >= step) low + step else it }
    }

    fun nextRefinementProbe(
        tested: List<Int>,
        resultsHs: Map<Int, Double>,
        minLs: Int,
        maxLs: Int,
        maxProbes: Int,
    ): Int? {
        if (tested.size >= maxProbes) return null
        val distinct = tested.distinct().sorted()
        if (distinct.size < 2) return null
        var bestInterval: Pair<Int, Int>? = null
        var bestWidth = -1
        for (i in 0 until distinct.size - 1) {
            val a = distinct[i]
            val b = distinct[i + 1]
            if (b - a < MiningConfig.GPU_LOCAL_SIZE_X_STEP) continue
            val mid = alignedMid(a, b)
            if (mid in tested) continue
            val width = b - a
            if (width > bestWidth) {
                bestWidth = width
                bestInterval = a to b
            }
        }
        if (bestInterval == null) return null
        val (a, b) = bestInterval
        val hsA = resultsHs[a] ?: 0.0
        val hsB = resultsHs[b] ?: 0.0
        val mid = alignedMid(a, b)
        if (mid in tested) return null
        return if (hsA >= hsB) {
            if (mid < b) mid else null
        } else {
            if (mid > a) mid else null
        }
    }

    fun gpuHashesTrials(
        mode: GpuSha256Mode,
        localSizeX: Int,
        startIndex: Int,
    ): List<PerformanceProfilingTrial> =
        MiningConfig.GPU_HASHES_PER_THREAD_OPTIONS.mapIndexed { i, hpt ->
            PerformanceProfilingTrial(
                id = "gpu_h_${startIndex + i}_${mode.name}_${localSizeX}_$hpt",
                phase = PerformanceProfilingPhase.GPU,
                kind = PerformanceProfilingTrialKind.GPU_HASHES_PER_THREAD,
                label = "${mode.name} · ${localSizeX}×$hpt",
                gpuSha256Mode = mode,
                gpuLocalSizeX = localSizeX,
                gpuHashesPerThread = hpt,
            )
        }

    fun gpuLocalSizeTrial(mode: GpuSha256Mode, localSizeX: Int, index: Int): PerformanceProfilingTrial =
        PerformanceProfilingTrial(
            id = "gpu_ls_${index}_${mode.name}_$localSizeX",
            phase = PerformanceProfilingPhase.GPU,
            kind = PerformanceProfilingTrialKind.GPU_LOCAL_SIZE_PROBE,
            label = "${mode.name} · local $localSizeX",
            gpuSha256Mode = mode,
            gpuLocalSizeX = localSizeX,
        )
}