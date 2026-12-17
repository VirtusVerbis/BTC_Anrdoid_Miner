package com.btcminer.android.mining

import com.btcminer.android.AppLog
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * GPU worker observability: per-scan samples, round heartbeats, and stall hints.
 * Emitted on logcat tag [LOG_TAG] (enabled with thermal telemetry on release builds).
 */
internal object GpuScanDiagnostics {
    const val LOG_TAG = "GpuDiag"

    const val SLOW_SCAN_LOG_MS = 500L
    /** Log some fast scans so silence does not imply a hang when only slow scans hit [LOG_TAG]. */
    const val FAST_SCAN_SAMPLE_MASK = 63L
    const val HEARTBEAT_INTERVAL_MS = 5_000L
    /** JNI still in [gpuScanNoncesInto] with no completion for this long → likely fence wait / driver stall. */
    const val IN_SCAN_STALL_MS = 8_000L
    /** No scan completed for this long while the worker thread is not in JNI → likely throttle sleep or loop exit. */
    const val IDLE_STALL_MS = 15_000L

    private val scanIndex = AtomicLong(0)
    private val lastScanWallMs = AtomicLong(0)
    private val lastWorkMs = AtomicLong(0)
    private val lastStatus = AtomicLong(GpuNonceScanResult.MISS.toLong())
    private val inScan = AtomicBoolean(false)
    private val lastHeartbeatMs = AtomicLong(0)
    private val heartbeatBaselineScans = AtomicLong(0)
    private val heartbeatBaselineNonces = AtomicLong(0)

    fun resetRound() {
        scanIndex.set(0)
        lastScanWallMs.set(0)
        lastWorkMs.set(0)
        lastStatus.set(GpuNonceScanResult.MISS.toLong())
        inScan.set(false)
        lastHeartbeatMs.set(0)
        heartbeatBaselineScans.set(0)
        heartbeatBaselineNonces.set(0)
    }

    fun markScanBegin(wallMs: Long = System.currentTimeMillis()) {
        inScan.set(true)
        if (lastScanWallMs.get() == 0L) lastScanWallMs.set(wallMs)
    }

    fun markScanEnd() {
        inScan.set(false)
    }

    fun shouldLogPerScan(scanIdx: Long, workMs: Long, status: Int): Boolean {
        if (status != GpuNonceScanResult.MISS) return true
        if (workMs >= SLOW_SCAN_LOG_MS) return true
        return (scanIdx and FAST_SCAN_SAMPLE_MASK) == 0L
    }

    fun recordScanComplete(
        scanIdx: Long,
        workMs: Long,
        status: Int,
        jobId: String,
        nonceStartHex: String,
        nonceEndHex: String,
        gpuUtilPercent: Int,
        gpuIntensityDelayMs: Long,
        gpuThrottlePolicyMs: Long,
    ) {
        val wallMs = System.currentTimeMillis()
        lastScanWallMs.set(wallMs)
        lastWorkMs.set(workMs)
        lastStatus.set(status.toLong())
        markScanEnd()
        if (!shouldLogPerScan(scanIdx, workMs, status)) return
        val reason = when {
            status != GpuNonceScanResult.MISS -> "status=$status"
            workMs >= SLOW_SCAN_LOG_MS -> "slow"
            else -> "sample"
        }
        AppLog.d(LOG_TAG) {
            "scan#$scanIdx job=$jobId $nonceStartHex-$nonceEndHex workMs=$workMs status=$status reason=$reason " +
                "gpuUtil=$gpuUtilPercent% gpuIntDelayMs=$gpuIntensityDelayMs gpuThrottlePolicyMs=$gpuThrottlePolicyMs " +
                DeviceTelemetryReader.formatScanLine(workMs)
        }
    }

    fun maybeLogRoundHeartbeat(
        nowMs: Long,
        jobId: String,
        roundElapsedMs: Long,
        roundGpuNonceProgress: Long,
        throttle: ThrottleState?,
        lastGpuIntensityDelayMs: Long,
    ) {
        val lastHb = lastHeartbeatMs.get()
        if (lastHb != 0L && nowMs - lastHb < HEARTBEAT_INTERVAL_MS) return
        lastHeartbeatMs.set(nowMs)
        val scans = scanIndex.get()
        val scansDelta = scans - heartbeatBaselineScans.getAndSet(scans)
        val nonceDelta = roundGpuNonceProgress - heartbeatBaselineNonces.getAndSet(roundGpuNonceProgress)
        val sinceLastScan = if (lastScanWallMs.get() == 0L) -1L else nowMs - lastScanWallMs.get()
        val stalled = stallSuspect(sinceLastScan, inScan.get())
        val snap = DeviceTelemetryReader.readSnapshot()
        AppLog.d(LOG_TAG) {
            buildString {
                append("heartbeat job=$jobId roundSec=${roundElapsedMs / 1000} ")
                append("scans=$scans (+$scansDelta/${HEARTBEAT_INTERVAL_MS}ms) ")
                append("noncesRound=+$nonceDelta ")
                append("lastWorkMs=${lastWorkMs.get()} lastStatus=${lastStatus.get()} ")
                append("sinceLastScanMs=$sinceLastScan inScan=${inScan.get()} ")
                if (stalled) append("STALL_SUSPECT ")
                throttle?.let { t ->
                    append("gpuThrottleMs=${t.gpuThrottleSleepMs} cpuThrottleMs=${t.cpuThrottleSleepMs} ")
                    append("gpuUtilEff=${t.effectiveGpuUtilizationPercent}% ")
                }
                append("gpuIntDelayMs=$lastGpuIntensityDelayMs ")
                append(DeviceTelemetryReader.formatPeriodicLine(snap))
            }
        }
    }

    fun stallSuspect(sinceLastScanMs: Long, inScanFlag: Boolean): Boolean {
        if (sinceLastScanMs < 0) return false
        return if (inScanFlag) {
            sinceLastScanMs >= IN_SCAN_STALL_MS
        } else {
            sinceLastScanMs >= IDLE_STALL_MS
        }
    }

    fun formatStuckContext(): String {
        val since = if (lastScanWallMs.get() == 0L) -1L else System.currentTimeMillis() - lastScanWallMs.get()
        return String.format(
            Locale.US,
            "gpuDiag scans=%d lastWorkMs=%d lastStatus=%d sinceLastScanMs=%d inScan=%s",
            scanIndex.get(),
            lastWorkMs.get(),
            lastStatus.get(),
            since,
            inScan.get(),
        )
    }

    /** Increment at end of each completed JNI scan (before logging). */
    fun nextScanIndex(): Long = scanIndex.incrementAndGet()
}