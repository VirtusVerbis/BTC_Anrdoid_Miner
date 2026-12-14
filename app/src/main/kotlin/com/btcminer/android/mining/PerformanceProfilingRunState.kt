package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

data class PerformanceProfilingGpuModeState(
    val mode: com.btcminer.android.config.GpuSha256Mode,
    val testedLocalSizes: List<Int>,
    val localSizeHs: Map<Int, Double>,
    val probesComplete: Boolean,
    val bestLocalSize: Int,
    val hashTrialsQueued: Boolean,
    val hashTrialsDone: Boolean,
)

data class PerformanceProfilingRunState(
    val bundleId: String,
    val focus: PerformanceProfilingFocus,
    val status: PerformanceProfilingRunStatus,
    val startedAtMs: Long,
    val frozenConfigJson: String,
    val envelope: PerformanceProfilingFrozenEnvelope,
    val planCpuTrials: List<PerformanceProfilingTrial>,
    val gpuModes: List<com.btcminer.android.config.GpuSha256Mode>,
    val gpuLocalSizeMin: Int,
    val gpuLocalSizeMax: Int,
    val estimatedGpuSteps: Int,
    val cpuTrialIndex: Int,
    val gpuModeIndex: Int,
    val gpuModeStates: List<PerformanceProfilingGpuModeState>,
    val pendingGpuTrials: List<PerformanceProfilingTrial>,
    val currentTrial: PerformanceProfilingTrial?,
    val warmupStartedAtMs: Long,
    val measureStartedAtMs: Long,
    val stableInRangeTicks: Int,
    /** Thermal exits from WARMUP/MEASURING on [currentTrial]; reset when the trial changes. */
    val thermalAbortCountForCurrentTrial: Int = 0,
    val referenceCpuHs: Double,
    val referenceGpuHs: Double,
    val runBestCpuHs: Double,
    val runBestGpuHs: Double,
    val bestValidCpuResult: PerformanceProfilingTrialResult?,
    val bestValidGpuResult: PerformanceProfilingTrialResult?,
    val bestValidCpuTrial: PerformanceProfilingTrial?,
    val bestValidGpuTrial: PerformanceProfilingTrial?,
    val fastInvalidCpu: List<PerformanceProfilingTrialResult>,
    val fastInvalidGpu: List<PerformanceProfilingTrialResult>,
    val completedCpuSteps: Int,
    val completedGpuSteps: Int,
    val results: List<PerformanceProfilingTrialResult>,
    val discarded: Boolean,
) {
    fun frozenConfig(): MiningConfig? = PerformanceProfilingRunStateCodec.parseFrozenConfig(frozenConfigJson)

    /** null when this run does not profile CPU (GPU-only focus). */
    fun cpuProgressPercent(): Int? = when (focus) {
        PerformanceProfilingFocus.GPU -> null
        else -> if (planCpuTrials.isEmpty()) {
            0
        } else {
            ((completedCpuSteps * 100) / planCpuTrials.size).coerceIn(0, 100)
        }
    }

    /** null when this run does not profile GPU (CPU-only focus). */
    fun gpuProgressPercent(): Int? = when (focus) {
        PerformanceProfilingFocus.CPU -> null
        else -> if (estimatedGpuSteps <= 0) {
            0
        } else {
            ((completedGpuSteps * 100) / estimatedGpuSteps).coerceIn(0, 100)
        }
    }
}