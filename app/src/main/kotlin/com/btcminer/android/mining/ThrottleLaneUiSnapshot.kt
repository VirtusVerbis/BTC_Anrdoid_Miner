package com.btcminer.android.mining

/** Per-lane throttle sleeps for dashboard telemetry sheet (1 Hz snapshot from [MiningForegroundService]). */
data class ThrottleLaneUiSnapshot(
    val appliedSleepMs: Long = 0L,
    val cpuAppliedSleepMs: Long = 0L,
    val gpuAppliedSleepMs: Long = 0L,
    val batterySleepMs: Long = 0L,
    val cpuCliffSleepMs: Long = 0L,
    val cpuEarlySleepMs: Long = 0L,
    val gpuCliffSleepMs: Long = 0L,
    val gpuEarlySleepMs: Long = 0L,
    val hashrateSleepMs: Long = 0L,
    val cpuUtilSleepMs: Long = 0L,
    val cpuPackageSleepMs: Long = 0L,
    val cpuHybridAllowFull: Boolean? = null,
    val cpuHybridDeferHunt: Boolean? = null,
    val gpuHybridAllowFull: Boolean? = null,
    val gpuHybridDeferHunt: Boolean? = null,
    val gpuEarlyCoupleSkip: Boolean? = null,
)