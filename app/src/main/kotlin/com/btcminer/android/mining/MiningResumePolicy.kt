package com.btcminer.android.mining

/**
 * Pure decisions for process-death auto-resume. Kept free of Android types so unit tests can
 * cover watchdog / sticky-restart behavior without a Service.
 */
object MiningResumePolicy {

    fun shouldAttemptResume(
        miningRequested: Boolean,
        engineRunning: Boolean,
        startInProgress: Boolean,
    ): Boolean = miningRequested && !engineRunning && !startInProgress

    /**
     * Process-death / app relaunch must not restart mining while a profiling bundle awaits manual Resume.
     * Explicit [ACTION_PERFORMANCE_PROFILING_RESUME] sets profiling active on the service first.
     * Normal mining sessions ([normalMiningSessionActive]) may resume even with a paused bundle on disk.
     */
    fun shouldAttemptResume(
        miningRequested: Boolean,
        engineRunning: Boolean,
        startInProgress: Boolean,
        performanceProfilingActiveOnService: Boolean,
        hasIncompleteProfilingRun: Boolean,
        normalMiningSessionActive: Boolean = false,
    ): Boolean {
        if (hasIncompleteProfilingRun && !performanceProfilingActiveOnService && !normalMiningSessionActive) {
            return false
        }
        return shouldAttemptResume(miningRequested, engineRunning, startInProgress)
    }

    fun shouldIncrementResumeCount(freshSession: Boolean): Boolean = !freshSession

    fun shouldClearRequestedBecauseChargingConstraint(
        mineOnlyWhenCharging: Boolean,
        chargingOk: Boolean,
    ): Boolean = mineOnlyWhenCharging && !chargingOk

    /**
     * Persisted [mining requested][MiningStatsRepository.isMiningRequested] after process death
     * while a profiling bundle awaits Config → Resume must not show hash rows as "Initializing…",
     * unless the user explicitly started a normal mining session.
     */
    fun effectiveMiningRequestedForDisplay(
        persistedMiningRequested: Boolean,
        profilingSessionLiveOnService: Boolean,
        hasIncompleteProfilingRunOnDisk: Boolean,
        normalMiningSessionActive: Boolean = false,
    ): Boolean {
        if (hasIncompleteProfilingRunOnDisk && !profilingSessionLiveOnService && !normalMiningSessionActive) {
            return false
        }
        return persistedMiningRequested
    }

    fun shouldReconnectMiningServiceOnUiStart(
        miningRequested: Boolean,
        hasIncompleteProfilingRunOnDisk: Boolean,
        normalMiningSessionActive: Boolean,
    ): Boolean {
        if (!miningRequested) return false
        if (hasIncompleteProfilingRunOnDisk && !normalMiningSessionActive) return false
        return true
    }

    /**
     * When a profiling bundle awaits Config → Resume, persisted [mining requested] after process death
     * should be cleared so the watchdog does not restart normal mining. Does not apply while the engine
     * is hashing or while a [normal mining session][MiningStatsRepository.isNormalMiningSession] is active.
     */
    fun shouldClearStaleMiningRequestedForPausedProfiling(
        miningRequested: Boolean,
        performanceProfilingActiveOnService: Boolean,
        hasIncompleteProfilingRunOnDisk: Boolean,
        engineRunning: Boolean,
        normalMiningSessionActive: Boolean = false,
    ): Boolean {
        if (!miningRequested || performanceProfilingActiveOnService) return false
        if (!hasIncompleteProfilingRunOnDisk) return false
        if (engineRunning || normalMiningSessionActive) return false
        return true
    }

    fun blocksNormalMiningStart(profilingSessionInProgressOnService: Boolean): Boolean =
        profilingSessionInProgressOnService
}