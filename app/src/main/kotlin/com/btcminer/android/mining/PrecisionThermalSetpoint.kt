package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import kotlin.math.max
import kotlin.math.min

/** Resolves PI setpoint (°C) and margin δ below user max slider. */
object PrecisionThermalSetpoint {

    data class Resolved(
        val setpointC: Double,
        val deltaC: Double,
        val calibrationBundleId: String?,
    )

    fun resolve(
        domain: ComputeThermalControl.Domain,
        userMaxC: Int,
        summary: ThermalCalibrationSummary?,
    ): Resolved {
        val userMax = userMaxC.toDouble()
        val defaultDelta = when (domain) {
            ComputeThermalControl.Domain.CPU -> MiningConfig.PRECISION_DELTA_CPU_DEFAULT_C
            ComputeThermalControl.Domain.GPU -> MiningConfig.PRECISION_DELTA_GPU_DEFAULT_C
        }
        val deltaMax = when (domain) {
            ComputeThermalControl.Domain.CPU -> MiningConfig.PRECISION_DELTA_MAX_CPU_C
            ComputeThermalControl.Domain.GPU -> MiningConfig.PRECISION_DELTA_MAX_GPU_C
        }
        val (spread, tail, bundleId) = when (domain) {
            ComputeThermalControl.Domain.CPU -> {
                val spread = summary?.cpuSpreadControlC?.takeIf { it.isFinite() } ?: Double.NaN
                val tail = spreadTail(summary?.cpuP95ControlC, summary?.cpuMaxControlC)
                Triple(spread, tail, summary?.bundleId)
            }
            ComputeThermalControl.Domain.GPU -> {
                val spread = summary?.gpuSpreadControlC?.takeIf { it.isFinite() } ?: Double.NaN
                val tail = spreadTail(summary?.gpuP95ControlC, summary?.gpuMaxControlC)
                Triple(spread, tail, summary?.bundleId)
            }
        }
        val delta = if (spread.isFinite()) {
            val raw = MiningConfig.PRECISION_DELTA_BASE_C +
                MiningConfig.PRECISION_DELTA_K_SPREAD * spread +
                MiningConfig.PRECISION_DELTA_K_TAIL * if (tail.isFinite()) tail else 0.0
            raw.coerceIn(MiningConfig.PRECISION_DELTA_MIN_C, deltaMax)
        } else {
            defaultDelta
        }
        val setpoint = clampSetpoint(userMax, delta)
        return Resolved(setpointC = setpoint, deltaC = delta, calibrationBundleId = bundleId)
    }

    fun clampSetpoint(userMaxC: Double, deltaC: Double): Double {
        val minSet = userMaxC * MiningConfig.PRECISION_SETPOINT_MIN_RATIO
        val maxSet = userMaxC - MiningConfig.PRECISION_SETPOINT_MAX_BELOW_MAX_C
        return (userMaxC - deltaC).coerceIn(minSet, max(maxSet, minSet))
    }

    private fun spreadTail(p95: Double?, max: Double?): Double {
        if (p95 == null || max == null || !p95.isFinite() || !max.isFinite()) return Double.NaN
        return (max - p95).coerceAtLeast(0.0)
    }
}