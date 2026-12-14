package com.btcminer.android.mining

import com.btcminer.android.util.NumberFormatUtils

/** Live text blocks mirroring Mining log lines during profiling warm-up. */
object PerformanceProfilingLiveTelemetry {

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