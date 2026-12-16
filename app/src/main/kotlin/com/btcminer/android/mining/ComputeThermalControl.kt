package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

/**
 * CPU/GPU sysfs control temperature and shared thermal throttle / auto-tune stepping
 * (mirrors battery logic in [MiningForegroundService.runThrottleLoop]).
 */
object ComputeThermalControl {

    enum class Domain {
        CPU,
        GPU,
    }

    data class ThermalThrottleState(
        val throttleSleepMs: Long = 0L,
        val direction: Int = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE,
        val lastThrottleActive: Boolean = false,
        /** Consecutive 1 Hz ticks with control temp at/above user max (auto-tune full-cliff sustain). */
        val atMaxStreak: Int = 0,
        /** Smoothed cliff control temp for auto-tune stepping only. */
        val filteredCliffTempC: Double? = null,
    )

    data class ThermalThrottleStepResult(
        val state: ThermalThrottleState,
        /** Sleep contributed to [MiningForegroundService] throttle combine. */
        val sleepForEngineMs: Long,
    )

    /** Result when [tempC] is at/above user max (cliff ramp / full throttle). */
    data class CliffAtMaxStep(
        val atMaxStreak: Int,
        val throttleSleepMs: Long,
        val sleepForEngineMs: Long,
        val direction: Int,
        val lastThrottleActive: Boolean,
    )

    fun stepCliffAtMax(
        tempC: Double,
        userMaxC: Int,
        previous: ThermalThrottleState,
        tuning: ThermalTuningConstants = ThermalTuningConstants.Default,
        hybrid: ComputeHybridCliffGate.Context? = null,
    ): CliffAtMaxStep? {
        val max = userMaxC.toDouble()
        if (tempC < max) return null
        val atMaxStreak = previous.atMaxStreak + 1
        var sleepMs = previous.throttleSleepMs
        var direction = previous.direction
        var engineSleep = sleepMs
        val sustainFull = atMaxStreak >= MiningConfig.COMPUTE_CLIFF_FULL_THROTTLE_SUSTAIN_SECONDS
        val allowFull = hybrid?.allowsFullCliffThrottle != false
        if (sustainFull && allowFull) {
            sleepMs = tuning.throttleSleepMs
            engineSleep = tuning.throttleSleepMs
            direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
        } else if (atMaxStreak >= MiningConfig.COMPUTE_CLIFF_RAMP_STEP_UP_MIN_STREAK) {
            val cap = if (allowFull) tuning.sleepMaxMs else (tuning.throttleSleepMs - 1L).coerceAtLeast(0L)
            sleepMs = (sleepMs + tuning.stepUpMs).coerceIn(0L, cap)
            engineSleep = sleepMs
            direction = MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING
        } else {
            engineSleep = sleepMs
            direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
        }
        return CliffAtMaxStep(
            atMaxStreak = atMaxStreak,
            throttleSleepMs = sleepMs,
            sleepForEngineMs = engineSleep,
            direction = direction,
            lastThrottleActive = true,
        )
    }

    data class ThermalTuningConstants(
        val throttleSleepMs: Long,
        val stepUpMs: Long,
        val stepDownMs: Long,
        val sleepMaxMs: Long,
        val targetLoRatio: Double,
        val targetHiRatio: Double,
    ) {
        companion object {
            val Default = ThermalTuningConstants(
                throttleSleepMs = MiningForegroundService.THROTTLE_SLEEP_MS,
                stepUpMs = MiningForegroundService.AUTO_TUNING_STEP_UP_MS,
                stepDownMs = MiningForegroundService.AUTO_TUNING_STEP_DOWN_MS,
                sleepMaxMs = MiningForegroundService.AUTO_TUNING_SLEEP_MAX,
                targetLoRatio = MiningForegroundService.AUTO_TUNING_TARGET_LO_RATIO,
                targetHiRatio = MiningForegroundService.AUTO_TUNING_TARGET_HI_RATIO,
            )
        }
    }

    data class DomainTempStats(val avgC: Double, val peakC: Double)

    data class ComputeEmergencyStopState(
        val avgStreak: Int = 0,
    )

    data class ComputeEmergencyStopTickResult(
        val state: ComputeEmergencyStopState,
        val shouldStop: Boolean,
        val stopTempC: Double?,
    )

    fun domainTempsC(snapshot: DeviceTelemetryReader.Snapshot, domain: Domain): List<Double> =
        when (domain) {
            Domain.CPU -> snapshot.cpussTempsC + snapshot.cpuTempsC
            Domain.GPU -> snapshot.gpussTempsC + snapshot.gpuTempsC
        }.filter { it.isFinite() }

    fun domainTempStats(snapshot: DeviceTelemetryReader.Snapshot, domain: Domain): DomainTempStats? {
        val temps = domainTempsC(snapshot, domain)
        if (temps.isEmpty()) return null
        return DomainTempStats(avgC = temps.average(), peakC = temps.max())
    }

    fun top3MeanForDomain(snapshot: DeviceTelemetryReader.Snapshot, domain: Domain): Double {
        val temps = domainTempsC(snapshot, domain)
        return ThermalCalibrationAnalyzer.top3Mean(temps)
    }

    /** Temperature for operating cliff and auto-tune (asymmetric core phones). */
    fun cliffControlTempC(stats: DomainTempStats, top3MeanC: Double): Double =
        maxOf(stats.avgC, top3MeanC.takeIf { it.isFinite() } ?: stats.avgC)

    /** Exponential moving average of cliff control temp (spike guard for auto-tune). */
    fun emaCliffControlTempC(rawC: Double, previousFiltered: Double?): Double {
        if (!rawC.isFinite()) return previousFiltered?.takeIf { it.isFinite() } ?: rawC
        val prev = previousFiltered?.takeIf { it.isFinite() } ?: return rawC
        val alpha = MiningConfig.COMPUTE_CLIFF_CONTROL_TEMP_EMA_ALPHA
        return alpha * rawC + (1.0 - alpha) * prev
    }

    /** Peak across zones (treemap). */
    fun controlTempC(snapshot: DeviceTelemetryReader.Snapshot, domain: Domain): Double? =
        domainTempStats(snapshot, domain)?.peakC

    fun avgControlTempC(snapshot: DeviceTelemetryReader.Snapshot, domain: Domain): Double? =
        domainTempStats(snapshot, domain)?.avgC

    fun stepComputeEmergencyStop(
        stats: DomainTempStats,
        previous: ComputeEmergencyStopState,
    ): ComputeEmergencyStopTickResult {
        val emergency = MiningConfig.COMPUTE_EMERGENCY_AVG_STOP_C.toDouble()
        if (stats.avgC < MiningConfig.COMPUTE_EMERGENCY_HYST_AVG_C) {
            return ComputeEmergencyStopTickResult(
                state = ComputeEmergencyStopState(),
                shouldStop = false,
                stopTempC = null,
            )
        }
        val avgStreak = if (stats.avgC >= emergency) previous.avgStreak + 1 else 0
        if (avgStreak >= MiningConfig.COMPUTE_EMERGENCY_AVG_SECONDS) {
            return ComputeEmergencyStopTickResult(
                state = ComputeEmergencyStopState(avgStreak = avgStreak),
                shouldStop = true,
                stopTempC = stats.avgC,
            )
        }
        return ComputeEmergencyStopTickResult(
            state = ComputeEmergencyStopState(avgStreak = avgStreak),
            shouldStop = false,
            stopTempC = null,
        )
    }

    fun stepThermalThrottle(
        tempC: Double,
        userMaxC: Int,
        autoTuningEnabled: Boolean,
        previous: ThermalThrottleState,
        tuning: ThermalTuningConstants = ThermalTuningConstants.Default,
        hybrid: ComputeHybridCliffGate.Context? = null,
    ): ThermalThrottleStepResult {
        val max = userMaxC.toDouble()
        val resumeC = max * 0.9
        if (!autoTuningEnabled) {
            val active = when {
                tempC >= max -> true
                tempC <= resumeC -> false
                else -> previous.lastThrottleActive
            }
            val sleep = if (active) tuning.throttleSleepMs else 0L
            return ThermalThrottleStepResult(
                state = previous.copy(
                    throttleSleepMs = previous.throttleSleepMs,
                    direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE,
                    lastThrottleActive = active,
                ),
                sleepForEngineMs = sleep,
            )
        }

        val targetLo = max * tuning.targetLoRatio
        val targetHi = max * tuning.targetHiRatio
        var sleepMs = previous.throttleSleepMs
        var direction = previous.direction
        var throttleActive = previous.lastThrottleActive
        var atMaxStreak = previous.atMaxStreak
        var engineSleep = sleepMs

        when {
            tempC >= max -> {
                val cliff = stepCliffAtMax(tempC, userMaxC, previous, tuning, hybrid)!!
                atMaxStreak = cliff.atMaxStreak
                sleepMs = cliff.throttleSleepMs
                engineSleep = cliff.sleepForEngineMs
                direction = cliff.direction
                throttleActive = cliff.lastThrottleActive
            }
            tempC < targetLo -> {
                atMaxStreak = 0
                val fastDecayThreshold = targetLo - MiningConfig.COMPUTE_AUTO_TUNE_FAST_DECAY_MARGIN_C
                val stepDown = if (tempC <= fastDecayThreshold) {
                    tuning.stepDownMs * MiningConfig.COMPUTE_AUTO_TUNE_FAST_DECAY_MULTIPLIER
                } else {
                    tuning.stepDownMs
                }
                sleepMs = (sleepMs - stepDown).coerceAtLeast(0L)
                engineSleep = sleepMs
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_DECREASING
                throttleActive = false
            }
            tempC in targetLo..targetHi -> {
                atMaxStreak = 0
                engineSleep = sleepMs
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
                throttleActive = false
            }
            else -> {
                atMaxStreak = 0
                if (hybrid?.deferHuntBandRamp != true) {
                    sleepMs = (sleepMs + tuning.stepUpMs).coerceIn(0L, tuning.sleepMaxMs)
                }
                engineSleep = sleepMs
                direction = if (hybrid?.deferHuntBandRamp == true) {
                    MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
                } else {
                    MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING
                }
                throttleActive = hybrid?.deferHuntBandRamp != true
            }
        }

        return ThermalThrottleStepResult(
            state = ThermalThrottleState(
                throttleSleepMs = sleepMs,
                direction = direction,
                lastThrottleActive = throttleActive,
                atMaxStreak = atMaxStreak,
                filteredCliffTempC = previous.filteredCliffTempC,
            ),
            sleepForEngineMs = engineSleep,
        )
    }
}