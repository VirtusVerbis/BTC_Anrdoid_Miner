package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

/**
 * Stops the session when max throttling cannot bring a domain back below user max.
 */
object ComputeThermalCooldown {

    data class State(
        val stuckSinceMs: Long? = null,
    )

    data class StepResult(
        val state: State,
        val shouldGiveUp: Boolean,
    )

    fun step(
        stats: ComputeThermalControl.DomainTempStats,
        top3MeanC: Double,
        userMaxC: Int,
        domainThrottleSleepMs: Long,
        earlySleepMs: Long,
        atFullCliff: Boolean,
        nowMs: Long,
        previous: State,
        fullThrottleMs: Long = MiningForegroundService.THROTTLE_SLEEP_MS,
    ): StepResult {
        val combined = maxOf(domainThrottleSleepMs, earlySleepMs)
        val atMaxThrottle = atFullCliff || combined >= fullThrottleMs
        val stillHot = stats.avgC >= userMaxC ||
            (top3MeanC.isFinite() && top3MeanC >= userMaxC.toDouble())

        if (!atMaxThrottle || !stillHot) {
            return StepResult(state = State(stuckSinceMs = null), shouldGiveUp = false)
        }

        val stuckSince = previous.stuckSinceMs ?: nowMs
        val elapsed = nowMs - stuckSince
        if (elapsed >= MiningConfig.COMPUTE_COOLDOWN_GIVEUP_MS) {
            return StepResult(state = State(stuckSinceMs = stuckSince), shouldGiveUp = true)
        }
        return StepResult(state = State(stuckSinceMs = stuckSince), shouldGiveUp = false)
    }
}