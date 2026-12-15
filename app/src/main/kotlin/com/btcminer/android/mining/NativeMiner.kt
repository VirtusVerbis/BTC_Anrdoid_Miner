package com.btcminer.android.mining

/**
 * Outcome of a CPU nonce scan ([nativeScanNoncesInto]). Status values match CPU JNI in [miner.c] only.
 */
data class CpuNonceScanResult(val status: Int, val nonceU32: Long) {
    val isHit: Boolean get() = status == HIT

    companion object {
        const val MISS = 0
        const val HIT = 1
        const val INTERRUPTED = -3
        const val FLAVOR_ERROR = -4
        const val JNI_ARG_ERROR = -5

        fun fromJniOut(out: LongArray): CpuNonceScanResult {
            require(out.size >= 2) { "CPU scan JNI out[] length >= 2" }
            return CpuNonceScanResult(out[0].toInt(), out[1])
        }
    }
}

/**
 * Outcome of a GPU nonce scan ([gpuScanNoncesInto]). Status values match GPU JNI in [vulkan_miner.c] only.
 */
data class GpuNonceScanResult(val status: Int, val nonceU32: Long) {
    val isHit: Boolean get() = status == HIT

    companion object {
        const val MISS = 0
        const val HIT = 1
        const val UNAVAILABLE = -2

        fun fromJniOut(out: LongArray): GpuNonceScanResult {
            require(out.size >= 2) { "GPU scan JNI out[] length >= 2" }
            return GpuNonceScanResult(out[0].toInt(), out[1])
        }
    }
}

/**
 * Native miner (Option A1). Loads libminer.so and exposes JNI functions.
 * Phase 1: trivial version call. Phase 2: SHA-256 + block header hash.
 */
object NativeMiner {

    init {
        System.loadLibrary("miner")
    }

    /**
     * Returns the native miner library version. Used to verify Phase 1 (JNI load + call).
     */
    external fun nativeVersion(): String

    /**
     * Runs a known SHA-256 test vector (NIST "abc"). Returns true if the implementation is correct.
     */
    external fun nativeTestSha256(): Boolean

    /**
     * Double SHA-256 of an 80-byte block header. Returns 32-byte hash or null if header length != 80.
     */
    external fun nativeHashBlockHeader(header: ByteArray): ByteArray?

    /** True when AArch64 reports SHA256 hardware support (AT_HWCAP HWCAP_SHA2). */
    external fun nativeHwcapSha2(): Boolean

    /** Verify double-SHA256 for [flavor] against scalar reference on fixed test vectors. */
    external fun nativeSelfTestCpuSha256Flavor(flavor: Int): Boolean

    /** Host-only: midstate vs full double-SHA for test header; logs GPU_SHA_SelfTest. */
    external fun gpuShaHostSelftest(): Boolean

    /** Vulkan SSBO readback vs CPU first/final SHA for test header. [gpuSha256Mode] is [GpuSha256Mode.ordinal]. */
    external fun gpuShaVulkanSelftest(gpuSha256Mode: Int): Boolean

    /**
     * Begin a CPU job session for one mining round. Caches header/target/midstate in native.
     * While active, [nativeScanNoncesInto] skips header/target JNI copies and reuses cached midstate.
     * End with [cpuJobSessionEnd] when the round completes.
     */
    external fun cpuJobSessionBegin(
        header76: ByteArray,
        target: ByteArray,
        flavor: Int,
    )

    /** Abort CPU job session and clear cached context. */
    external fun cpuJobSessionEnd()

    /**
     * CPU nonce scan: writes [CpuNonceScanResult] wire format into [out] — `out[0]` = status, `out[1]` = winning
     * nonce as [Long] in `0..0xFFFFFFFFL` when status is [CpuNonceScanResult.HIT].
     * When a [cpuJobSessionBegin] session is active, header/target arrays are not read from JNI (compat placeholders OK).
     * @param flavor [com.btcminer.android.config.CpuSha256Flavor.ordinal], 0..5.
     */
    external fun nativeScanNoncesInto(
        header76: ByteArray,
        nonceStart: Int,
        nonceEnd: Int,
        target: ByteArray,
        flavor: Int,
        out: LongArray,
    )

    /** @see CpuNonceScanResult.FLAVOR_ERROR */
    const val CPU_SHA_FLAVOR_ERROR = -4

    /**
     * Requests the GPU worker to interrupt. When set, [gpuScanNoncesInto] reports unavailable on the next
     * vkWaitForFences timeout (within ~1s). Used by the stuck-worker watchdog and job invalidation.
     */
    external fun gpuRequestInterrupt(): Unit

    /**
     * Begin a double-buffered GPU pipe session for one mining round. Caches header/target/midstate in native
     * and writes the static UBO (header words, midstate, target, flags) to both pipe slots once.
     * While active, [gpuScanNoncesInto] uses deferred results and only patches nonceStart/nonceEnd per chunk
     * (first call returns [GpuNonceScanResult.MISS]). End with [gpuPipelineFlush] + [gpuPipelineSessionEnd].
     */
    external fun gpuPipelineSessionBegin(
        header76: ByteArray,
        target: ByteArray,
        localSizeX: Int,
        hashesPerThread: Int,
        gpuSha256Mode: Int,
    )

    /**
     * Drain up to [maxPending] in-flight pipelined chunk(s). Writes status + nonce into [out] when a chunk
     * completes. Returns the number drained (0 or 1 with double-buffering).
     */
    external fun gpuPipelineFlush(out: LongArray, maxPending: Int): Int

    /** Abort pipelined session; waits for in-flight work and clears session state. */
    external fun gpuPipelineSessionEnd()

    /**
     * Requests CPU workers to interrupt. When set, [nativeScanNoncesInto] reports interrupted on its next
     * 64k-iteration check. Used by the stuck-worker watchdog.
     */
    external fun cpuRequestInterrupt(): Unit

    /** 0 = real device, 1 = emulator, -1 = unknown */
    external fun getVulkanRuntimeEnv(): Int

    /** Sets preferred global queue priority before first [gpuIsAvailable] / device create. */
    external fun setVulkanGlobalPriorityRequested(requested: Boolean)

    /** Updates global-priority preference; tears down Vulkan when a recreate is required. */
    external fun applyVulkanPerformanceConfig(requestGlobalPriority: Boolean)

    /** `ext=0|1;high=0|1;allowed=...;active=none|default|HIGH` */
    private external fun probeVulkanGlobalPriorityNative(): String

    fun probeVulkanGlobalPriority(): VulkanGlobalPriorityProbe =
        VulkanGlobalPriorityProbe.parse(probeVulkanGlobalPriorityNative())

    /**
     * Whether Vulkan is available for GPU compute. When true, [gpuScanNoncesInto] can be used.
     */
    external fun gpuIsAvailable(): Boolean

    /**
     * Maximum compute workgroup size for the device (maxComputeWorkGroupSize[0]).
     * Returns 0 when Vulkan is not available or not yet initialized.
     */
    external fun getMaxComputeWorkGroupSize(): Int

    /**
     * Effective max local_size_x: min(maxComputeWorkGroupSize[0], maxComputeWorkGroupInvocations), aligned to 32.
     * Returns 0 when Vulkan is not available.
     */
    external fun getMaxGpuLocalSizeX(): Int

    /** maxComputeWorkGroupCount[0]; 0 when Vulkan is unavailable. */
    external fun getMaxComputeWorkGroupCount(): Int

    /** "deviceName|driverName" from the Vulkan physical device; "|" when unavailable. */
    external fun getVulkanGpuInfo(): String

    /**
     * True only when the Vulkan compute pipeline for the given [localSizeX] and [hashesPerThread] can be created
     * (SPIR-V present and pipeline creation succeeds). When false, [gpuScanNoncesInto] would report unavailable;
     * use this to fail fast at mining start instead of on first chunk.
     * @param hashesPerThread Scalar hashes per GPU thread (1, 2, 4, or 8).
     * @param gpuSha256Mode [com.btcminer.android.config.GpuSha256Mode.ordinal].
     */
    external fun gpuPipelineReady(localSizeX: Int, hashesPerThread: Int, gpuSha256Mode: Int): Boolean

    /**
     * GPU nonce scan: writes [GpuNonceScanResult] wire format into [out] — `out[0]` = status, `out[1]` = winning
     * nonce as [Long] in `0..0xFFFFFFFFL` when status is [GpuNonceScanResult.HIT] (including `0xFFFFFFFFL` as a valid hit).
     *
     * When a [gpuPipelineSessionBegin] session is active, each call returns the result for the **previous** chunk
     * (deferred one call); header/target arrays are not read from JNI (compat placeholders OK). Credit nonces using the
     * chunk start from the prior iteration, then call [gpuPipelineFlush] + [gpuPipelineSessionEnd] at round end.
     *
     * @param localSizeX threads per workgroup (local_size_x), multiple of 32.
     * @param hashesPerThread scalar hashes each thread runs per invocation (1, 2, 4, or 8).
     * @param gpuSha256Mode [com.btcminer.android.config.GpuSha256Mode.ordinal].
     */
    external fun gpuScanNoncesInto(
        header76: ByteArray,
        nonceStart: Int,
        nonceEnd: Int,
        target: ByteArray,
        localSizeX: Int,
        hashesPerThread: Int,
        gpuSha256Mode: Int,
        out: LongArray,
    )
}
