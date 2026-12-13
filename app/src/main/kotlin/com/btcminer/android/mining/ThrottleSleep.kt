package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import java.util.concurrent.atomic.AtomicReference

/**
 * Interruptible, policy-following throttle sleep for mining workers.
 * Slices long sleeps so cliff decay and lane-specific clears take effect without waiting for a full 240 s [Thread.sleep].
 */
object ThrottleSleep {

    /**
     * Sleeps up to [chunkCapMs] honoring [laneMs], in [sliceMs] steps, re-reading [throttleStateRef] each slice.
     * Returns early when policy drops to 0, overheat stop is set, or the thread is interrupted.
     */
    fun sleepLaneThrottle(
        throttleStateRef: AtomicReference<ThrottleState>,
        laneMs: (ThrottleState) -> Long,
        sliceMs: Long = MiningConfig.THROTTLE_ENGINE_SLICE_MS,
        chunkCapMs: Long = MiningConfig.THROTTLE_ENGINE_CHUNK_CAP_MS,
    ) {
        if (sliceMs <= 0L || chunkCapMs <= 0L) return
        var sleptThisChunk = 0L
        while (sleptThisChunk < chunkCapMs) {
            val state = throttleStateRef.get()
            if (state.stopDueToOverheat) return
            val policy = laneMs(state).coerceAtLeast(0L)
            if (policy <= 0L) return
            val budget = minOf(policy, chunkCapMs) - sleptThisChunk
            if (budget <= 0L) return
            val step = minOf(sliceMs, budget)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            sleptThisChunk += step
            if (laneMs(throttleStateRef.get()) <= 0L) return
        }
    }
}