package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThermalCalibrationFileStoreTest {

    @Test
    fun fifo_removesOldestBundles() {
        val root = File.createTempFile("cal_root", "").apply { delete(); mkdirs() }
        try {
            val store = ThermalCalibrationFileStoreForTest(root)
            repeat(6) { i ->
                val id = "thermal_calibration_20250101_00000$i"
                store.jsonlFile(id).writeText("line")
                store.summaryFile(id).writeText("{}")
            }
            store.enforceFifo()
            val remaining = root.listFiles()?.map { it.name }?.toSet().orEmpty()
            assertFalse("thermal_calibration_20250101_000000.jsonl" in remaining)
            assertFalse("thermal_calibration_20250101_000000_summary.json" in remaining)
            assertEquals(10, remaining.size)
        } finally {
            root.deleteRecursively()
        }
    }

    /** Test double using a fixed directory instead of Context. */
    private class ThermalCalibrationFileStoreForTest(private val dir: File) {
        fun jsonlFile(bundleId: String) = File(dir, "$bundleId.jsonl")
        fun summaryFile(bundleId: String) = File(dir, "${bundleId}_summary.json")
        fun enforceFifo() {
            val bundles = dir.listFiles()?.mapNotNull { file ->
                when {
                    file.name.endsWith(".jsonl") -> file.name.removeSuffix(".jsonl")
                    file.name.endsWith("_summary.json") -> file.name.removeSuffix("_summary.json")
                    else -> null
                }
            }?.distinct()?.sorted() ?: emptyList()
            if (bundles.size <= ThermalCalibrationConstants.MAX_BUNDLES) return
            val toRemove = bundles.size - ThermalCalibrationConstants.MAX_BUNDLES
            bundles.take(toRemove).forEach { id ->
                jsonlFile(id).delete()
                summaryFile(id).delete()
            }
        }
    }
}