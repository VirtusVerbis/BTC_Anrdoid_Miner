package com.btcminer.android.mining

/**
 * Optional ADPF callbacks from [NativeMiningEngine] while mining.
 */
interface PerformanceHintBridge {
    fun registerWorkerThread()
    fun reportWorkCompleted(durationNanos: Long)
}