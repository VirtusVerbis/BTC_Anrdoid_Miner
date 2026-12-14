package com.btcminer.android.mining

object PerformanceProfilingConstants {
    const val DIR_NAME = "performance_profiling"
    const val PREFS_NAME = "performance_profiling"
    const val REFERENCE_BASELINE_FILE = "reference_baseline.json"

    const val KEY_ACTIVE_BUNDLE_ID = "active_bundle_id"
    const val KEY_PENDING_APPLY_PROMPT = "pending_apply_prompt"
    const val KEY_LATEST_COMPLETED_BUNDLE_ID = "latest_completed_bundle_id"

    const val ACTION_SUMMARY_READY = "com.btcminer.android.mining.PERFORMANCE_PROFILING_SUMMARY_READY"

    const val MAX_COMPLETED_BUNDLES = 5

    /** Brief settle after engine start before sampling. */
    const val WARMUP_MS = 5_000L
    /** Target sustained sample per trial combination. */
    const val MEASURE_MS = 10_000L
    /** Shorter samples are discarded; partial window still usable if ≥ this. */
    const val MIN_VALID_MEASURE_MS = 8_000L
    /**
     * After stable preflight + engine running, wait up to this long for nonce/H/s progress before
     * skipping the trial (`no_hash_output`). Covers screen-off OEM scheduling stalls.
     */
    const val HASH_OUTPUT_GATE_MS = 90_000L

    const val IMPROVEMENT_RATIO = 1.05
    const val ENVELOPE_ENTER_FRACTION = 0.90
    const val ENVELOPE_PRE_FLIGHT_FRACTION = 0.85
    /** ~1 tick/s while engine idle during preflight / thermal pause. */
    const val STABLE_IN_RANGE_TICKS = 60
    /**
     * After this many thermal aborts during warm-up/measure on the same trial, skip to the next
     * planned trial (`invalidReason=thermal_retry_exhausted`). Value is **retries**: initial attempt
     * plus this many re-tries (3 hashing attempts when set to 2).
     */
    const val THERMAL_ABORT_MAX_RETRIES_PER_TRIAL = 2

    const val MAX_GPU_LOCAL_SIZE_PROBES_PER_MODE = 15
    const val GPU_HASHES_PER_THREAD_OPTIONS = 4

    const val STATE_FILE_NAME = "state.json"
}