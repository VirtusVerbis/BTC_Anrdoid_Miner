package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import kotlin.math.max

/**
 * Unified thermal v2: battery-first hysteresis, conditional guardrails, rate-limited per actuator.
 * Used for both telemetry and throttle apply when [MiningConfig.unifiedThermalControlV2] is on.
 */
object ThermalV2Coordinator {

    private const val MS_PER_C_CPU = 80L
    private const val MS_PER_C_GPU = 80L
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

    data class LaneTargetsMs(
        val batt: Long = 0L,
        val cpuTemp: Long = 0L,
        val gpuTemp: Long = 0L,
        val cpuClk: Long = 0L,
        val gpuClk: Long = 0L,
    )

    data class State(
        val uCpuMs: Long = 0L,
        val uGpuMs: Long = 0L,
        val battLaneSleepMs: Long = 0L,
        val lastBatteryTempC: Double? = null,
        val lastBatterySampleMs: Long = 0L,
        val sessionCpuMaxKhzBaseline: Long? = null,
        val sessionGpuMaxHzBaseline: Long? = null,
        val sessionStartedAtMs: Long = 0L,
    )

    data class Input(
        val nowMs: Long,
        val batteryTempC: Double,
        val batteryKnown: Boolean = true,
        val maxBatteryTempC: Int,
        val chunkCapMs: Long,
        val cpuControlTempC: Double?,
        val gpuControlTempC: Double?,
        val cpuSetpointC: Double?,
        val gpuSetpointC: Double?,
        val cpuMaxKhz: Long?,
        val gpuCurHz: Long?,
        val gpuMaxHz: Long?,
        val dualMining: Boolean,
        /** Precision sleep + folded early (ms) added into CPU temp lane via max(). */
        val cpuExtraTempMs: Long = 0L,
        /** Precision sleep (ms) added into GPU temp lane via max(). */
        val gpuExtraTempMs: Long = 0L,
    )

    data class Result(
        val state: State,
        val uCpuMs: Long,
        val uGpuMs: Long,
        /** @deprecated log field; use [domCpu] / [domGpu]. Kept as [domCpu] for heartbeat signatures. */
        val binding: Binding,
        val domCpu: Binding,
        val domGpu: Binding,
        val laneTargets: LaneTargetsMs,
        val eBattC: Double,
        val eCpuC: Double,
        val eGpuC: Double,
        val mode: String,
        val guardrailsActive: Boolean,
    )

    fun step(previous: State, input: Input): Result {
        var state = previous
        if (state.sessionStartedAtMs == 0L) {
            state = state.copy(sessionStartedAtMs = input.nowMs)
        }
        val capMs = input.chunkCapMs.coerceAtLeast(1L)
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

        val battC = if (input.batteryKnown) input.batteryTempC else Double.NaN
        val riseCPerMin = ThermalV2BatteryHysteresis.batteryRiseCPerMin(
            state.lastBatteryTempC,
            state.lastBatterySampleMs,
            input.nowMs,
            battC,
        )
        val batteryRisingFast = riseCPerMin >= ThermalV2BatteryHysteresis.GUARDRAIL_RISE_C_PER_MIN
        val battLane = if (input.batteryKnown) {
            ThermalV2BatteryHysteresis.stepSleepMs(
                state.battLaneSleepMs,
                battC,
                input.maxBatteryTempC,
                capMs,
            )
        } else {
            0L
        }
        state = state.copy(
            battLaneSleepMs = battLane,
            lastBatteryTempC = if (input.batteryKnown && battC.isFinite()) battC else state.lastBatteryTempC,
            lastBatterySampleMs = if (input.batteryKnown) input.nowMs else state.lastBatterySampleMs,
        )
        val uBatt = battLane

        val targetHi = input.maxBatteryTempC * ThermalV2BatteryHysteresis.TARGET_HI_RATIO
        val eBatt = if (battC.isFinite()) battC - targetHi else 0.0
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

        val clkLaneMs = capMs / 2

        fun tempTarget(errorC: Double, msPerC: Long): Long =
            if (!errorC.isFinite() || errorC <= 0) 0L else (errorC * msPerC).toLong().coerceIn(0L, capMs)
        val uCpuTemp = max(tempTarget(eCpu, MS_PER_C_CPU), input.cpuExtraTempMs.coerceIn(0L, capMs))
        val uGpuTemp = max(tempTarget(eGpu, MS_PER_C_GPU), input.gpuExtraTempMs.coerceIn(0L, capMs))
        val uCpuClk = if (cpuClkStress) clkLaneMs else 0L
        val uGpuClkTelemetry = if (gpuClkStress) clkLaneMs else 0L

        val lanes = LaneTargetsMs(
            batt = uBatt,
            cpuTemp = uCpuTemp,
            gpuTemp = uGpuTemp,
            cpuClk = uCpuClk,
            gpuClk = uGpuClkTelemetry,
        )

        val guardrails = ThermalV2BatteryHysteresis.guardrailsActive(battC, input.maxBatteryTempC, batteryRisingFast)

        val gpuClkHalf = if (guardrails && input.dualMining && uCpuClk > 0L) uCpuClk / 2 else 0L
        val uGpuClkApply = 0L

        val targetCpu = if (guardrails) {
            maxOf(uBatt, uCpuTemp, uCpuClk, gpuClkHalf)
        } else {
            uBatt
        }
        val targetGpu = if (guardrails) {
            maxOf(uBatt, uGpuTemp, uGpuClkApply, gpuClkHalf)
        } else {
            uBatt
        }

        val uCpu = rateLimit(previous.uCpuMs, targetCpu, capMs)
        val uGpu = rateLimit(previous.uGpuMs, targetGpu, capMs)
        val next = state.copy(uCpuMs = uCpu, uGpuMs = uGpu)

        val domCpu = dominantBinding(
            uBatt to Binding.BATT,
            (if (guardrails) uCpuTemp else 0L) to Binding.CPU,
            (if (guardrails) uCpuClk else 0L) to Binding.CPU_CLK,
            (if (guardrails) gpuClkHalf else 0L) to Binding.GPU_CLK,
        )
        val domGpu = dominantBinding(
            uBatt to Binding.BATT,
            (if (guardrails) uGpuTemp else 0L) to Binding.GPU,
            uGpuClkApply to Binding.GPU_CLK,
            (if (guardrails) gpuClkHalf else 0L) to Binding.CPU_CLK,
        )
        val mode = ThermalV2BatteryHysteresis.sessionMode(battC, input.maxBatteryTempC, uBatt)

        return Result(
            state = next,
            uCpuMs = uCpu,
            uGpuMs = uGpu,
            binding = domCpu,
            domCpu = domCpu,
            domGpu = domGpu,
            laneTargets = lanes,
            eBattC = eBatt,
            eCpuC = if (eCpu.isFinite()) eCpu else 0.0,
            eGpuC = if (eGpu.isFinite()) eGpu else 0.0,
            mode = mode,
            guardrailsActive = guardrails,
        )
    }

    private fun dominantBinding(vararg entries: Pair<Long, Binding>): Binding {
        var best = 0L
        var tag = Binding.NONE
        for ((ms, binding) in entries) {
            if (ms > best) {
                best = ms
                tag = binding
            }
        }
        return tag
    }

    private fun rateLimit(current: Long, target: Long, capMs: Long): Long {
        val delta = target - current
        val step = delta.coerceIn(-MAX_STEP_MS_PER_TICK, MAX_STEP_MS_PER_TICK)
        return (current + step).coerceIn(0L, capMs)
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
        val lt = result.laneTargets
        val clk = if (gpuMaxHz != null && gpuMaxHz > 0L && gpuCurHz != null) {
            "%.3f".format(gpuCurHz.toDouble() / gpuMaxHz.toDouble())
        } else {
            "na"
        }
        return "domCpu=${result.domCpu.name.lowercase()} domGpu=${result.domGpu.name.lowercase()} mode=${result.mode} " +
            "guard=${if (result.guardrailsActive) 1 else 0} " +
            "uCpu=${result.uCpuMs} uGpu=${result.uGpuMs} cpuApply=$cpuApplyMs gpuApply=$gpuApplyMs " +
            "uBatt=${lt.batt} uCpuTemp=${lt.cpuTemp} uGpuTemp=${lt.gpuTemp} uCpuClk=${lt.cpuClk} uGpuClk=${lt.gpuClk} " +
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