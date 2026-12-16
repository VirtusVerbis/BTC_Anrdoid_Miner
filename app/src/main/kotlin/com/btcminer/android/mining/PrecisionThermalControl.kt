package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import kotlin.math.abs
import kotlin.math.sin

/**
 * Fast-sensor precision thermal auto-tune: PI regulation + hashrate hill-climb + optional sine ESC.
 */
object PrecisionThermalControl {

    data class State(
        val throttleSleepMs: Long = 0L,
        val direction: Int = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE,
        val atMaxStreak: Int = 0,
        val filteredCliffTempC: Double? = null,
        val piIntegral: Double = 0.0,
        val lastErrorC: Double = 0.0,
        val escBiasMs: Long = 0L,
        val escPhaseRad: Double = 0.0,
        val escAmplitudeMs: Long = MiningConfig.PRECISION_ESC_AMPLITUDE_INITIAL_MS,
        val lastBaselineSleepMs: Long = 0L,
        val settledStreakSec: Int = 0,
        val hillClimbLastHs: Double = 0.0,
        val hillClimbCooldownSec: Int = 0,
        val escHsBuffer: DoubleArray = DoubleArray(MiningConfig.PRECISION_ESC_BUFFER_SIZE),
        val escSinBuffer: DoubleArray = DoubleArray(MiningConfig.PRECISION_ESC_BUFFER_SIZE),
        val escBufferLen: Int = 0,
        val escBufferIdx: Int = 0,
        val deltaC: Double = MiningConfig.PRECISION_DELTA_CPU_DEFAULT_C,
        val setpointC: Double = 0.0,
        val calibrationBundleId: String? = null,
    )

    data class Telemetry(
        val domain: ComputeThermalControl.Domain,
        val controlTempC: Double,
        val setpointC: Double,
        val deltaC: Double,
        val sleepMs: Long,
        val baselineSleepMs: Long,
        val piP: Long,
        val piI: Long,
        val piD: Long,
        val escBiasMs: Long,
        val escAmplitudeMs: Long,
        val escPhaseRad: Double,
        val domainHs: Double,
        val outerMode: String,
        val earlyBlocksOuter: Boolean,
        val atCliff: Boolean,
        val settled: Boolean,
    )

    data class StepResult(
        val state: State,
        val sleepForEngineMs: Long,
        val throttleState: ComputeThermalControl.ThermalThrottleState,
        val telemetry: Telemetry,
    )

    fun step(
        domain: ComputeThermalControl.Domain,
        tempC: Double,
        userMaxC: Int,
        setpoint: PrecisionThermalSetpoint.Resolved,
        domainHs: Double,
        earlySleepMs: Long,
        previous: State,
        tuning: ComputeThermalControl.ThermalTuningConstants = ComputeThermalControl.ThermalTuningConstants.Default,
        hybrid: ComputeHybridCliffGate.Context? = null,
    ): StepResult {
        val cliffBase = ComputeThermalControl.ThermalThrottleState(
            throttleSleepMs = previous.throttleSleepMs,
            direction = previous.direction,
            atMaxStreak = previous.atMaxStreak,
            filteredCliffTempC = previous.filteredCliffTempC,
        )
        val cliff = ComputeThermalControl.stepCliffAtMax(
            tempC = tempC,
            userMaxC = userMaxC,
            previous = cliffBase,
            tuning = tuning,
            hybrid = hybrid,
        )
        if (cliff != null) {
            val next = previous.copy(
                throttleSleepMs = cliff.throttleSleepMs,
                direction = cliff.direction,
                atMaxStreak = cliff.atMaxStreak,
                setpointC = setpoint.setpointC,
                deltaC = setpoint.deltaC,
                calibrationBundleId = setpoint.calibrationBundleId,
                settledStreakSec = 0,
                lastBaselineSleepMs = cliff.throttleSleepMs,
            )
            val throttleState = ComputeThermalControl.ThermalThrottleState(
                throttleSleepMs = cliff.throttleSleepMs,
                direction = cliff.direction,
                lastThrottleActive = cliff.lastThrottleActive,
                atMaxStreak = cliff.atMaxStreak,
                filteredCliffTempC = previous.filteredCliffTempC,
            )
            val telem = buildTelemetry(
                domain, tempC, setpoint, cliff.sleepForEngineMs, cliff.throttleSleepMs,
                0L, 0L, 0L, previous.escBiasMs, previous.escAmplitudeMs, previous.escPhaseRad,
                domainHs, "CLIFF", earlySleepMs > MiningConfig.PRECISION_EARLY_SLEEP_OUTER_BLOCK_MS,
                atCliff = true, settled = false,
            )
            return StepResult(next, cliff.sleepForEngineMs, throttleState, telem)
        }

        val error = tempC - setpoint.setpointC
        val pTerm = MiningConfig.PRECISION_PI_KP_MS_PER_C * error
        var integral = previous.piIntegral + MiningConfig.PRECISION_PI_KI_MS_PER_C * error
        val dTerm = MiningConfig.PRECISION_PI_KD_MS_PER_C * (error - previous.lastErrorC)
        val sleepMax = tuning.sleepMaxMs.toDouble()
        if (previous.throttleSleepMs <= 0L && error < 0) {
            integral = integral.coerceAtMost(0.0)
        }
        if (previous.throttleSleepMs >= sleepMax && error > 0) {
            integral = integral.coerceAtLeast(0.0)
        }
        var baselineSleep = (previous.lastBaselineSleepMs + pTerm + integral + dTerm)
            .coerceIn(0.0, sleepMax)
            .toLong()

        val earlyBlocks = earlySleepMs >= MiningConfig.PRECISION_EARLY_SLEEP_OUTER_BLOCK_MS
        var outerMode = "PI"
        var escBias = previous.escBiasMs
        var escAmp = previous.escAmplitudeMs
        var escPhase = previous.escPhaseRad
        var escBufferLen = previous.escBufferLen
        var escBufferIdx = previous.escBufferIdx
        val escHsBuf = previous.escHsBuffer.copyOf()
        val escSinBuf = previous.escSinBuffer.copyOf()
        var hillCooldown = (previous.hillClimbCooldownSec - 1).coerceAtLeast(0)
        var hillLastHs = previous.hillClimbLastHs

        if (!earlyBlocks && hybrid?.deferHuntBandRamp != true) {
            when {
                tempC < setpoint.setpointC - MiningConfig.PRECISION_OUTER_MARGIN_C -> {
                    outerMode = "HILL"
                    if (hillCooldown == 0) {
                        val trialSleep = (baselineSleep - MiningConfig.PRECISION_HILL_CLIMB_STEP_MS).coerceAtLeast(0L)
                        if (trialSleep < baselineSleep && domainHs > hillLastHs * 1.001) {
                            baselineSleep = trialSleep
                            hillLastHs = domainHs
                            hillCooldown = 5
                        } else if (domainHs > 0) {
                            hillLastHs = domainHs
                        }
                    }
                }
                tempC < userMaxC - 0.5 -> {
                    outerMode = "ESC"
                    escPhase += MiningConfig.PRECISION_ESC_OMEGA_RAD_PER_SEC
                    val sinVal = sin(escPhase)
                    pushEscSample(escHsBuf, escSinBuf, escBufferIdx, domainHs, sinVal)
                    escBufferIdx = (escBufferIdx + 1) % MiningConfig.PRECISION_ESC_BUFFER_SIZE
                    escBufferLen = (escBufferLen + 1).coerceAtMost(MiningConfig.PRECISION_ESC_BUFFER_SIZE)
                    if (escBufferLen >= 10) {
                        var corr = 0.0
                        var sinPow = 0.0
                        for (i in 0 until escBufferLen) {
                            corr += escHsBuf[i] * escSinBuf[i]
                            sinPow += escSinBuf[i] * escSinBuf[i]
                        }
                        if (sinPow > 1e-6) {
                            val grad = corr / sinPow
                            if (abs(grad) > 1e-9) {
                                val step = if (grad > 0) {
                                    -MiningConfig.PRECISION_ESC_GRAD_STEP_MS
                                } else {
                                    MiningConfig.PRECISION_ESC_GRAD_STEP_MS
                                }
                                escBias = (escBias + step).coerceIn(-tuning.sleepMaxMs / 4, tuning.sleepMaxMs / 4)
                            }
                        }
                    }
                    if (abs(tempC - setpoint.setpointC) < 0.5) {
                        escAmp = (escAmp * 0.95).toLong().coerceAtLeast(MiningConfig.PRECISION_ESC_AMPLITUDE_MIN_MS)
                    }
                }
            }
        } else {
            outerMode = if (earlyBlocks) "EARLY" else "HYBRID"
        }

        val dither = if (outerMode == "ESC") {
            (escBias + escAmp * sin(escPhase)).toLong()
        } else {
            escBias
        }
        var sleepMs = (baselineSleep + dither).coerceIn(0L, tuning.sleepMaxMs)
        if (hybrid?.deferHuntBandRamp == true && sleepMs > previous.throttleSleepMs) {
            sleepMs = previous.throttleSleepMs
        }

        val deltaSleep = abs(sleepMs - previous.throttleSleepMs)
        val inTempBand = abs(error) <= 1.0
        val settledStreak = if (
            deltaSleep < MiningConfig.PRECISION_SETTLED_SLEEP_DELTA_MS &&
            inTempBand &&
            !earlyBlocks
        ) {
            previous.settledStreakSec + 1
        } else {
            0
        }
        val direction = when {
            sleepMs > previous.throttleSleepMs ->
                MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING
            sleepMs < previous.throttleSleepMs ->
                MiningForegroundService.AUTO_TUNING_DIRECTION_DECREASING
            else -> MiningForegroundService.AUTO_TUNING_DIRECTION_NONE
        }

        val next = State(
            throttleSleepMs = sleepMs,
            direction = direction,
            atMaxStreak = 0,
            filteredCliffTempC = previous.filteredCliffTempC,
            piIntegral = integral,
            lastErrorC = error,
            escBiasMs = escBias,
            escPhaseRad = escPhase,
            escAmplitudeMs = escAmp,
            lastBaselineSleepMs = baselineSleep,
            settledStreakSec = settledStreak,
            hillClimbLastHs = hillLastHs,
            hillClimbCooldownSec = hillCooldown,
            escHsBuffer = escHsBuf,
            escSinBuffer = escSinBuf,
            escBufferLen = escBufferLen,
            escBufferIdx = escBufferIdx,
            deltaC = setpoint.deltaC,
            setpointC = setpoint.setpointC,
            calibrationBundleId = setpoint.calibrationBundleId,
        )
        val throttleState = ComputeThermalControl.ThermalThrottleState(
            throttleSleepMs = sleepMs,
            direction = direction,
            lastThrottleActive = sleepMs > 0,
            atMaxStreak = 0,
            filteredCliffTempC = previous.filteredCliffTempC,
        )
        val settled = settledStreak >= MiningConfig.PRECISION_SETTLED_STREAK_SEC
        val telem = buildTelemetry(
            domain, tempC, setpoint, sleepMs, baselineSleep,
            pTerm.toLong(), integral.toLong(), dTerm.toLong(),
            escBias, escAmp, escPhase, domainHs, outerMode, earlyBlocks,
            atCliff = false, settled = settled,
        )
        return StepResult(next, sleepMs, throttleState, telem)
    }

    fun thermalStateFromPrecision(state: State): ComputeThermalControl.ThermalThrottleState =
        ComputeThermalControl.ThermalThrottleState(
            throttleSleepMs = state.throttleSleepMs,
            direction = state.direction,
            lastThrottleActive = state.throttleSleepMs > 0,
            atMaxStreak = state.atMaxStreak,
            filteredCliffTempC = state.filteredCliffTempC,
        )

    private fun pushEscSample(
        hsBuf: DoubleArray,
        sinBuf: DoubleArray,
        idx: Int,
        hs: Double,
        sinVal: Double,
    ) {
        hsBuf[idx] = hs
        sinBuf[idx] = sinVal
    }

    private fun buildTelemetry(
        domain: ComputeThermalControl.Domain,
        controlTempC: Double,
        setpoint: PrecisionThermalSetpoint.Resolved,
        sleepMs: Long,
        baselineSleepMs: Long,
        piP: Long,
        piI: Long,
        piD: Long,
        escBiasMs: Long,
        escAmplitudeMs: Long,
        escPhaseRad: Double,
        domainHs: Double,
        outerMode: String,
        earlyBlocksOuter: Boolean,
        atCliff: Boolean,
        settled: Boolean,
    ): Telemetry = Telemetry(
        domain = domain,
        controlTempC = controlTempC,
        setpointC = setpoint.setpointC,
        deltaC = setpoint.deltaC,
        sleepMs = sleepMs,
        baselineSleepMs = baselineSleepMs,
        piP = piP,
        piI = piI,
        piD = piD,
        escBiasMs = escBiasMs,
        escAmplitudeMs = escAmplitudeMs,
        escPhaseRad = escPhaseRad,
        domainHs = domainHs,
        outerMode = outerMode,
        earlyBlocksOuter = earlyBlocksOuter,
        atCliff = atCliff,
        settled = settled,
    )

    fun formatLogLine(telem: Telemetry, fingerprintShort: String): String {
        val d = telem.domain.name
        return "domain=$d T=${"%.1f".format(telem.controlTempC)} set=${"%.1f".format(telem.setpointC)} " +
            "d=${"%.1f".format(telem.deltaC)} sleep=${telem.sleepMs} u0=${telem.baselineSleepMs} " +
            "pi=${telem.piP},${telem.piI},${telem.piD} esc=${telem.escBiasMs},A=${telem.escAmplitudeMs}," +
            "ph=${"%.2f".format(telem.escPhaseRad)} hs=${"%.3e".format(telem.domainHs)} outer=${telem.outerMode} " +
            "flags=early=${if (telem.earlyBlocksOuter) 1 else 0},cliff=${if (telem.atCliff) 1 else 0}," +
            "settled=${if (telem.settled) 1 else 0} learn=fp=$fingerprintShort"
    }
}