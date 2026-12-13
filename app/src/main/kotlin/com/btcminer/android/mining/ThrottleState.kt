package com.btcminer.android.mining

/**
 * Runtime throttle state computed by the service from config, battery temp, and hashrate.
 * The engine reads this each chunk to apply effective CPU intensity, effective GPU utilization,
 * per-lane thermal throttle sleep, or stop on overheat.
 */
data class ThrottleState(
    val effectiveIntensityPercent: Int,
    val stopDueToOverheat: Boolean,
    /** Max of [cpuThrottleSleepMs] and [gpuThrottleSleepMs] (dashboard / legacy). */
    val throttleSleepMs: Long = 0,
    /** CPU worker: battery, hashrate cap, CPU util, CPU thermal (cliff + early). */
    val cpuThrottleSleepMs: Long = 0,
    /** GPU worker: battery, hashrate cap, GPU thermal (cliff + early). */
    val gpuThrottleSleepMs: Long = 0,
    val effectiveGpuUtilizationPercent: Int = 100,
)