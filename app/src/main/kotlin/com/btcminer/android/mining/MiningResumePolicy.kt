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
     */
    fun shouldAttemptResume(
        miningRequested: Boolean,
        engineRunning: Boolean,
        startInProgress: Boolean,
        performanceProfilingActiveOnService: Boolean,
        hasIncompleteProfilingRun: Boolean,
    ): Boolean {
        if (hasIncompleteProfilingRun && !performanceProfilingActiveOnService) return false
        return shouldAttemptResume(miningRequested, engineRunning, startInProgress)
    }

    fun shouldIncrementResumeCount(freshSession: Boolean): Boolean = !freshSession

    fun shouldClearRequestedBecauseChargingConstraint(
        mineOnlyWhenCharging: Boolean,
        chargingOk: Boolean,
    ): Boolean = mineOnlyWhenCharging && !chargingOk

    /**
     * Persisted [mining requested][MiningStatsRepository.isMiningRequested] after process death
     * while a profiling bundle awaits Config → Resume must not show hash rows as "Initializing…".
     */
    fun effectiveMiningRequestedForDisplay(
        persistedMiningRequested: Boolean,
        profilingSessionLiveOnService: Boolean,
        hasIncompleteProfilingRunOnDisk: Boolean,
    ): Boolean {
        if (hasIncompleteProfilingRunOnDisk && !profilingSessionLiveOnService) return false
        return persistedMiningRequested
    }
}
