package com.btcminer.android.mining

import com.btcminer.android.mining.ComputeThermalControl.Domain

data class PerformanceProfilingEnvelopeTickInput(
    val batteryTempC: Double,
    val batteryTempKnown: Boolean,
    val snapshot: DeviceTelemetryReader.Snapshot,
    val cpuMiningActive: Boolean,
    val gpuMiningActive: Boolean,
)

object PerformanceProfilingEnvelope {

    /**
     * @param forUpcomingEngineStart When true (pre-start gate), apply CPU/GPU limits for the trial phase.
     * When false (during run/cool-down with engine idle), only count domains that are actively hashing.
     */
    fun tickInput(
        trial: PerformanceProfilingTrial?,
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        snapshot: DeviceTelemetryReader.Snapshot,
        forUpcomingEngineStart: Boolean = false,
    ): PerformanceProfilingEnvelopeTickInput {
        val mining = status.state == MiningStatus.State.Mining && !status.connectionLost
        val hashingCpu = mining && status.hashrateHs > 0
        val hashingGpu = mining && status.gpuAvailable && status.gpuHashrateHs > 0
        val cpuActive = when {
            forUpcomingEngineStart -> trial?.phase == PerformanceProfilingPhase.CPU
            else -> trial?.phase == PerformanceProfilingPhase.CPU && hashingCpu
        }
        val gpuActive = when {
            forUpcomingEngineStart -> trial?.phase == PerformanceProfilingPhase.GPU
            else -> trial?.phase == PerformanceProfilingPhase.GPU && hashingGpu
        }
        return PerformanceProfilingEnvelopeTickInput(
            batteryTempC = batteryTempC,
            batteryTempKnown = batteryKnown,
            snapshot = snapshot,
            cpuMiningActive = cpuActive,
            gpuMiningActive = gpuActive,
        )
    }

    fun batteryWithinPreFlight(envelope: PerformanceProfilingFrozenEnvelope, batteryTempC: Double, known: Boolean): Boolean {
        if (!known) return true
        val limit = envelope.maxBatteryTempC * PerformanceProfilingConstants.ENVELOPE_PRE_FLIGHT_FRACTION
        return batteryTempC <= limit
    }

    fun inOperatingRange(
        envelope: PerformanceProfilingFrozenEnvelope,
        input: PerformanceProfilingEnvelopeTickInput,
    ): Boolean {
        if (input.batteryTempKnown && input.batteryTempC >= envelope.maxBatteryTempC) return false
        if (input.cpuMiningActive) {
            val stats = ComputeThermalControl.domainTempStats(input.snapshot, Domain.CPU)
            if (stats != null && stats.avgC >= envelope.maxCpuTempC * PerformanceProfilingConstants.ENVELOPE_ENTER_FRACTION) {
                return false
            }
        }
        if (input.gpuMiningActive) {
            val stats = ComputeThermalControl.domainTempStats(input.snapshot, Domain.GPU)
            if (stats != null && stats.avgC >= envelope.maxGpuTempC * PerformanceProfilingConstants.ENVELOPE_ENTER_FRACTION) {
                return false
            }
        }
        return true
    }

    fun stepStableTicks(current: Int, inRange: Boolean): Int =
        if (inRange) current + 1 else 0

    fun canAutoResume(stableTicks: Int): Boolean =
        stableTicks >= PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS

    fun cliffWouldFire(
        envelope: PerformanceProfilingFrozenEnvelope,
        input: PerformanceProfilingEnvelopeTickInput,
    ): Boolean {
        if (input.batteryTempKnown && input.batteryTempC >= envelope.maxBatteryTempC) return true
        if (input.cpuMiningActive) {
            val top3 = ComputeThermalControl.top3MeanForDomain(input.snapshot, Domain.CPU)
            val stats = ComputeThermalControl.domainTempStats(input.snapshot, Domain.CPU)
            if (stats != null) {
                val cliff = ComputeThermalControl.cliffControlTempC(stats, top3)
                if (cliff >= envelope.maxCpuTempC) return true
            }
        }
        if (input.gpuMiningActive) {
            val top3 = ComputeThermalControl.top3MeanForDomain(input.snapshot, Domain.GPU)
            val stats = ComputeThermalControl.domainTempStats(input.snapshot, Domain.GPU)
            if (stats != null) {
                val cliff = ComputeThermalControl.cliffControlTempC(stats, top3)
                if (cliff >= envelope.maxGpuTempC) return true
            }
        }
        return false
    }
}