package com.btcminer.android.mining

/**
 * V1-style battery band integrator for unified thermal v2 (bounded by per-chunk cap, not 240 s).
 */
internal object ThermalV2BatteryHysteresis {

    const val TARGET_LO_RATIO = 0.90
    const val TARGET_HI_RATIO = 0.95
    const val STEP_UP_MS_PER_TICK = 1_000L
    const val STEP_DOWN_MS_PER_TICK = 5_000L
    /** °C per minute rise that enables temp/clk guardrails while battery is still below hi band. */
    const val GUARDRAIL_RISE_C_PER_MIN = 0.5

    fun stepSleepMs(currentSleepMs: Long, batteryTempC: Double, maxBatteryTempC: Int, capMs: Long): Long {
        if (!batteryTempC.isFinite() || capMs <= 0L) return 0L
        val targetLo = maxBatteryTempC * TARGET_LO_RATIO
        val targetHi = maxBatteryTempC * TARGET_HI_RATIO
        return when {
            batteryTempC >= maxBatteryTempC -> capMs
            batteryTempC < targetLo ->
                (currentSleepMs - STEP_DOWN_MS_PER_TICK).coerceAtLeast(0L)
            batteryTempC <= targetHi -> currentSleepMs
            else -> (currentSleepMs + STEP_UP_MS_PER_TICK).coerceAtMost(capMs)
        }
    }

    fun guardrailsActive(batteryTempC: Double, maxBatteryTempC: Int, batteryRisingFast: Boolean): Boolean {
        if (!batteryTempC.isFinite()) return false
        if (batteryRisingFast) return true
        val targetHi = maxBatteryTempC * TARGET_HI_RATIO
        return batteryTempC >= targetHi
    }

    fun sessionMode(batteryTempC: Double, maxBatteryTempC: Int, battLaneSleepMs: Long): String {
        if (!batteryTempC.isFinite()) return "HUNT"
        val targetLo = maxBatteryTempC * TARGET_LO_RATIO
        val targetHi = maxBatteryTempC * TARGET_HI_RATIO
        return when {
            batteryTempC >= maxBatteryTempC || batteryTempC >= targetHi -> "RECOVER"
            batteryTempC < targetLo && battLaneSleepMs == 0L -> "HUNT"
            else -> "HOLD"
        }
    }

    fun batteryRiseCPerMin(
        prevTempC: Double?,
        prevSampleMs: Long,
        nowMs: Long,
        batteryTempC: Double,
    ): Double {
        if (prevTempC == null || !batteryTempC.isFinite() || !prevTempC.isFinite()) return 0.0
        val dtMs = nowMs - prevSampleMs
        if (dtMs < 5_000L) return 0.0
        val dtMin = dtMs / 60_000.0
        if (dtMin <= 0.0) return 0.0
        return (batteryTempC - prevTempC) / dtMin
    }
}