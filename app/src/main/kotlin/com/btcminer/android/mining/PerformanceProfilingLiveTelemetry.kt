package com.btcminer.android.mining

import com.btcminer.android.util.NumberFormatUtils

/** Live phase detail blocks for profiling UI (replaced each tick, not appended). */
object PerformanceProfilingLiveTelemetry {

    fun formatPhaseDetailsBlock(
        runState: PerformanceProfilingRunState,
        miningStatus: MiningStatus,
        snapshot: DeviceTelemetryReader.Snapshot,
        cooldownTicker: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String = when (runState.status) {
        PerformanceProfilingRunStatus.WARMUP ->
            formatWarmupBlock(runState, miningStatus, snapshot, nowMs)
        PerformanceProfilingRunStatus.MEASURING ->
            formatMeasuringBlock(runState, miningStatus, snapshot, nowMs)
        PerformanceProfilingRunStatus.PREFLIGHT,
        PerformanceProfilingRunStatus.THERMAL_PAUSED,
        -> formatIdleStableBlock(cooldownTicker, miningStatus, snapshot, runState)
        PerformanceProfilingRunStatus.WAITING_STRATUM ->
            "stratum: waiting for pool connection"
        else -> ""
    }

    private fun formatMeasuringBlock(
        runState: PerformanceProfilingRunState,
        miningStatus: MiningStatus,
        snapshot: DeviceTelemetryReader.Snapshot,
        nowMs: Long,
    ): String {
        val measureSec = PerformanceProfilingConstants.MEASURE_MS / 1000
        val elapsedSec = ((nowMs - runState.measureStartedAtMs).coerceAtLeast(0L) / 1000L)
            .coerceAtMost(measureSec)
        return buildString {
            append("measure ").append(elapsedSec).append('s').append('/').append(measureSec).append('s')
            append('\n')
            append(formatStatsLine(miningStatus))
            append('\n')
            append(DeviceTelemetryReader.formatPeriodicLine(snapshot))
        }
    }

    private fun formatIdleStableBlock(
        cooldownTicker: String,
        miningStatus: MiningStatus,
        snapshot: DeviceTelemetryReader.Snapshot,
        runState: PerformanceProfilingRunState,
    ): String = buildString {
        if (cooldownTicker.isNotBlank()) {
            append(cooldownTicker)
        } else {
            val need = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
            append("stable ${runState.stableInRangeTicks}/$need")
        }
        if (miningStatus.state == MiningStatus.State.Mining) {
            append('\n')
            append(formatStatsLine(miningStatus))
            append('\n')
            append(DeviceTelemetryReader.formatPeriodicLine(snapshot))
        }
    }

    fun formatWarmupBlock(
        runState: PerformanceProfilingRunState,
        miningStatus: MiningStatus,
        snapshot: DeviceTelemetryReader.Snapshot,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        if (runState.status != PerformanceProfilingRunStatus.WARMUP) return ""
        val warmupSec = PerformanceProfilingConstants.WARMUP_MS / 1000
        val elapsedSec = ((nowMs - runState.warmupStartedAtMs).coerceAtLeast(0L) / 1000L)
            .coerceAtMost(warmupSec)
        return buildString {
            append("warmup ").append(elapsedSec).append('s').append('/').append(warmupSec).append('s')
            append('\n')
            append(formatStatsLine(miningStatus))
            append('\n')
            append(DeviceTelemetryReader.formatPeriodicLine(snapshot))
        }
    }

    fun formatStatsLine(status: MiningStatus): String {
        val cpu = NumberFormatUtils.formatHashrateWithSpaces(status.hashrateHs.coerceAtLeast(0.0))
        val gpu = NumberFormatUtils.formatHashrateWithSpaces(status.gpuHashrateHs.coerceAtLeast(0.0))
        return "Stats: CPU $cpu GPU $gpu H/s"
    }
}