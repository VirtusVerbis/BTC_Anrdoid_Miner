package com.btcminer.android.mining

data class AutoTuneUiState(
    /** Applied worker throttle sleep (max of all lanes). */
    val displaySleepMs: Long,
    /** Auto-tune toggles enabled in config (Batt / CPU / GPU). */
    val configuredSources: Set<AutoTuneSource>,
    /** Contributors driving throttle, ordered by sleep (dominant first). */
    val activeTags: List<ActiveTag>,
    val directionForDisplay: Int,
) {
    /** @deprecated use [configuredSources]; kept for gradual migration */
    val activeSources: Set<AutoTuneSource> get() = configuredSources

    enum class AutoTuneSource {
        BATTERY,
        CPU,
        GPU,
    }

    enum class ActiveTag {
        V2,
        BATTERY,
        CPU_CLIFF,
        CPU_EARLY,
        GPU_CLIFF,
        GPU_EARLY,
        HASH,
        CPU_PCT,
        CPU_PKG,
    }

    companion object {
        val HIDDEN = AutoTuneUiState(
            displaySleepMs = 0L,
            configuredSources = emptySet(),
            activeTags = emptyList(),
            directionForDisplay = MiningForegroundService.AUTO_TUNING_DIRECTION_NONE,
        )
    }
}