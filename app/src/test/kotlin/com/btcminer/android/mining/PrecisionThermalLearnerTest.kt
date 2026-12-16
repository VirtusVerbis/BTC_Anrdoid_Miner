package com.btcminer.android.mining

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.btcminer.android.config.MiningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [28])
class PrecisionThermalLearnerTest {

    private lateinit var context: Context
    private lateinit var store: PrecisionThermalLearnerStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = PrecisionThermalLearnerStore(context)
    }

    @Test
    fun fingerprint_changesWhenMaxTempChanges() {
        val base = MiningConfig(maxCpuTempC = 75, autoTuningByCpuTemp = true, precisionTuningByCpuTemp = true)
        val other = base.copy(maxCpuTempC = 80)
        val a = PrecisionThermalFingerprint.hash(base, ComputeThermalControl.Domain.CPU, null)
        val b = PrecisionThermalFingerprint.hash(other, ComputeThermalControl.Domain.CPU, null)
        assertTrue(a != b)
    }

    @Test
    fun warmStart_roundTrip() {
        val config = MiningConfig(
            maxCpuTempC = 78,
            autoTuningByCpuTemp = true,
            precisionTuningByCpuTemp = true,
        )
        val state = PrecisionThermalControl.State(
            throttleSleepMs = 12_000L,
            piIntegral = 1500.0,
            escBiasMs = 200L,
            deltaC = 2.0,
        )
        store.saveCheckpoint(ComputeThermalControl.Domain.CPU, config, state, 76.0, null)
        val warm = store.loadWarmStart(
            ComputeThermalControl.Domain.CPU,
            config,
            calibrationBundleId = null,
            currentControlTempC = 70.0,
            setpointC = 76.0,
        )
        assertNotNull(warm)
        assertEquals(12_000L, warm!!.throttleSleepMs)
        assertEquals(1500.0, warm.piIntegral, 0.01)
    }

    @Test
    fun warmStart_rejectsFingerprintMismatch() {
        val config = MiningConfig(
            maxCpuTempC = 78,
            autoTuningByCpuTemp = true,
            precisionTuningByCpuTemp = true,
        )
        val state = PrecisionThermalControl.State(throttleSleepMs = 8_000L)
        store.saveCheckpoint(ComputeThermalControl.Domain.CPU, config, state, 76.0, null)
        val other = config.copy(maxWorkerThreads = 2)
        val warm = store.loadWarmStart(
            ComputeThermalControl.Domain.CPU,
            other,
            null,
            70.0,
            76.0,
        )
        assertNull(warm)
    }
}