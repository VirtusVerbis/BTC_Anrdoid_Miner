package com.btcminer.android

import android.util.Log

/**
 * Global switch for app logging. Full debug logging requires [BuildConfig.DEBUG].
 * [BuildConfig.THERMAL_TELEMETRY_LOGS] enables Phase 1 thermal tags on release builds (see [thermalTelemetryTag]).
 * When using a debug build, set ENABLE_DEBUG_LOGS to false to mute non-thermal debug logs.
 * STATS_LOG_INTERVAL_MS: how often hashrate/stats (nonces, accepted, rejected) are logged, in milliseconds.
 */
object AppLog {
    /** Set to false to mute debug logs when using debug build on device; flip back to true when debugging. */
    @PublishedApi
    internal const val ENABLE_DEBUG_LOGS = true

    /** logcat tags emitted for Phase 1 v2 validation (and ThrottleUI on Mining). */
    private val THERMAL_TELEMETRY_TAGS = setOf(
        "ThermalEarly",
        "ThermalV2Shadow",
        "ThermalV2",
        "PrecisionThermal",
        "Mining",
        "GpuDiag",
        "VulkanMiner",
    )

    /** Interval in ms between mining stats log lines (hashrate, nonces, accepted, rejected). */
    const val STATS_LOG_INTERVAL_MS = 1000L

    @JvmStatic
    fun thermalTelemetryTag(tag: String): Boolean = tag in THERMAL_TELEMETRY_TAGS

    @JvmStatic
    inline fun d(tag: String, msg: () -> String) {
        if (shouldEmitDebug(tag)) Log.d(tag, msg())
    }

    @PublishedApi
    internal fun shouldEmitDebug(tag: String): Boolean {
        if (BuildConfig.DEBUG && ENABLE_DEBUG_LOGS) return true
        return BuildConfig.THERMAL_TELEMETRY_LOGS && thermalTelemetryTag(tag)
    }

    @JvmStatic
    inline fun e(tag: String, msg: () -> String) {
        if (BuildConfig.DEBUG) Log.e(tag, msg())
    }
}
