package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.R

object PerformanceProfilingStatusLabels {

    fun label(context: Context, status: PerformanceProfilingRunStatus): String = when (status) {
        PerformanceProfilingRunStatus.PREFLIGHT ->
            context.getString(R.string.performance_profiling_status_preflight)
        PerformanceProfilingRunStatus.WARMUP ->
            context.getString(R.string.performance_profiling_status_warmup)
        PerformanceProfilingRunStatus.MEASURING ->
            context.getString(R.string.performance_profiling_status_measuring)
        PerformanceProfilingRunStatus.THERMAL_PAUSED ->
            context.getString(R.string.performance_profiling_status_cooling)
        PerformanceProfilingRunStatus.WAITING_STRATUM ->
            context.getString(R.string.performance_profiling_status_network)
        PerformanceProfilingRunStatus.USER_STOPPED ->
            context.getString(R.string.performance_profiling_status_user_stopped)
        PerformanceProfilingRunStatus.COMPLETE ->
            context.getString(R.string.performance_profiling_status_complete)
        PerformanceProfilingRunStatus.ABORTED_BATTERY ->
            context.getString(R.string.performance_profiling_status_aborted_battery)
        PerformanceProfilingRunStatus.DISCARDED ->
            context.getString(R.string.performance_profiling_status_discarded)
        PerformanceProfilingRunStatus.IDLE ->
            context.getString(R.string.performance_profiling_status_running)
    }

    fun formatProgressSegment(context: Context, percent: Int?): String =
        if (percent == null) {
            context.getString(R.string.performance_profiling_progress_na)
        } else {
            context.getString(R.string.performance_profiling_progress_percent, percent)
        }

    fun formatWaitItem(context: Context, item: PerformanceProfilingWaitItem): String = when (item.code) {
        PerformanceProfilingWaitItem.CODE_NETWORK ->
            context.getString(R.string.performance_profiling_wait_network)
        PerformanceProfilingWaitItem.CODE_BATTERY_MAX ->
            context.getString(
                R.string.performance_profiling_wait_battery_max,
                item.batteryTempC ?: 0.0,
                item.batteryLimitC?.toInt() ?: 0,
            )
        PerformanceProfilingWaitItem.CODE_BATTERY_SETTLE ->
            context.getString(
                R.string.performance_profiling_wait_battery_settle,
                item.batteryTempC ?: 0.0,
                item.batteryLimitC ?: 0.0,
            )
        PerformanceProfilingWaitItem.CODE_CPU ->
            context.getString(
                R.string.performance_profiling_wait_cpu,
                item.domainAvgC ?: 0.0,
                item.domainLimitC ?: 0.0,
            )
        PerformanceProfilingWaitItem.CODE_GPU ->
            context.getString(
                R.string.performance_profiling_wait_gpu,
                item.domainAvgC ?: 0.0,
                item.domainLimitC ?: 0.0,
            )
        PerformanceProfilingWaitItem.CODE_ENGINE_STOPPING ->
            context.getString(R.string.performance_profiling_wait_engine_stopping)
        PerformanceProfilingWaitItem.CODE_ENGINE_STARTING ->
            context.getString(R.string.performance_profiling_wait_engine_starting)
        PerformanceProfilingWaitItem.CODE_STABLE -> {
            val need = item.stableTicksNeed ?: PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
            val ticks = item.stableTicks ?: 0
            val secsLeft = (need - ticks).coerceAtLeast(0)
            context.getString(
                R.string.performance_profiling_wait_stable,
                secsLeft,
                ticks,
                need,
            )
        }
        else -> item.code
    }

    fun formatWaitDetail(context: Context, items: List<PerformanceProfilingWaitItem>): String {
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { "• ${formatWaitItem(context, it)}" }
    }

    fun statusLineWithCooldownTicker(
        context: Context,
        status: PerformanceProfilingRunStatus,
        cooldownTicker: String,
        waitDetail: String = "",
        phaseTelemetry: String = "",
    ): String {
        val base = label(context, status)
        val lines = mutableListOf<String>()
        lines += base
        if (cooldownTicker.isNotBlank()) {
            lines += cooldownTicker
        } else if (waitDetail.isNotBlank()) {
            lines += waitDetail.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }
        if (phaseTelemetry.isNotBlank()) {
            lines += phaseTelemetry.lines()
        }
        return if (lines.size == 1) lines.single() else lines.joinToString("\n")
    }

    fun statusWithWaits(
        context: Context,
        status: PerformanceProfilingRunStatus,
        waitDetail: String,
    ): String {
        val base = label(context, status)
        if (waitDetail.isBlank()) return base
        return when (status) {
            PerformanceProfilingRunStatus.THERMAL_PAUSED ->
                context.getString(R.string.performance_profiling_status_cooling_with_waits, waitDetail)
            PerformanceProfilingRunStatus.PREFLIGHT ->
                context.getString(R.string.performance_profiling_status_preflight_with_waits, waitDetail)
            PerformanceProfilingRunStatus.WAITING_STRATUM ->
                context.getString(R.string.performance_profiling_status_network_with_waits, waitDetail)
            else ->
                context.getString(R.string.performance_profiling_status_with_waits, base, waitDetail)
        }
    }
}