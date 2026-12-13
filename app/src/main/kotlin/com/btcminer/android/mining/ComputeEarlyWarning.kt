package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

/**
 * Proactive compute thermal backoff before user max cliff and OS cpufreq throttling.
 * Always combined into throttle sleep when sysfs control is available.
 */
object ComputeEarlyWarning {

    data class State(
        val precursorSleepMs: Long = 0L,
        val outlierPeakStreak: Int = 0,
        val recentPeakHardBits: Int = 0,
        val osCapSustainTicks: Int = 0,
        val osCapSleepMs: Long = 0L,
        val sessionCpuMaxKhzBaseline: Long? = null,
        val sessionGpuMaxHzBaseline: Long? = null,
        val sessionStartedAtMs: Long = 0L,
    )

    data class StepResult(
        val state: State,
        /** Extra sleep from early warning (before maxOf with cliff sleep). */
        val sleepMs: Long,
        val atFullCliff: Boolean,
        val precursorActive: Boolean,
        /** True when sustained outlier peak would apply full throttle (may be deferred when auto-tune hunts). */
        val outlierFullCliff: Boolean,
    )

    fun resetSession(state: State, nowMs: Long): State =
        State(sessionStartedAtMs = nowMs)

    fun spreadPrecursorActive(
        stats: ComputeThermalControl.DomainTempStats,
        userMaxC: Int,
    ): Boolean {
        val spreadMinPeak = userMaxC - MiningConfig.COMPUTE_EARLY_PRECURSOR_SPREAD_MARGIN_C
        return stats.peakC >= spreadMinPeak &&
            (stats.peakC - stats.avgC) >= MiningConfig.COMPUTE_OUTLIER_DELTA_C
    }

    fun top3PrecursorBand(top3MeanC: Double, userMaxC: Int): Boolean {
        val userMax = userMaxC.toDouble()
        return top3MeanC >= userMax - MiningConfig.COMPUTE_EARLY_PRECURSOR_TOP3_MARGIN_C &&
            top3MeanC >= userMax * MiningConfig.COMPUTE_EARLY_PRECURSOR_TOP3_MIN_RATIO
    }

    /**
     * When CPU/GPU auto-tune is on: early sleep never exceeds cliff ramp (hunt leads).
     * Below user max, defer early outlier 240s so cliff can catch up.
     */
    fun effectiveEarlySleepMs(
        step: StepResult,
        cliffSleepMs: Long,
        cliffTempC: Double,
        userMaxC: Int,
        autoTuningEnabled: Boolean,
        fullThrottleMs: Long = MiningForegroundService.THROTTLE_SLEEP_MS,
    ): Long {
        if (!autoTuningEnabled) return step.sleepMs
        if (cliffTempC >= userMaxC) {
            if (step.outlierFullCliff) return step.sleepMs
            return minOf(step.sleepMs, cliffSleepMs)
        }
        if (step.outlierFullCliff) {
            val precursorTier = maxOf(
                cliffSleepMs,
                step.state.precursorSleepMs,
                step.state.osCapSleepMs,
            ).coerceAtMost(MiningConfig.COMPUTE_EARLY_PRECURSOR_MAX_MS)
            return precursorTier.coerceAtMost(fullThrottleMs - 1).coerceAtLeast(0L)
        }
        return minOf(step.sleepMs, cliffSleepMs)
    }

    fun stepCpu(
        stats: ComputeThermalControl.DomainTempStats,
        top3MeanC: Double,
        userMaxC: Int,
        cpuMaxKhz: Long?,
        nowMs: Long,
        previous: State,
        fullThrottleMs: Long = MiningForegroundService.THROTTLE_SLEEP_MS,
        earlyFullThrottlePeakC: Int = MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C,
    ): StepResult {
        var state = previous
        if (state.sessionStartedAtMs == 0L) {
            state = state.copy(sessionStartedAtMs = nowMs)
        }
        val sessionAgeMs = nowMs - state.sessionStartedAtMs
        if (sessionAgeMs <= MiningConfig.COMPUTE_OS_CAP_BASELINE_MS && cpuMaxKhz != null) {
            val baseline = state.sessionCpuMaxKhzBaseline
            val newBaseline = if (baseline == null) cpuMaxKhz else maxOf(baseline, cpuMaxKhz)
            state = state.copy(sessionCpuMaxKhzBaseline = newBaseline)
        }

        val precursorBand = top3PrecursorBand(top3MeanC, userMaxC)
        val spreadPrecursor = spreadPrecursorActive(stats, userMaxC)

        var precursorSleep = state.precursorSleepMs
        if (precursorBand || spreadPrecursor) {
            precursorSleep = (precursorSleep + MiningConfig.COMPUTE_EARLY_PRECURSOR_STEP_MS)
                .coerceAtMost(MiningConfig.COMPUTE_EARLY_PRECURSOR_MAX_MS)
        } else if (precursorSleep > 0L) {
            precursorSleep = (precursorSleep - MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS)
                .coerceAtLeast(0L)
        }

        val peakThreshold = earlyFullThrottlePeakC.toDouble()
        val peakHardThisTick = stats.peakC >= peakThreshold
        val recentBits = ((state.recentPeakHardBits shl 1) or if (peakHardThisTick) 1 else 0) and 0b111
        val peakCounts = peakCountsTowardStreak(stats, recentBits, peakThreshold)
        val isOutlier = stats.peakC >= peakThreshold &&
            (stats.peakC - stats.avgC) >= MiningConfig.COMPUTE_OUTLIER_DELTA_C
        val outlierPeakStreak = if (isOutlier && peakCounts) {
            state.outlierPeakStreak + 1
        } else {
            0
        }
        val outlierFullCliff = outlierPeakStreak >= MiningConfig.COMPUTE_EARLY_OUTLIER_PEAK_SECONDS

        var osCapSleep = state.osCapSleepMs
        var osCapSustain = state.osCapSustainTicks
        val baselineKhz = state.sessionCpuMaxKhzBaseline
        if (baselineKhz != null && cpuMaxKhz != null && sessionAgeMs > MiningConfig.COMPUTE_OS_CAP_BASELINE_MS) {
            val threshold = (baselineKhz * (1.0 - MiningConfig.COMPUTE_OS_CAP_DROP_FRACTION)).toLong()
            if (cpuMaxKhz <= threshold) {
                osCapSustain++
                osCapSleep = (osCapSleep + MiningForegroundService.AUTO_TUNING_STEP_UP_MS)
                    .coerceAtMost(fullThrottleMs)
            } else {
                osCapSustain = 0
                osCapSleep = (osCapSleep - MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS).coerceAtLeast(0L)
            }
        }

        val sleepMs = when {
            outlierFullCliff -> fullThrottleMs
            else -> maxOf(precursorSleep, osCapSleep)
        }
        val atFullCliff = outlierFullCliff || sleepMs >= fullThrottleMs

        state = state.copy(
            precursorSleepMs = precursorSleep,
            outlierPeakStreak = outlierPeakStreak,
            recentPeakHardBits = recentBits,
            osCapSustainTicks = osCapSustain,
            osCapSleepMs = osCapSleep,
        )

        return StepResult(
            state = state,
            sleepMs = sleepMs,
            atFullCliff = atFullCliff,
            precursorActive = precursorBand || spreadPrecursor || osCapSleep > 0L,
            outlierFullCliff = outlierFullCliff,
        )
    }

    fun stepGpu(
        stats: ComputeThermalControl.DomainTempStats,
        top3MeanC: Double,
        userMaxC: Int,
        gpuMaxHz: Long?,
        nowMs: Long,
        previous: State,
        fullThrottleMs: Long = MiningForegroundService.THROTTLE_SLEEP_MS,
        earlyFullThrottlePeakC: Int = MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C,
    ): StepResult {
        var state = previous
        if (state.sessionStartedAtMs == 0L) {
            state = state.copy(sessionStartedAtMs = nowMs)
        }
        val sessionAgeMs = nowMs - state.sessionStartedAtMs
        if (sessionAgeMs <= MiningConfig.COMPUTE_OS_CAP_BASELINE_MS && gpuMaxHz != null) {
            val baseline = state.sessionGpuMaxHzBaseline
            val newBaseline = if (baseline == null) gpuMaxHz else maxOf(baseline, gpuMaxHz)
            state = state.copy(sessionGpuMaxHzBaseline = newBaseline)
        }

        val precursorBand = top3PrecursorBand(top3MeanC, userMaxC)
        val spreadPrecursor = spreadPrecursorActive(stats, userMaxC)

        var precursorSleep = state.precursorSleepMs
        if (precursorBand || spreadPrecursor) {
            precursorSleep = (precursorSleep + MiningConfig.COMPUTE_EARLY_PRECURSOR_STEP_MS)
                .coerceAtMost(MiningConfig.COMPUTE_EARLY_PRECURSOR_MAX_MS)
        } else if (precursorSleep > 0L) {
            precursorSleep = (precursorSleep - MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS)
                .coerceAtLeast(0L)
        }

        val peakThreshold = earlyFullThrottlePeakC.toDouble()
        val peakHardThisTick = stats.peakC >= peakThreshold
        val recentBits = ((state.recentPeakHardBits shl 1) or if (peakHardThisTick) 1 else 0) and 0b111
        val peakCounts = peakCountsTowardStreak(stats, recentBits, peakThreshold)
        val isOutlier = stats.peakC >= peakThreshold &&
            (stats.peakC - stats.avgC) >= MiningConfig.COMPUTE_OUTLIER_DELTA_C
        val outlierPeakStreak = if (isOutlier && peakCounts) {
            state.outlierPeakStreak + 1
        } else {
            0
        }
        val outlierFullCliff = outlierPeakStreak >= MiningConfig.COMPUTE_EARLY_OUTLIER_PEAK_SECONDS

        var osCapSleep = state.osCapSleepMs
        var osCapSustain = state.osCapSustainTicks
        val baselineHz = state.sessionGpuMaxHzBaseline
        if (baselineHz != null && gpuMaxHz != null && sessionAgeMs > MiningConfig.COMPUTE_OS_CAP_BASELINE_MS) {
            val threshold = (baselineHz * (1.0 - MiningConfig.COMPUTE_OS_CAP_DROP_FRACTION)).toLong()
            if (gpuMaxHz <= threshold) {
                osCapSustain++
                osCapSleep = (osCapSleep + MiningForegroundService.AUTO_TUNING_STEP_UP_MS)
                    .coerceAtMost(fullThrottleMs)
            } else {
                osCapSustain = 0
                osCapSleep = (osCapSleep - MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS).coerceAtLeast(0L)
            }
        }

        val sleepMs = when {
            outlierFullCliff -> fullThrottleMs
            else -> maxOf(precursorSleep, osCapSleep)
        }
        val atFullCliff = outlierFullCliff || sleepMs >= fullThrottleMs

        state = state.copy(
            precursorSleepMs = precursorSleep,
            outlierPeakStreak = outlierPeakStreak,
            recentPeakHardBits = recentBits,
            osCapSustainTicks = osCapSustain,
            osCapSleepMs = osCapSleep,
        )

        return StepResult(
            state = state,
            sleepMs = sleepMs,
            atFullCliff = atFullCliff,
            precursorActive = precursorBand || spreadPrecursor || osCapSleep > 0L,
            outlierFullCliff = outlierFullCliff,
        )
    }

    /** When CPU early warning backs off, pull GPU sleep up by the same amount (capped). */
    fun coupledGpuSleep(cpuEarlySleepMs: Long, gpuEarlyResult: StepResult): Long =
        gpuEarlySleepMs(
            cpuEarlySleepMs = cpuEarlySleepMs,
            gpuEarlySleepMs = gpuEarlyResult.sleepMs,
            gpuHealthy = false,
        )

    /**
     * Skip mirroring CPU early onto GPU when [gpuHealthy]; otherwise max(cpu, gpu) capped at full cliff.
     */
    fun gpuEarlySleepMs(cpuEarlySleepMs: Long, gpuEarlySleepMs: Long, gpuHealthy: Boolean): Long {
        if (gpuHealthy || cpuEarlySleepMs <= 0L) return gpuEarlySleepMs
        return maxOf(
            gpuEarlySleepMs,
            cpuEarlySleepMs.coerceAtMost(MiningForegroundService.THROTTLE_SLEEP_MS),
        )
    }

    fun isGpuHealthyForEarlyDecoupling(
        gpuCliffControlTempC: Double,
        maxGpuTempC: Int,
        earlyGpu: StepResult,
        gpuCurHz: Long?,
        gpuMaxHz: Long?,
    ): Boolean {
        val maxThreshold = maxGpuTempC * MiningConfig.COMPUTE_GPU_HEALTHY_MAX_RATIO
        if (gpuCliffControlTempC >= maxThreshold) return false
        if (earlyGpu.outlierFullCliff) return false
        if (earlyGpu.state.precursorSleepMs >= MiningConfig.COMPUTE_GPU_HEALTHY_MAX_PRECURSOR_MS) {
            return false
        }
        if (gpuMaxHz != null && gpuMaxHz > 0L && gpuCurHz != null) {
            val clkRatio = gpuCurHz.toDouble() / gpuMaxHz.toDouble()
            if (clkRatio < MiningConfig.COMPUTE_GPU_HEALTHY_MIN_CLK_RATIO) {
                return true
            }
        }
        return true
    }

    internal fun peakCountsTowardStreak(
        stats: ComputeThermalControl.DomainTempStats,
        recentPeakHardBits: Int,
        peakThresholdC: Double,
    ): Boolean {
        if (stats.peakC < peakThresholdC) return false
        val suspect = stats.peakC > MiningConfig.COMPUTE_GLITCH_PEAK_C &&
            stats.avgC < MiningConfig.COMPUTE_GLITCH_COLD_AVG_C
        if (!suspect) return true
        val peaksInWindow = Integer.bitCount(recentPeakHardBits and 0b111)
        return peaksInWindow >= 2
    }
}