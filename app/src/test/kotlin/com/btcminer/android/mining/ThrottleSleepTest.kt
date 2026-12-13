package com.btcminer.android.mining

import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleSleepTest {

    private fun baseState(sleepMs: Long) = ThrottleState(
        effectiveIntensityPercent = 100,
        stopDueToOverheat = false,
        throttleSleepMs = sleepMs,
        cpuThrottleSleepMs = sleepMs,
        gpuThrottleSleepMs = sleepMs,
    )

    @Test
    fun sleepLaneThrottle_exitsEarlyWhenPolicyClears() {
        val ref = AtomicReference(baseState(50_000L))
        val start = System.currentTimeMillis()
        Thread {
            Thread.sleep(150L)
            ref.set(baseState(0L))
        }.start()
        ThrottleSleep.sleepLaneThrottle(ref, { it.cpuThrottleSleepMs }, sliceMs = 50L, chunkCapMs = 10_000L)
        val elapsed = System.currentTimeMillis() - start
        assertTrue("expected early exit before full cap, elapsed=$elapsed", elapsed < 8_000L)
        assertTrue(elapsed >= 100L)
    }

    @Test
    fun sleepLaneThrottle_respectsChunkCapPerInvocation() {
        val ref = AtomicReference(baseState(240_000L))
        val start = System.currentTimeMillis()
        ThrottleSleep.sleepLaneThrottle(ref, { it.cpuThrottleSleepMs }, sliceMs = 100L, chunkCapMs = 500L)
        val elapsed = System.currentTimeMillis() - start
        assertTrue(elapsed in 400L..900L)
    }

    @Test
    fun sleepLaneThrottle_cpuLaneIgnoredWhenOnlyGpuSet() {
        val ref = AtomicReference(
            baseState(0L).copy(throttleSleepMs = 5_000L, cpuThrottleSleepMs = 0L, gpuThrottleSleepMs = 5_000L),
        )
        val start = System.currentTimeMillis()
        ThrottleSleep.sleepLaneThrottle(ref, { it.cpuThrottleSleepMs }, sliceMs = 50L, chunkCapMs = 10_000L)
        assertTrue(System.currentTimeMillis() - start < 200L)
    }
}