package com.btcminer.android.mining

import com.btcminer.android.AppLog
import com.btcminer.android.config.MiningConfig

/**
 * Phase 1 log decomposition for [ComputeEarlyWarning] vs cliff/precision lanes.
 * Tag: ThermalEarly
 */
object ThermalEarlyDiagnostics {

    private const val LOG_TAG = "ThermalEarly"
    private const val HEARTBEAT_MS = 10_000L

    data class Snapshot(
        val domain: String,
        val rawSleepMs: Long,
        val effectiveSleepMs: Long,
        val precursorSleepMs: Long,
        val osCapSleepMs: Long,
        val outlierFullCliff: Boolean,
        val precursorActive: Boolean,
        val cliffTempC: Double,
        val top3MeanC: Double,
        val cliffSleepMs: Long,
    )

    class RateState {
        var lastCpuSignature: String? = null
        var lastGpuSignature: String? = null
        var lastCpuHeartbeatMs: Long = 0L
        var lastGpuHeartbeatMs: Long = 0L
    }

    fun snapshotFromStep(
        domain: String,
        step: ComputeEarlyWarning.StepResult,
        effectiveSleepMs: Long,
        cliffTempC: Double,
        top3MeanC: Double,
        cliffSleepMs: Long,
    ): Snapshot = Snapshot(
        domain = domain,
        rawSleepMs = step.sleepMs,
        effectiveSleepMs = effectiveSleepMs,
        precursorSleepMs = step.state.precursorSleepMs,
        osCapSleepMs = step.state.osCapSleepMs,
        outlierFullCliff = step.outlierFullCliff,
        precursorActive = step.precursorActive,
        cliffTempC = cliffTempC,
        top3MeanC = top3MeanC,
        cliffSleepMs = cliffSleepMs,
    )

    fun signature(snapshot: Snapshot): String = buildString {
        append(snapshot.domain)
        append('|').append(snapshot.rawSleepMs)
        append('|').append(snapshot.effectiveSleepMs)
        append('|').append(snapshot.precursorSleepMs)
        append('|').append(snapshot.osCapSleepMs)
        append('|').append(snapshot.outlierFullCliff)
        append('|').append(snapshot.precursorActive)
        append('|').append("%.1f".format(snapshot.cliffTempC))
        append('|').append("%.1f".format(snapshot.top3MeanC))
        append('|').append(snapshot.cliffSleepMs)
    }

    fun formatLogLine(snapshot: Snapshot): String {
        val block = snapshot.rawSleepMs >= MiningConfig.PRECISION_EARLY_SLEEP_OUTER_BLOCK_MS
        return "domain=${snapshot.domain} raw=${snapshot.rawSleepMs} eff=${snapshot.effectiveSleepMs} " +
            "precursor=${snapshot.precursorSleepMs} osCap=${snapshot.osCapSleepMs} " +
            "outlierFull=${if (snapshot.outlierFullCliff) 1 else 0} " +
            "precursorActive=${if (snapshot.precursorActive) 1 else 0} " +
            "cliffTemp=${"%.1f".format(snapshot.cliffTempC)} top3=${"%.1f".format(snapshot.top3MeanC)} " +
            "cliffSleep=${snapshot.cliffSleepMs} precisionRawEarlyBlock=${if (block) 1 else 0}"
    }

    fun maybeLog(snapshot: Snapshot, state: RateState) {
        val sig = signature(snapshot)
        val now = System.currentTimeMillis()
        val isCpu = snapshot.domain == "CPU"
        val lastSig = if (isCpu) state.lastCpuSignature else state.lastGpuSignature
        val lastHb = if (isCpu) state.lastCpuHeartbeatMs else state.lastGpuHeartbeatMs
        val active = snapshot.effectiveSleepMs > 0L || snapshot.rawSleepMs > 0L || snapshot.outlierFullCliff
        val changed = sig != lastSig
        val heartbeat = active && now - lastHb >= HEARTBEAT_MS
        if (!changed && !heartbeat) return
        if (isCpu) {
            state.lastCpuSignature = sig
            if (heartbeat) state.lastCpuHeartbeatMs = now
        } else {
            state.lastGpuSignature = sig
            if (heartbeat) state.lastGpuHeartbeatMs = now
        }
        AppLog.d(LOG_TAG) { formatLogLine(snapshot) }
    }
}