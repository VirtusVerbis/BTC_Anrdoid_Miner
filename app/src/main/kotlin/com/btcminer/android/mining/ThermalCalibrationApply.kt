package com.btcminer.android.mining

/**
 * Resolves persisted caps after thermal calibration Apply (GPU never lowered via Apply).
 */
object ThermalCalibrationApply {

    fun resolveGpuMaxAfterApply(currentGpuMaxC: Int, recommendedGpuMaxC: Int): Int =
        maxOf(currentGpuMaxC, recommendedGpuMaxC)
}