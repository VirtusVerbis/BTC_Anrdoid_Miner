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
    fun effectiveMiningRequestedForDisplay_trueWhenProfilingLive() {
        assertTrue(
            MiningResumePolicy.effectiveMiningRequestedForDisplay(
                persistedMiningRequested = true,
                profilingSessionLiveOnService = true,
                hasIncompleteProfilingRunOnDisk = true,
            ),
        )
    }
}