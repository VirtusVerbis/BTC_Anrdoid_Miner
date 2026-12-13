package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig

/**
 * Hybrid thermal v1: defer full cliff sleep until session time and/or OS MHz stress,
 * and defer temp-only hunt ramp while cur/max is still healthy early in session.
 */
object ComputeHybridCliffGate {

    data class SessionState(
        val baselineMaxKhz: Long? = null,
        val baselinePolicy6CurKhz: Long? = null,
        val maxDropSustainTicks: Int = 0,
        val curLowSustainTicks: Int = 0,
    )

    /** Inputs for [stepThermalThrottle] when CPU/GPU auto-tune hybrid is active. */
    data class Context(
        val allowsFullCliffThrottle: Boolean,
        val deferHuntBandRamp: Boolean,
    )

    data class CpuMhzSample(
        val aggregateMaxKhz: Long?,
        val policy6CurKhz: Long?,
        val policy6MaxKhz: Long?,
    )

    data class GpuMhzSample(
        val curHz: Long?,
        val maxHz: Long?,
    )

    fun tickCpu(
        previous: SessionState,
        sample: CpuMhzSample,
        sessionElapsedMs: Long,
    ): SessionState = tickInternal(
        previous = previous,
        maxKhz = sample.aggregateMaxKhz,
        curKhz = sample.policy6CurKhz,
        sessionElapsedMs = sessionElapsedMs,
    )

    fun tickGpu(
        previous: SessionState,
        sample: GpuMhzSample,
        sessionElapsedMs: Long,
    ): SessionState {
        val maxKhz = sample.maxHz?.let { it / 1000L }
        val curKhz = sample.curHz?.let { it / 1000L }
        return tickInternal(previous, maxKhz, curKhz, sessionElapsedMs)
    }

    private fun tickInternal(
        previous: SessionState,
        maxKhz: Long?,
        curKhz: Long?,
        sessionElapsedMs: Long,
    ): SessionState {
        var baselineMax = previous.baselineMaxKhz
        var baselineCur = previous.baselinePolicy6CurKhz
        if (sessionElapsedMs <= MiningConfig.COMPUTE_HYBRID_BASELINE_MS) {
            if (maxKhz != null) {
                baselineMax = if (baselineMax == null) maxKhz else maxOf(baselineMax, maxKhz)
            }
            if (curKhz != null) {
                baselineCur = if (baselineCur == null) curKhz else maxOf(baselineCur, curKhz)
            }
        }
        var maxDrop = previous.maxDropSustainTicks
        var curLow = previous.curLowSustainTicks
        val baseMax = baselineMax
        if (baseMax != null && maxKhz != null && sessionElapsedMs > MiningConfig.COMPUTE_HYBRID_BASELINE_MS) {
            val threshold = (baseMax * (1.0 - MiningConfig.COMPUTE_HYBRID_MAX_DROP_FRACTION)).toLong()
            if (maxKhz <= threshold) {
                maxDrop++
            } else {
                maxDrop = 0
            }
        }
        val baseCur = baselineCur
        if (baseCur != null && curKhz != null && sessionElapsedMs > MiningConfig.COMPUTE_HYBRID_BASELINE_MS) {
            val threshold = (baseCur * MiningConfig.COMPUTE_HYBRID_CUR_LOW_RATIO).toLong()
            if (curKhz <= threshold) {
                curLow++
            } else {
                curLow = 0
            }
        }
        return SessionState(
            baselineMaxKhz = baselineMax,
            baselinePolicy6CurKhz = baselineCur,
            maxDropSustainTicks = maxDrop,
            curLowSustainTicks = curLow,
        )
    }

    fun contextForCpu(
        state: SessionState,
        sample: CpuMhzSample,
        sessionElapsedMs: Long,
    ): Context = buildContext(state, sample.aggregateMaxKhz, sample.policy6CurKhz, sample.policy6MaxKhz, sessionElapsedMs)

    fun contextForGpu(
        state: SessionState,
        sample: GpuMhzSample,
        sessionElapsedMs: Long,
    ): Context {
        val maxKhz = sample.maxHz?.let { it / 1000L }
        val curKhz = sample.curHz?.let { it / 1000L }
        return buildContext(state, maxKhz, curKhz, maxKhz, sessionElapsedMs)
    }

    private fun buildContext(
        state: SessionState,
        maxKhz: Long?,
        curKhz: Long?,
        domainMaxKhz: Long?,
        sessionElapsedMs: Long,
    ): Context {
        val allowsFull = allowsFullCliffThrottle(state, sessionElapsedMs)
        val ratio = curMaxRatio(curKhz, domainMaxKhz ?: maxKhz)
        val deferHunt = sessionElapsedMs < MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS &&
            ratio != null &&
            ratio >= MiningConfig.COMPUTE_HYBRID_HUNT_MIN_CUR_RATIO
        return Context(allowsFullCliffThrottle = allowsFull, deferHuntBandRamp = deferHunt)
    }

    fun allowsFullCliffThrottle(
        state: SessionState,
        sessionElapsedMs: Long,
    ): Boolean {
        if (sessionElapsedMs >= MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS) return true
        if (state.maxDropSustainTicks >= MiningConfig.COMPUTE_HYBRID_SUSTAIN_TICKS) return true
        if (state.curLowSustainTicks >= MiningConfig.COMPUTE_HYBRID_SUSTAIN_TICKS) return true
        return false
    }

    private fun curMaxRatio(curKhz: Long?, maxKhz: Long?): Double? {
        if (curKhz == null || maxKhz == null || maxKhz <= 0L) return null
        return curKhz.toDouble() / maxKhz.toDouble()
    }

    fun cpuSampleFromSnapshot(
        snap: DeviceTelemetryReader.Snapshot,
        policies: List<DeviceTelemetryReader.CpuPolicyClock>,
    ): CpuMhzSample {
        val p6 = policies.firstOrNull { it.policyId == 6 }
        return CpuMhzSample(
            aggregateMaxKhz = snap.cpuMaxKhz,
            policy6CurKhz = p6?.curKhz,
            policy6MaxKhz = p6?.maxKhz,
        )
    }
}