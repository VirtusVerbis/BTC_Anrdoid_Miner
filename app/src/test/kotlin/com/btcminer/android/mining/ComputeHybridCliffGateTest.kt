package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeHybridCliffGateTest {

    private fun cpuSample(aggregateMax: Long, p6Cur: Long, p6Max: Long = aggregateMax): ComputeHybridCliffGate.CpuMhzSample =
        ComputeHybridCliffGate.CpuMhzSample(aggregateMax, p6Cur, p6Max)

    @Test
    fun allowsFull_afterMinElapsed() {
        val state = ComputeHybridCliffGate.SessionState()
        assertFalse(
            ComputeHybridCliffGate.allowsFullCliffThrottle(
                state,
                MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS - 1,
            ),
        )
        assertTrue(
            ComputeHybridCliffGate.allowsFullCliffThrottle(
                state,
                MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS,
            ),
        )
    }

    @Test
    fun allowsFull_whenMaxDropSustained() {
        val baselineMax = 4_320_000L
        var state = ComputeHybridCliffGate.SessionState()
        state = ComputeHybridCliffGate.tickCpu(
            state,
            cpuSample(baselineMax, baselineMax * 95 / 100),
            sessionElapsedMs = 10_000L,
        )
        val dropped = (baselineMax * (1.0 - MiningConfig.COMPUTE_HYBRID_MAX_DROP_FRACTION) - 1).toLong()
        val afterBaseline = MiningConfig.COMPUTE_HYBRID_BASELINE_MS + 1_000L
        assertTrue(afterBaseline < MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS)
        repeat(MiningConfig.COMPUTE_HYBRID_SUSTAIN_TICKS - 1) {
            val elapsed = afterBaseline + it * 1_000L
            state = ComputeHybridCliffGate.tickCpu(state, cpuSample(dropped, dropped), elapsed)
            assertFalse(ComputeHybridCliffGate.allowsFullCliffThrottle(state, elapsed))
        }
        val finalElapsed = afterBaseline + (MiningConfig.COMPUTE_HYBRID_SUSTAIN_TICKS - 1) * 1_000L
        state = ComputeHybridCliffGate.tickCpu(state, cpuSample(dropped, dropped), finalElapsed)
        assertTrue(ComputeHybridCliffGate.allowsFullCliffThrottle(state, finalElapsed))
        assertTrue(finalElapsed < MiningConfig.COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS)
    }

    @Test
    fun deferHuntBand_whenEarlyAndHealthyCurMax() {
        val state = ComputeHybridCliffGate.SessionState()
        val sample = cpuSample(4_320_000L, 4_000_000L)
        val ctx = ComputeHybridCliffGate.contextForCpu(state, sample, sessionElapsedMs = 5_000L)
        assertFalse(ctx.allowsFullCliffThrottle)
        assertTrue(ctx.deferHuntBandRamp)
    }

    @Test
    fun baselineCapturedDuringFirstWindow() {
        var state = ComputeHybridCliffGate.SessionState()
        state = ComputeHybridCliffGate.tickCpu(
            state,
            cpuSample(4_000_000L, 3_800_000L),
            sessionElapsedMs = 1_000L,
        )
        state = ComputeHybridCliffGate.tickCpu(
            state,
            cpuSample(4_320_000L, 4_100_000L),
            sessionElapsedMs = 5_000L,
        )
        assertEquals(4_320_000L, state.baselineMaxKhz)
        assertEquals(4_100_000L, state.baselinePolicy6CurKhz)
    }
}