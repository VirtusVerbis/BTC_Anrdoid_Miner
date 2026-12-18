package com.btcminer.android.config

import org.junit.Assert.assertEquals
import org.junit.Test

class MiningConfigGpuChunkTest {

    @Test
    fun clampGpuChunkNonces_snapsToNearestPreset() {
        assertEquals(
            MiningConfig.GPU_CHUNK_NONCES_DEFAULT,
            MiningConfig.clampGpuChunkNonces(3_000_000L),
        )
        assertEquals(
            512L * 1024,
            MiningConfig.clampGpuChunkNonces(600_000L),
        )
    }

    @Test
    fun choiceIndex_roundTrips() {
        MiningConfig.GPU_CHUNK_NONCES_CHOICES.forEachIndexed { index, nonces ->
            val cfg = MiningConfig(gpuChunkNonces = nonces)
            assertEquals(index, cfg.gpuChunkChoiceIndex())
            assertEquals(nonces, MiningConfig.gpuChunkNoncesFromChoiceIndex(index))
        }
    }
}