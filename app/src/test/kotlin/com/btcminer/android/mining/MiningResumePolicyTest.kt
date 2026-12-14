package com.btcminer.android.mining

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiningResumePolicyTest {

    @Test
    fun shouldAttemptResume_blockedWhenProfilingPausedOnDisk() {
        assertFalse(
            MiningResumePolicy.shouldAttemptResume(
                miningRequested = true,
                engineRunning = false,
                startInProgress = false,
                performanceProfilingActiveOnService = false,
                hasIncompleteProfilingRun = true,
            ),
        )
    }

    @Test
    fun shouldAttemptResume_allowedWhenNormalMiningWithPausedProfilingBundle() {
        assertTrue(
            MiningResumePolicy.shouldAttemptResume(
                miningRequested = true,
                engineRunning = false,
                startInProgress = false,
                performanceProfilingActiveOnService = false,
                hasIncompleteProfilingRun = true,
                normalMiningSessionActive = true,
            ),
        )
    }

    @Test
    fun shouldAttemptResume_allowedWhenProfilingExplicitlyActiveOnService() {
        assertTrue(
            MiningResumePolicy.shouldAttemptResume(
                miningRequested = true,
                engineRunning = false,
                startInProgress = false,
                performanceProfilingActiveOnService = true,
                hasIncompleteProfilingRun = true,
            ),
        )
    }

    @Test
    fun effectiveMiningRequestedForDisplay_falseWhenProfilingPausedOnDisk() {
        assertFalse(
            MiningResumePolicy.effectiveMiningRequestedForDisplay(
                persistedMiningRequested = true,
                profilingSessionLiveOnService = false,
                hasIncompleteProfilingRunOnDisk = true,
            ),
        )
    }

    @Test
    fun effectiveMiningRequestedForDisplay_trueWhenNormalMiningWithPausedBundle() {
        assertTrue(
            MiningResumePolicy.effectiveMiningRequestedForDisplay(
                persistedMiningRequested = true,
                profilingSessionLiveOnService = false,
                hasIncompleteProfilingRunOnDisk = true,
                normalMiningSessionActive = true,
            ),
        )
    }

    @Test
    fun effectiveMiningRequestedForDisplay_trueWhenProfilingLive() {
        assertTrue(
            MiningResumePolicy.effectiveMiningRequestedForDisplay(
                persistedMiningRequested = true,
                profilingSessionLiveOnService = true,
                hasIncompleteProfilingRunOnDisk = true,
            ),
        )
    }

    @Test
    fun shouldClearStaleMiningRequested_falseWhileEngineRunning() {
        assertFalse(
            MiningResumePolicy.shouldClearStaleMiningRequestedForPausedProfiling(
                miningRequested = true,
                performanceProfilingActiveOnService = false,
                hasIncompleteProfilingRunOnDisk = true,
                engineRunning = true,
            ),
        )
    }

    @Test
    fun shouldClearStaleMiningRequested_falseDuringNormalMiningSession() {
        assertFalse(
            MiningResumePolicy.shouldClearStaleMiningRequestedForPausedProfiling(
                miningRequested = true,
                performanceProfilingActiveOnService = false,
                hasIncompleteProfilingRunOnDisk = true,
                engineRunning = false,
                normalMiningSessionActive = true,
            ),
        )
    }

    @Test
    fun shouldClearStaleMiningRequested_trueWhenIdleWithStaleFlag() {
        assertTrue(
            MiningResumePolicy.shouldClearStaleMiningRequestedForPausedProfiling(
                miningRequested = true,
                performanceProfilingActiveOnService = false,
                hasIncompleteProfilingRunOnDisk = true,
                engineRunning = false,
            ),
        )
    }

    @Test
    fun blocksNormalMiningStart_onlyWhenProfilingLiveOnService() {
        assertTrue(MiningResumePolicy.blocksNormalMiningStart(profilingSessionInProgressOnService = true))
        assertFalse(MiningResumePolicy.blocksNormalMiningStart(profilingSessionInProgressOnService = false))
    }

    @Test
    fun shouldReconnectMiningServiceOnUiStart_normalSessionWithPausedBundle() {
        assertTrue(
            MiningResumePolicy.shouldReconnectMiningServiceOnUiStart(
                miningRequested = true,
                hasIncompleteProfilingRunOnDisk = true,
                normalMiningSessionActive = true,
            ),
        )
    }

    @Test
    fun shouldReconnectMiningServiceOnUiStart_staleProfilingFlagOnly() {
        assertFalse(
            MiningResumePolicy.shouldReconnectMiningServiceOnUiStart(
                miningRequested = true,
                hasIncompleteProfilingRunOnDisk = true,
                normalMiningSessionActive = false,
            ),
        )
    }
}