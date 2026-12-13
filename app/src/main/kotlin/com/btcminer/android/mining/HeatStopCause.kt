package com.btcminer.android.mining

enum class HeatStopCause {
    NONE,
    BATTERY,
    CPU,
    GPU,
    CPU_COOLDOWN,
    GPU_COOLDOWN,
    ;

    companion object {
        fun fromStored(value: String?): HeatStopCause {
            if (value.isNullOrBlank()) return NONE
            return runCatching { valueOf(value) }.getOrDefault(NONE)
        }
    }
}