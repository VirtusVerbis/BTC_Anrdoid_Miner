package com.btcminer.android.mining

object ThermalCalibrationConstants {
    const val DURATION_MS = 180_000L
    const val ANALYSIS_START_MS = 30_000L
    const val ANALYSIS_END_MS = 180_000L
    const val MAX_BUNDLES = 5
    const val RECOMMEND_MARGIN_C = 5
    const val OS_CAP_BASELINE_WINDOW_MS = 30_000L
    const val OS_CAP_DROP_FRACTION = 0.10
    const val OS_CAP_SUSTAIN_TICKS = 3
    const val LOW_P95_FALLBACK_C = 60.0

    const val PREFS_NAME = "thermal_calibration"
    const val KEY_PENDING_APPLY_PROMPT = "pending_apply_prompt"
    const val KEY_LATEST_BUNDLE_ID = "latest_bundle_id"
    const val DIR_NAME = "thermal_calibration"

    /** Sent when [ThermalCalibrationFileStore.writeSummary] completes; MainActivity shows apply dialog. */
    const val ACTION_SUMMARY_READY = "com.btcminer.android.mining.THERMAL_CALIBRATION_SUMMARY_READY"
}