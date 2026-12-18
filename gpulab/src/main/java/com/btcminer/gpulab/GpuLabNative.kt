package com.btcminer.gpulab

object GpuLabNative {
    init {
        System.loadLibrary("gpulab")
    }

    const val STRESS_SERIAL = 0
    const val STRESS_OVERLAP = 1
    const val STRESS_CONCURRENT = 2
    const val STRESS_CONCURRENT_LOCKED = 3

    external fun getGpuInfo(): String

    /** [ok, deviceLost, submitFailures, elapsedMs] */
    external fun runQueueStress(mode: Int, iterations: Int): LongArray

    /** [ok, unavailable, totalNs, p50WorkMs, noncesPerSec, iterations] */
    external fun runChunkBench(
        chunkNonces: Long,
        gpuSha256Mode: Int,
        localSizeX: Int,
        hashesPerThread: Int,
        iterations: Int,
        warmup: Int,
    ): DoubleArray
}