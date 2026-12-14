package com.btcminer.android.mining

object PerformanceProfilingAnalyzer {

    data class MeasureAggregate(
        val measureMs: Long,
        val cpuSustainedHs: Double,
        val gpuSustainedHs: Double,
        val cpuPeakHs: Double,
        val gpuPeakHs: Double,
    )

    fun aggregateSamples(samples: List<Pair<Long, Pair<Double, Double>>>): MeasureAggregate? {
        if (samples.size < 2) return null
        val first = samples.first()
        val last = samples.last()
        val dt = last.first - first.first
        if (dt < PerformanceProfilingConstants.MIN_VALID_MEASURE_MS) return null
        val cpuRates = samples.map { it.second.first }.filter { it.isFinite() && it >= 0 }
        val gpuRates = samples.map { it.second.second }.filter { it.isFinite() && it >= 0 }
        if (cpuRates.isEmpty() && gpuRates.isEmpty()) return null
        return MeasureAggregate(
            measureMs = dt,
            cpuSustainedHs = if (cpuRates.isNotEmpty()) cpuRates.average() else 0.0,
            gpuSustainedHs = if (gpuRates.isNotEmpty()) gpuRates.average() else 0.0,
            cpuPeakHs = cpuRates.maxOrNull() ?: 0.0,
            gpuPeakHs = gpuRates.maxOrNull() ?: 0.0,
        )
    }

    fun buildTrialResult(
        trialId: String,
        phase: PerformanceProfilingPhase,
        aggregate: MeasureAggregate,
        measureMs: Long,
        cliffDuringMeasure: Boolean,
        connectionStable: Boolean,
        hashOutputObserved: Boolean,
    ): PerformanceProfilingTrialResult {
        if (measureMs < PerformanceProfilingConstants.MIN_VALID_MEASURE_MS) {
            return PerformanceProfilingTrialResult(
                trialId = trialId,
                valid = false,
                fastButInvalid = false,
                measureMs = measureMs,
                cpuSustainedHs = aggregate.cpuSustainedHs,
                gpuSustainedHs = aggregate.gpuSustainedHs,
                cpuPeakHs = aggregate.cpuPeakHs,
                gpuPeakHs = aggregate.gpuPeakHs,
                invalidReason = "measure_too_short",
            )
        }
        if (!connectionStable) {
            return PerformanceProfilingTrialResult(
                trialId = trialId,
                valid = false,
                fastButInvalid = false,
                measureMs = measureMs,
                cpuSustainedHs = aggregate.cpuSustainedHs,
                gpuSustainedHs = aggregate.gpuSustainedHs,
                cpuPeakHs = aggregate.cpuPeakHs,
                gpuPeakHs = aggregate.gpuPeakHs,
                invalidReason = "stratum_unstable",
            )
        }
        val hs = when (phase) {
            PerformanceProfilingPhase.CPU -> aggregate.cpuSustainedHs
            PerformanceProfilingPhase.GPU -> aggregate.gpuSustainedHs
        }
        val fastInvalid = cliffDuringMeasure && hs > 0
        val fullMeasure = measureMs >= PerformanceProfilingConstants.MEASURE_MS
        val valid = fullMeasure && !cliffDuringMeasure && hashOutputObserved
        return PerformanceProfilingTrialResult(
            trialId = trialId,
            valid = valid,
            fastButInvalid = fastInvalid && !valid,
            measureMs = measureMs,
            cpuSustainedHs = aggregate.cpuSustainedHs,
            gpuSustainedHs = aggregate.gpuSustainedHs,
            cpuPeakHs = aggregate.cpuPeakHs,
            gpuPeakHs = aggregate.gpuPeakHs,
            invalidReason = when {
                valid -> null
                fastInvalid -> "fast_but_invalid_hot"
                cliffDuringMeasure -> "thermal_cliff"
                fullMeasure && !hashOutputObserved -> "no_hash_output"
                measureMs < PerformanceProfilingConstants.MEASURE_MS -> "incomplete_measure"
                else -> "invalid"
            },
        )
    }

    fun hashOutputObservedForPhase(
        phase: PerformanceProfilingPhase,
        aggregate: MeasureAggregate,
        nonceProgressDuringMeasure: Boolean,
    ): Boolean {
        if (nonceProgressDuringMeasure) return true
        return when (phase) {
            PerformanceProfilingPhase.CPU -> aggregate.cpuPeakHs > 0
            PerformanceProfilingPhase.GPU -> aggregate.gpuPeakHs > 0
        }
    }

    fun isMeaningfullyBetter(candidate: Double, reference: Double): Boolean {
        if (candidate <= 0) return false
        if (reference <= 0) return true
        return candidate >= reference * PerformanceProfilingConstants.IMPROVEMENT_RATIO
    }

    fun domainHs(result: PerformanceProfilingTrialResult, phase: PerformanceProfilingPhase): Double =
        when (phase) {
            PerformanceProfilingPhase.CPU -> result.cpuSustainedHs
            PerformanceProfilingPhase.GPU -> result.gpuSustainedHs
        }

    fun buildCompletedSummary(state: PerformanceProfilingRunState): PerformanceProfilingSummary {
        val notes = buildString {
            append("CPU ref ").append("%.0f".format(state.referenceCpuHs)).append(" H/s; ")
            append("GPU ref ").append("%.0f".format(state.referenceGpuHs)).append(" H/s.")
            state.bestValidCpuResult?.let {
                append(" Best CPU ").append("%.0f".format(it.cpuSustainedHs)).append(" H/s.")
            }
            state.bestValidGpuResult?.let {
                append(" Best GPU ").append("%.0f".format(it.gpuSustainedHs)).append(" H/s.")
            }
        }
        return PerformanceProfilingSummary(
            bundleId = state.bundleId,
            focus = state.focus,
            completedAtMs = System.currentTimeMillis(),
            referenceCpuHs = state.referenceCpuHs,
            referenceGpuHs = state.referenceGpuHs,
            bestValidCpu = state.bestValidCpuResult,
            bestValidGpu = state.bestValidGpuResult,
            bestValidCpuTrial = state.bestValidCpuTrial,
            bestValidGpuTrial = state.bestValidGpuTrial,
            fastInvalidCpu = state.fastInvalidCpu,
            fastInvalidGpu = state.fastInvalidGpu,
            notes = notes.toString(),
        )
    }
}