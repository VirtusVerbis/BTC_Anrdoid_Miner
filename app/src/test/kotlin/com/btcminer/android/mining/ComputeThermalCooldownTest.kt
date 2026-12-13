package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeThermalCooldownTest {

  private val fullMs = 240_000L

  @Test
  fun giveUp_afterMaxThrottleAndStillHot() {
    val stats = ComputeThermalControl.DomainTempStats(avgC = 80.0, peakC = 90.0)
    val start = 1_000L
    val mid = start + MiningConfig.COMPUTE_COOLDOWN_GIVEUP_MS / 2
    val end = start + MiningConfig.COMPUTE_COOLDOWN_GIVEUP_MS + 1

    val r1 = ComputeThermalCooldown.step(
      stats = stats,
      top3MeanC = 78.0,
      userMaxC = 75,
      domainThrottleSleepMs = fullMs,
      earlySleepMs = 0L,
      atFullCliff = true,
      nowMs = mid,
      previous = ComputeThermalCooldown.State(stuckSinceMs = start),
      fullThrottleMs = fullMs,
    )
    assertFalse(r1.shouldGiveUp)

    val r2 = ComputeThermalCooldown.step(
      stats = stats,
      top3MeanC = 78.0,
      userMaxC = 75,
      domainThrottleSleepMs = fullMs,
      earlySleepMs = 0L,
      atFullCliff = true,
      nowMs = end,
      previous = r1.state,
      fullThrottleMs = fullMs,
    )
    assertTrue(r2.shouldGiveUp)
  }

  @Test
  fun noGiveUp_whenCooledBelowMax() {
    val cool = ComputeThermalControl.DomainTempStats(avgC = 70.0, peakC = 75.0)
    val r = ComputeThermalCooldown.step(
      stats = cool,
      top3MeanC = 70.0,
      userMaxC = 75,
      domainThrottleSleepMs = fullMs,
      earlySleepMs = 0L,
      atFullCliff = true,
      nowMs = 500_000L,
      previous = ComputeThermalCooldown.State(stuckSinceMs = 1L),
      fullThrottleMs = fullMs,
    )
    assertFalse(r.shouldGiveUp)
    assertNull(r.state.stuckSinceMs)
  }
}