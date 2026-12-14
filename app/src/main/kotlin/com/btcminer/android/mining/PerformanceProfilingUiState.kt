package com.btcminer.android.mining

data class PerformanceProfilingUiState(
    val active: Boolean,
    val status: PerformanceProfilingRunStatus,
    val focus: PerformanceProfilingFocus?,
    val cpuProgressPercent: Int?,
    val gpuProgressPercent: Int?,
    val phaseDetail: String,
    /** Human-readable list of pending cool-downs / gates (empty when none or unknown). */
    val waitDetail: String,
    /** Log-style cool-down line, e.g. `stable 42/60` (updates ~1 Hz while service runs). */
    val cooldownTicker: String,
    /** Mining log-style stats + telemetry during warm-up (~1 Hz); empty in other phases. */
    val phaseTelemetry: String,
    val bundleId: String?,
) {
    companion object {
        val HIDDEN = PerformanceProfilingUiState(
            active = false,
            status = PerformanceProfilingRunStatus.IDLE,
            focus = null,
            cpuProgressPercent = null,
            gpuProgressPercent = null,
            phaseDetail = "",
            waitDetail = "",
            cooldownTicker = "",
            phaseTelemetry = "",
            bundleId = null,
        )
    }
}