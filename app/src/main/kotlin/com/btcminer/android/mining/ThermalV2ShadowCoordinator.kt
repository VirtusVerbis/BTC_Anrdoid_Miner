package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import kotlin.math.max

/**
 * Phase 1 shadow v2 coordinator: computes rate-limited per-chunk sleep targets without applying them.
 */
object ThermalV2ShadowCoordinator {

    private const val BATT_TARGET_FRACTION = 0.95
    private const val MS_PER_C_CPU = 80L
    private const val MS_PER_C_GPU = 80L
    private const val MS_PER_C_BATT = 120L
    private const val MAX_STEP_MS_PER_TICK = 500L
    private const val OS_CAP_DROP_FRACTION = MiningConfig.COMPUTE_OS_CAP_DROP_FRACTION
    private const val GPU_CLK_STRESS_RATIO = 0.55

    enum class Binding {
        BATT,
        CPU,
        GPU,
        CPU_CLK,
        GPU_CLK,
        PACKAGE,
        NONE,
    }

    data class State(
        val uCpuMs: Long = 0L,
        val uGpuMs: Long = 0L,
        val sessionCpuMaxKhzBaseline: Long? = null,
        val sessionGpuMaxHzBaseline: Long? = null,
        val sessionStartedAtMs: Long = 0L,
    )

    data class Input(
        val nowMs: Long,
        val batteryTempC: Double,
        val maxBatteryTempC: Int,
        val cpuControlTempC: Double?,
        val gpuControlTempC: Double?,
        val cpuSetpointC: Double?,
        val gpuSetpointC: Double?,
        val cpuMaxKhz: Long?,
        val gpuCurHz: Long?,
        val gpuMaxHz: Long?,
        val dualMining: Boolean,
    )

    data class Result(
        val state: State,
        val uCpuMs: Long,
        val uGpuMs: Long,
        val binding: Binding,
        val eBattC: Double,
        val eCpuC: Double,
        val eGpuC: Double,
        val mode: String,
    )

    fun step(previous: State, input: Input): Result {
        var state = previous
        if (state.sessionStartedAtMs == 0L) {
            state = state.copy(sessionStartedAtMs = input.nowMs)
        }
        val sessionAgeMs = input.nowMs - state.sessionStartedAtMs
        if (sessionAgeMs <= MiningConfig.COMPUTE_HYBRID_BASELINE_MS) {
            if (input.cpuMaxKhz != null) {
                val b = state.sessionCpuMaxKhzBaseline
                state = state.copy(sessionCpuMaxKhzBaseline = if (b == null) input.cpuMaxKhz else max(b, input.cpuMaxKhz))
            }
            if (input.gpuMaxHz != null) {
                val b = state.sessionGpuMaxHzBaseline
                state = state.copy(sessionGpuMaxHzBaseline = if (b == null) input.gpuMaxHz else max(b, input.gpuMaxHz))
            }
        }

        val battTarget = input.maxBatteryTempC * BATT_TARGET_FRACTION
        val eBatt = input.batteryTempC - battTarget
        val eCpu = (input.cpuControlTempC ?: Double.NaN) - (input.cpuSetpointC ?: Double.NaN)
        val eGpu = (input.gpuControlTempC ?: Double.NaN) - (input.gpuSetpointC ?: Double.NaN)

        var cpuClkStress = false
        var gpuClkStress = false
        if (sessionAgeMs > MiningConfig.COMPUTE_OS_CAP_BASELINE_MS) {
            val cpuBase = state.sessionCpuMaxKhzBaseline
            if (cpuBase != null && input.cpuMaxKhz != null) {
                val threshold = (cpuBase * (1.0 - OS_CAP_DROP_FRACTION)).toLong()
                cpuClkStress = input.cpuMaxKhz <= threshold
            }
            val gpuBase = state.sessionGpuMaxHzBaseline
            if (gpuBase != null && input.gpuMaxHz != null && input.gpuMaxHz > 0L && input.gpuCurHz != null) {
                val ratio = input.gpuCurHz.toDouble() / input.gpuMaxHz.toDouble()
                gpuClkStress = ratio < GPU_CLK_STRESS_RATIO
            }
        }

        val capMs = MiningConfig.THROTTLE_ENGINE_CHUNK_CAP_MS.toLong()

        data class Candidate(val binding: Binding, val severity: Double, val targetU: Long)

        fun tempTarget(errorC: Double, msPerC: Long): Long =
            if (!errorC.isFinite() || errorC <= 0) 0L else (errorC * msPerC).toLong().coerceIn(0L, capMs)

        val candidates = mutableListOf<Candidate>()
        if (eBatt > 0) candidates.add(Candidate(Binding.BATT, eBatt * MS_PER_C_BATT.toDouble(), tempTarget(eBatt, MS_PER_C_BATT)))
        if (eCpu.isFinite() && eCpu > 0) {
            candidates.add(Candidate(Binding.CPU, eCpu * MS_PER_C_CPU.toDouble(), tempTarget(eCpu, MS_PER_C_CPU)))
        }
        if (eGpu.isFinite() && eGpu > 0) {
            candidates.add(Candidate(Binding.GPU, eGpu * MS_PER_C_GPU.toDouble(), tempTarget(eGpu, MS_PER_C_GPU)))
        }
        if (cpuClkStress) candidates.add(Candidate(Binding.CPU_CLK, capMs.toDouble(), capMs / 2))
        if (gpuClkStress) candidates.add(Candidate(Binding.GPU_CLK, capMs.toDouble(), capMs / 2))

        val winner = candidates.maxByOrNull { it.severity }
        val binding = winner?.binding ?: Binding.NONE
        val mode = when (binding) {
            Binding.BATT -> "RECOVER"
            Binding.CPU, Binding.GPU -> "HOLD"
            Binding.CPU_CLK, Binding.GPU_CLK -> "RECOVER"
            Binding.PACKAGE -> "HOLD"
            Binding.NONE -> "HUNT"
        }

        var targetCpu = when (binding) {
            Binding.BATT -> winner!!.targetU
            Binding.CPU -> winner!!.targetU
            Binding.CPU_CLK -> winner!!.targetU
            Binding.GPU_CLK -> if (input.dualMining) winner!!.targetU / 2 else 0L
            Binding.GPU -> 0L
            else -> 0L
        }
        var targetGpu = when (binding) {
            Binding.BATT -> winner!!.targetU
            Binding.GPU -> winner!!.targetU
            Binding.GPU_CLK -> winner!!.targetU
            Binding.CPU_CLK -> if (input.dualMining) winner!!.targetU / 2 else 0L
            Binding.CPU -> 0L
            else -> 0L
        }

        if (binding == Binding.BATT && input.dualMining) {
            val floor = winner!!.targetU
            targetCpu = max(targetCpu, floor)
            targetGpu = max(targetGpu, floor)
        }

        val uCpu = rateLimit(previous.uCpuMs, targetCpu)
        val uGpu = rateLimit(previous.uGpuMs, targetGpu)
        val next = state.copy(uCpuMs = uCpu, uGpuMs = uGpu)

        return Result(
            state = next,
            uCpuMs = uCpu,
            uGpuMs = uGpu,
            binding = binding,
            eBattC = eBatt,
            eCpuC = if (eCpu.isFinite()) eCpu else 0.0,
            eGpuC = if (eGpu.isFinite()) eGpu else 0.0,
            mode = mode,
        )
    }

    private fun rateLimit(current: Long, target: Long): Long {
        val delta = target - current
        val step = delta.coerceIn(-MAX_STEP_MS_PER_TICK, MAX_STEP_MS_PER_TICK)
        return (current + step).coerceIn(0L, MiningConfig.THROTTLE_ENGINE_CHUNK_CAP_MS.toLong())
    }

    fun formatLogLine(
        result: Result,
        cpuApplyMs: Long,
        gpuApplyMs: Long,
        batteryTempC: Double,
        hsCpu: Double,
        hsGpu: Double,
        gpuCurHz: Long?,
        gpuMaxHz: Long?,
    ): String {
        val clk = if (gpuMaxHz != null && gpuMaxHz > 0L && gpuCurHz != null) {
            "%.3f".format(gpuCurHz.toDouble() / gpuMaxHz.toDouble())
        } else {
            "na"
        }
        return "binding=${result.binding.name.lowercase()} mode=${result.mode} " +
            "uCpu=${result.uCpuMs} uGpu=${result.uGpuMs} cpuApply=$cpuApplyMs gpuApply=$gpuApplyMs " +
            "eBatt=${"%.2f".format(result.eBattC)} eCpu=${"%.2f".format(result.eCpuC)} " +
            "eGpu=${"%.2f".format(result.eGpuC)} battC=${"%.1f".format(batteryTempC)} " +
            "hsCpu=${"%.3e".format(hsCpu)} hsGpu=${"%.3e".format(hsGpu)} gpuClkRatio=$clk"
    }

    fun formatContextLine(
        batteryTempC: Double,
        cpuControlTempC: Double?,
        gpuControlTempC: Double?,
        cpuSetpointC: Double?,
        gpuSetpointC: Double?,
        cpuPrecisionSleepMs: Long?,
        gpuPrecisionSleepMs: Long?,
        cpuOuter: String?,
        gpuOuter: String?,
    ): String = buildString {
        append("context battC=${"%.1f".format(batteryTempC)}")
        cpuControlTempC?.let { append(" cpuT=${"%.1f".format(it)}") }
        gpuControlTempC?.let { append(" gpuT=${"%.1f".format(it)}") }
        cpuSetpointC?.let { append(" cpuSet=${"%.1f".format(it)}") }
        gpuSetpointC?.let { append(" gpuSet=${"%.1f".format(it)}") }
        cpuPrecisionSleepMs?.let { append(" cpuPrecSleep=$it") }
        gpuPrecisionSleepMs?.let { append(" gpuPrecSleep=$it") }
        cpuOuter?.let { append(" cpuOuter=$it") }
        gpuOuter?.let { append(" gpuOuter=$it") }
    }
}