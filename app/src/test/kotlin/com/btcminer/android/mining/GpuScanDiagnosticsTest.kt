package com.btcminer.android.mining

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuScanDiagnosticsTest {

    @Test
    fun shouldLogPerScan_missSlow_always() {
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(1, 500L, GpuNonceScanResult.MISS))
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(1, 1200L, GpuNonceScanResult.MISS))
    }

    @Test
    fun shouldLogPerScan_missFast_sampledOnly() {
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(64, 50L, GpuNonceScanResult.MISS))
        assertFalse(GpuScanDiagnostics.shouldLogPerScan(65, 50L, GpuNonceScanResult.MISS))
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(0, 10L, GpuNonceScanResult.MISS))
    }

    @Test
    fun shouldLogPerScan_nonMiss_always() {
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(3, 5L, GpuNonceScanResult.HIT))
        assertTrue(GpuScanDiagnostics.shouldLogPerScan(3, 5L, GpuNonceScanResult.UNAVAILABLE))
    }

    @Test
    fun stallSuspect_inScanUsesShorterThreshold() {
        assertFalse(GpuScanDiagnostics.stallSuspect(7_999L, inScanFlag = true))
        assertTrue(GpuScanDiagnostics.stallSuspect(8_000L, inScanFlag = true))
        assertFalse(GpuScanDiagnostics.stallSuspect(10_000L, inScanFlag = false))
        assertTrue(GpuScanDiagnostics.stallSuspect(15_000L, inScanFlag = false))
    }
}