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
    )

    data class ThermalThrottleStepResult(
        val state: ThermalThrottleState,
        /** Sleep contributed to [MiningForegroundService] throttle combine. */
        val sleepForEngineMs: Long,
    )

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

        when {
            tempC >= max -> {
                sleepMs = tuning.throttleSleepMs
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
                throttleActive = true
            }
            tempC < targetLo -> {
                sleepMs = (sleepMs - tuning.stepDownMs).coerceAtLeast(0L)
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_DECREASING
                throttleActive = false
            }
            tempC in targetLo..targetHi -> {
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
                throttleActive = false
            }
            else -> {
                sleepMs = (sleepMs + tuning.stepUpMs).coerceIn(0L, tuning.sleepMaxMs)
                direction = MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING
                throttleActive = true
            }
        }

        val engineSleep = if (tempC >= max) tuning.throttleSleepMs else sleepMs
        return ThermalThrottleStepResult(
            state = ThermalThrottleState(sleepMs, direction, throttleActive),
            sleepForEngineMs = engineSleep,
        )
    }
}