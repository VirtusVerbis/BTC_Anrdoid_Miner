package com.btcminer.gpulab

/** Matches [com.btcminer.android.config.MiningConfig.GPU_CHUNK_NONCES_CHOICES]. */
object GpuLabChunkPresets {
    val CHUNK_NONCES = longArrayOf(
        2L * 1024 * 1024,
        1L * 1024 * 1024,
        512L * 1024,
        256L * 1024,
    )

    val CHUNK_LABELS = arrayOf("2M", "1M", "512k", "256k")

    val GPU_SHA256_ORDINALS = intArrayOf(0, 1, 2, 3)

    val GPU_SHA256_LABELS = arrayOf(
        "GPU_FULL (0)",
        "GPU_MIDSTATE (1)",
        "GPU_UVEC4_MIDSTATE (2)",
        "GPU_UVEC2_MIDSTATE (3)",
    )
}