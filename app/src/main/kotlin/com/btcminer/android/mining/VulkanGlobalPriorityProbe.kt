package com.btcminer.android.mining

/**
 * Parsed from native [NativeMiner.probeVulkanGlobalPriorityNative] (ephemeral instance probe +
 * active state when logical device exists).
 */
data class VulkanGlobalPriorityProbe(
    val extensionPresent: Boolean,
    val highAllowed: Boolean,
    val allowedLevelsLabel: String,
    val activeLevelLabel: String,
) {
    companion object {
        fun parse(raw: String?): VulkanGlobalPriorityProbe {
            if (raw.isNullOrBlank()) {
                return VulkanGlobalPriorityProbe(false, false, "-", "none")
            }
            val map = raw.split(';').mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }.toMap()
            return VulkanGlobalPriorityProbe(
                extensionPresent = map["ext"] == "1",
                highAllowed = map["high"] == "1",
                allowedLevelsLabel = map["allowed"]?.takeIf { it.isNotBlank() && it != "-" } ?: "-",
                activeLevelLabel = map["active"] ?: "none",
            )
        }
    }
}