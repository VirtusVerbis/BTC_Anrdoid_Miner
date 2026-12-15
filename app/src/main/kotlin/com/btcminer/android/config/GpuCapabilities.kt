package com.btcminer.android.config

import com.btcminer.android.mining.NativeMiner
import com.btcminer.android.mining.VulkanGlobalPriorityProbe

/**
 * Safe wrappers for native Vulkan/GPU capability queries.
 * Prefer this over calling [NativeMiner] directly from app code.
 */
object GpuCapabilities {

    const val VULKAN_ENV_UNKNOWN = -1
    const val VULKAN_ENV_REAL_DEVICE = 0
    const val VULKAN_ENV_EMULATOR = 1

    fun maxLocalSizeX(): Int =
        safeNative { NativeMiner.getMaxGpuLocalSizeX() }
            ?.takeIf { it > 0 }
            ?: MiningConfig.GPU_LOCAL_SIZE_X_FALLBACK_MAX

    fun isVulkanAvailable(): Boolean =
        safeNative { NativeMiner.gpuIsAvailable() } == true

    fun vulkanGpuInfo(): String =
        safeNative { NativeMiner.getVulkanGpuInfo() } ?: "|"

    fun pipelineReady(localSizeX: Int, hashesPerThread: Int, gpuSha256Mode: Int): Boolean =
        safeNative { NativeMiner.gpuPipelineReady(localSizeX, hashesPerThread, gpuSha256Mode) } == true

    fun vulkanRuntimeEnv(): Int =
        safeNative { NativeMiner.getVulkanRuntimeEnv() } ?: VULKAN_ENV_UNKNOWN

    fun probeGlobalPriority(): VulkanGlobalPriorityProbe =
        safeNative { NativeMiner.probeVulkanGlobalPriority() }
            ?: VulkanGlobalPriorityProbe(false, false, "-", "none")

    fun formatGlobalPriorityStatusLine(probe: VulkanGlobalPriorityProbe, requested: Boolean): String {
        val ext = if (probe.extensionPresent) "yes" else "no"
        val allowed = probe.allowedLevelsLabel
        val active = when {
            probe.activeLevelLabel == "HIGH" -> "HIGH"
            probe.activeLevelLabel == "default" -> "default (relative priority)"
            requested && probe.highAllowed -> "not active (restart mining)"
            requested && !probe.highAllowed -> "HIGH not allowed"
            else -> "not requested"
        }
        return "Extension: $ext · Allowed: $allowed · Active: $active"
    }

    private inline fun <T> safeNative(block: () -> T): T? =
        try {
            block()
        } catch (_: Throwable) {
            null
        }
}
