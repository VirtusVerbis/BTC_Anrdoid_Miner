package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.R
import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.MiningConfig

/** Compact snackbar + bottom-sheet copy for an in-progress profiling session (replace-in-place, not a log). */
object PerformanceProfilingSheetContent {

    fun formatSnackbarLine(
        context: Context,
        status: PerformanceProfilingRunStatus,
        cooldownTicker: String,
        waitDetail: String,
    ): String {
        val phase = PerformanceProfilingStatusLabels.label(context, status)
        val sub = when {
            cooldownTicker.isNotBlank() -> cooldownTicker
            waitDetail.isNotBlank() -> waitDetail.lineSequence().firstOrNull()?.trim().orEmpty()
            else -> ""
        }
        return if (sub.isEmpty()) phase else "$phase · $sub"
    }

    fun formatSheetBody(
        context: Context,
        runState: PerformanceProfilingRunState,
        ui: PerformanceProfilingUiState,
        miningStatus: MiningStatus?,
        includeLiveTelemetry: Boolean = true,
        cooldownTickerForDedup: String = "",
        includePhaseHeader: Boolean = true,
    ): String = buildString {
        if (includePhaseHeader) {
            appendLine(PerformanceProfilingStatusLabels.label(context, runState.status))
            appendLine()
        }
        append(formatProgressBlock(context, runState))
        appendLine()
        formatTrialTestingBlock(context, runState)?.let {
            appendLine(context.getString(R.string.performance_profiling_sheet_testing_header))
            appendLine(it)
            appendLine()
        }
        if (includeLiveTelemetry) {
            val details = stripLeadingStableDuplicate(
                ui.phaseTelemetry.trim(),
                cooldownTickerForDedup.trim(),
            )
            if (details.isNotEmpty()) {
                appendLine(context.getString(R.string.performance_profiling_sheet_phase_details_header))
                appendLine(details)
            }
        }
        formatStabilizeFooter(runState, cooldownTickerForDedup)?.let { footer ->
            appendLine()
            appendLine(footer)
        }
    }

    /** `stable N/M` or service cool-down ticker; shown once at the bottom of sheet / Config detail. */
    fun formatStabilizeFooter(
        runState: PerformanceProfilingRunState,
        cooldownTicker: String,
    ): String? {
        val trimmed = cooldownTicker.trim()
        if (trimmed.isNotEmpty()) return trimmed
        if (runState.status != PerformanceProfilingRunStatus.PREFLIGHT &&
            runState.status != PerformanceProfilingRunStatus.THERMAL_PAUSED
        ) {
            return null
        }
        val need = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
        if (runState.stableInRangeTicks >= need) return "engine_starting"
        return "stable ${runState.stableInRangeTicks}/$need"
    }

    /** Drops a first line that repeats the stabilize subtitle shown under status in Config. */
    fun stripLeadingStableDuplicate(telemetry: String, cooldownTicker: String): String {
        if (telemetry.isEmpty()) return ""
        if (cooldownTicker.isEmpty()) return telemetry
        val lines = telemetry.lines()
        val first = lines.first().trim()
        if (first == cooldownTicker.trim()) {
            return lines.drop(1).joinToString("\n").trim()
        }
        return telemetry
    }

    fun formatProgressBlock(context: Context, state: PerformanceProfilingRunState): String {
        val lines = buildList {
            when (state.focus) {
                PerformanceProfilingFocus.CPU -> {
                    formatCpuProgressLine(context, state)?.let { add(it) }
                    formatOverallLine(context, state).takeIf { it.isNotEmpty() }?.let { add(it) }
                }
                PerformanceProfilingFocus.GPU -> {
                    formatGpuProgressLine(context, state)?.let { add(it) }
                    formatOverallLine(context, state).takeIf { it.isNotEmpty() }?.let { add(it) }
                }
                PerformanceProfilingFocus.BOTH -> {
                    formatCpuProgressLine(context, state)?.let { add(it) }
                    formatGpuProgressLine(context, state)?.let { add(it) }
                    formatOverallLine(context, state).takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
        }
        return lines.joinToString("\n")
    }

    private fun formatOverallLine(context: Context, state: PerformanceProfilingRunState): String {
        val (cpuTotal, gpuTotal) = when (state.focus) {
            PerformanceProfilingFocus.CPU -> state.planCpuTrials.size to 0
            PerformanceProfilingFocus.GPU -> 0 to state.estimatedGpuSteps.coerceAtLeast(0)
            PerformanceProfilingFocus.BOTH ->
                state.planCpuTrials.size to state.estimatedGpuSteps.coerceAtLeast(0)
        }
        val total = cpuTotal + gpuTotal
        if (total <= 0) return ""
        val done = state.completedCpuSteps + state.completedGpuSteps
        val pct = ((done * 100) / total).coerceIn(0, 100)
        val left = (total - done).coerceAtLeast(0)
        return context.getString(
            R.string.performance_profiling_sheet_overall_progress,
            pct,
            done,
            total,
            left,
        )
    }

    private fun formatCpuProgressLine(context: Context, state: PerformanceProfilingRunState): String? {
        if (state.focus == PerformanceProfilingFocus.GPU) return null
        val total = state.planCpuTrials.size
        if (total <= 0) return null
        val pct = state.cpuProgressPercent() ?: 0
        val current = (state.completedCpuSteps + 1).coerceAtMost(total)
        val left = (total - state.completedCpuSteps).coerceAtLeast(0)
        return context.getString(
            R.string.performance_profiling_sheet_cpu_progress,
            pct,
            current,
            total,
            left,
        )
    }

    private fun formatGpuProgressLine(context: Context, state: PerformanceProfilingRunState): String? {
        if (state.focus == PerformanceProfilingFocus.CPU) return null
        val total = state.estimatedGpuSteps.coerceAtLeast(1)
        val pct = state.gpuProgressPercent() ?: 0
        val current = (state.completedGpuSteps + 1).coerceAtMost(total)
        val left = (total - state.completedGpuSteps).coerceAtLeast(0)
        return context.getString(
            R.string.performance_profiling_sheet_gpu_progress,
            pct,
            current,
            total,
            left,
        )
    }

    fun formatTrialTestingBlock(context: Context, state: PerformanceProfilingRunState): String? {
        val trial = state.currentTrial ?: return null
        val frozen = state.frozenConfig() ?: return trial.label
        val effective = PerformanceProfilingConfigPolicy.engineConfigForTrial(frozen, trial)
        return when (trial.phase) {
            PerformanceProfilingPhase.CPU -> formatCpuTrial(context, trial, effective)
            PerformanceProfilingPhase.GPU -> formatGpuTrial(context, trial, effective)
        }
    }

    private fun formatCpuTrial(
        context: Context,
        trial: PerformanceProfilingTrial,
        config: MiningConfig,
    ): String = buildString {
        append(trial.label)
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_cpu_cores,
                config.maxWorkerThreads,
            ),
        )
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_cpu_flavor,
                flavorLabel(context, trial.cpuSha256Flavor ?: config.cpuSha256Flavor),
            ),
        )
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_intensity,
                config.maxIntensityPercent,
            ),
        )
    }

    private fun formatGpuTrial(
        context: Context,
        trial: PerformanceProfilingTrial,
        config: MiningConfig,
    ): String = buildString {
        append(trial.label)
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_gpu_mode,
                (trial.gpuSha256Mode ?: config.gpuSha256Mode).name,
            ),
        )
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_gpu_local_size,
                config.gpuLocalSizeX,
            ),
        )
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_gpu_hpt,
                config.gpuHashesPerThread,
            ),
        )
        append('\n')
        append(
            context.getString(
                R.string.performance_profiling_sheet_gpu_util,
                config.gpuUtilizationPercent,
            ),
        )
    }

    private fun flavorLabel(context: Context, flavor: CpuSha256Flavor): String = when (flavor) {
        CpuSha256Flavor.HW_SHA2_MIDSTATE -> context.getString(R.string.config_cpu_sha_hw_mid)
        CpuSha256Flavor.HW_SHA2 -> context.getString(R.string.config_cpu_sha_hw)
        CpuSha256Flavor.NEON4_MIDSTATE -> context.getString(R.string.config_cpu_sha_neon_mid)
        CpuSha256Flavor.NEON4 -> context.getString(R.string.config_cpu_sha_neon)
        CpuSha256Flavor.SCALAR_MIDSTATE -> context.getString(R.string.config_cpu_sha_scalar_mid)
        CpuSha256Flavor.SCALAR -> context.getString(R.string.config_cpu_sha_scalar)
    }
}