package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

/**
 * When GPU zones are healthy but the OS has collapsed GPU cur/max, add CPU-lane sleep
 * so package heat drops and GPU clocks can recover (asymmetric SoC phones).
 */
object ComputePackageThermalPolicy {

    data class State(
        val sleepMs: Long = 0L,
        val stressActive: Boolean = false,
    )

    data class StepResult(
        val state: State,
        val sleepForEngineMs: Long,
    )

    fun step(
        gpuEnabled: Boolean,
        cpuMiningActive: Boolean,
        gpuHealthy: Boolean,
        gpuCurHz: Long?,
        gpuMaxHz: Long?,
        cpuThermalContribMs: Long,
        previous: State,
    ): StepResult {
        if (!gpuEnabled || !cpuMiningActive || !gpuHealthy) {
            return decayPrevious(previous)
        }
        val ratio = gpuClkRatio(gpuCurHz, gpuMaxHz) ?: return decayPrevious(previous)
        val stressBand = if (previous.stressActive) {
            ratio < MiningConfig.COMPUTE_PACKAGE_GPU_CLK_RECOVER_RATIO
        } else {
            ratio < MiningConfig.COMPUTE_PACKAGE_GPU_CLK_STRESS_RATIO
        }
        if (!stressBand) {
            return decayPrevious(previous)
        }
        if (cpuThermalContribMs <= 0L) {
            return decayPrevious(previous)
        }
        val sleepMs = (previous.sleepMs + MiningForegroundService.AUTO_TUNING_STEP_UP_MS)
            .coerceAtMost(MiningConfig.COMPUTE_EARLY_PRECURSOR_MAX_MS)
        return StepResult(
            state = State(sleepMs = sleepMs, stressActive = true),
            sleepForEngineMs = sleepMs,
        )
    }

    private fun decayPrevious(previous: State): StepResult {
        val sleepMs = if (previous.sleepMs > 0L) {
            (previous.sleepMs - MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS).coerceAtLeast(0L)
        } else {
            0L
        }
        return StepResult(
            state = State(sleepMs = sleepMs, stressActive = false),
            sleepForEngineMs = sleepMs,
        )
    }

    private fun gpuClkRatio(gpuCurHz: Long?, gpuMaxHz: Long?): Double? {
        if (gpuCurHz == null || gpuMaxHz == null || gpuMaxHz <= 0L) return null
        return gpuCurHz.toDouble() / gpuMaxHz.toDouble()
    }
}