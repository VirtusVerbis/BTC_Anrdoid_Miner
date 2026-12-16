package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.R
import com.btcminer.android.util.NumberFormatUtils
import java.util.Locale
/** Sectioned bottom-sheet body for live mining telemetry + throttle lanes. */
object TelemetrySheetContent {

    data class Inputs(
        val miningStatus: MiningStatus?,
        val snapshot: DeviceTelemetryReader.Snapshot,
        val lanes: ThrottleLaneUiSnapshot?,
        val autoTune: AutoTuneUiState?,
        val cpuRow: HashRateDisplay.RowStatus,
        val gpuRow: HashRateDisplay.RowStatus,
        val cpuRateHs: Double,
        val gpuRateHs: Double,
        val precision: PrecisionThermalUiSnapshot? = null,
    )

    fun formatBody(context: Context, inputs: Inputs): String = buildString {
        appendLine(formatStatusLine(context, inputs.miningStatus))
        appendLine()
        appendSectionDevice(context, inputs)
        appendLine()
        appendSectionCpu(context, inputs)
        appendLine()
        appendSectionGpu(context, inputs)
    }.trimEnd()

    private fun formatStatusLine(context: Context, status: MiningStatus?): String {
        if (status == null) {
            return context.getString(R.string.telemetry_sheet_status_service_disconnected)
        }
        val stateLabel = when (status.state) {
            MiningStatus.State.Idle -> context.getString(R.string.telemetry_sheet_status_idle)
            MiningStatus.State.Connecting -> context.getString(R.string.telemetry_sheet_status_connecting)
            MiningStatus.State.Mining -> context.getString(R.string.telemetry_sheet_status_mining)
            MiningStatus.State.Error -> context.getString(R.string.telemetry_sheet_status_error)
        }
        val pool = if (status.connectionLost) {
            context.getString(R.string.telemetry_sheet_pool_reconnecting)
        } else {
            context.getString(R.string.telemetry_sheet_pool_ok)
        }
        return context.getString(R.string.telemetry_sheet_status_format, stateLabel, pool)
    }

    private fun StringBuilder.appendSectionDevice(context: Context, inputs: Inputs) {
        appendLine(context.getString(R.string.telemetry_sheet_section_device))
        val snap = inputs.snapshot
        if (snap.access != DeviceTelemetryReader.SysfsAccess.OK) {
            appendLine(context.getString(R.string.telemetry_sheet_sysfs_format, sysfsLabel(snap.access)))
        }
        appendLine(
            context.getString(
                R.string.telemetry_sheet_skin_format,
                snap.skinC?.let { DeviceTelemetryFormat.formatTempC(it) }
                    ?: DeviceTelemetryFormat.UNAVAILABLE,
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_batt_sysfs_format,
                snap.batterySysfsC?.let { DeviceTelemetryFormat.formatTempC(it) }
                    ?: DeviceTelemetryFormat.UNAVAILABLE,
            ),
        )
        if (inputs.lanes == null) {
            appendLine(context.getString(R.string.telemetry_sheet_throttle_unavailable))
            return
        }
        val lanes = inputs.lanes
        val auto = inputs.autoTune
        appendLine(
            context.getString(
                R.string.telemetry_sheet_applied_throttle_format,
                lanes.appliedSleepMs,
            ),
        )
        val tagsLine = formatActiveTagsLine(context, lanes)
        appendLine(context.getString(R.string.telemetry_sheet_active_tags_format, tagsLine))
        if (auto != null && auto.configuredSources.isNotEmpty()) {
            val dir = when (auto.directionForDisplay) {
                MiningForegroundService.AUTO_TUNING_DIRECTION_DECREASING ->
                    context.getString(R.string.telemetry_sheet_direction_dec)
                MiningForegroundService.AUTO_TUNING_DIRECTION_INCREASING ->
                    context.getString(R.string.telemetry_sheet_direction_inc)
                else -> context.getString(R.string.telemetry_sheet_direction_none)
            }
            appendLine(context.getString(R.string.telemetry_sheet_direction_format, dir))
        }
    }

    private fun StringBuilder.appendSectionCpu(context: Context, inputs: Inputs) {
        appendLine(context.getString(R.string.telemetry_sheet_section_cpu))
        appendLine(
            context.getString(
                R.string.telemetry_sheet_hash_rate_format,
                formatHashRow(context, inputs.cpuRow, inputs.cpuRateHs),
            ),
        )
        val snap = inputs.snapshot
        appendLine(
            context.getString(
                R.string.telemetry_sheet_cpuss_format,
                DeviceTelemetryFormat.formatTempRange(snap.cpussTempsC),
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_cpu_temps_format,
                DeviceTelemetryFormat.formatTempRange(snap.cpuTempsC),
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_cpu_clk_format,
                DeviceTelemetryFormat.formatCpuClk(snap.cpuCurKhz, snap.cpuMaxKhz),
            ),
        )
        val lanes = inputs.lanes
        if (lanes == null) return
        appendLine(
            context.getString(
                R.string.telemetry_sheet_lane_applied_format,
                lanes.cpuAppliedSleepMs,
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_lanes_format,
                formatCpuLanesLine(context, lanes),
            ),
        )
        appendLine(formatCpuHybridLine(lanes))
        appendPrecisionBlock(context, inputs.precision?.cpuEnabled == true, inputs.precision?.cpu)
    }

    private fun StringBuilder.appendSectionGpu(context: Context, inputs: Inputs) {
        appendLine(context.getString(R.string.telemetry_sheet_section_gpu))
        appendLine(
            context.getString(
                R.string.telemetry_sheet_hash_rate_format,
                formatHashRow(context, inputs.gpuRow, inputs.gpuRateHs),
            ),
        )
        val snap = inputs.snapshot
        appendLine(
            context.getString(
                R.string.telemetry_sheet_gpuss_format,
                DeviceTelemetryFormat.formatTempRange(snap.gpussTempsC),
            ),
        )
        if (snap.gpuTempsC.isNotEmpty()) {
            appendLine(
                context.getString(
                    R.string.telemetry_sheet_gpu_temps_format,
                    DeviceTelemetryFormat.formatTempRange(snap.gpuTempsC),
                ),
            )
        }
        appendLine(
            context.getString(
                R.string.telemetry_sheet_gpu_clk_format,
                DeviceTelemetryFormat.formatGpuClk(snap.gpuCurHz, snap.gpuMaxHz),
            ),
        )
        val lanes = inputs.lanes
        if (lanes == null) return
        appendLine(
            context.getString(
                R.string.telemetry_sheet_lane_applied_format,
                lanes.gpuAppliedSleepMs,
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_lanes_format,
                formatGpuLanesLine(context, lanes),
            ),
        )
        appendLine(formatGpuHybridLine(lanes))
        appendPrecisionBlock(context, inputs.precision?.gpuEnabled == true, inputs.precision?.gpu)
    }

    private fun StringBuilder.appendPrecisionBlock(
        context: Context,
        enabled: Boolean,
        telemetry: PrecisionThermalControl.Telemetry?,
    ) {
        if (!enabled) return
        if (telemetry == null) {
            appendLine(context.getString(R.string.telemetry_sheet_precision_waiting))
            return
        }
        appendLine(
            context.getString(
                R.string.telemetry_sheet_precision_line1_format,
                telemetry.controlTempC,
                telemetry.setpointC,
                telemetry.deltaC,
                telemetry.sleepMs,
                telemetry.baselineSleepMs,
            ),
        )
        appendLine(
            context.getString(
                R.string.telemetry_sheet_precision_line2_format,
                telemetry.piP,
                telemetry.piI,
                telemetry.piD,
                telemetry.escBiasMs,
                telemetry.escAmplitudeMs,
                telemetry.escPhaseRad,
                telemetry.outerMode,
            ),
        )
        val hs = String.format(Locale.US, "%.3e", telemetry.domainHs)
        appendLine(
            context.getString(
                R.string.telemetry_sheet_precision_flags_format,
                hs,
                if (telemetry.earlyBlocksOuter) 1 else 0,
                if (telemetry.atCliff) 1 else 0,
                if (telemetry.settled) 1 else 0,
            ),
        )
    }

    private fun formatActiveTagsLine(context: Context, lanes: ThrottleLaneUiSnapshot): String {
        val entries = listOf(
            AutoTuneUiState.ActiveTag.BATTERY to lanes.batterySleepMs,
            AutoTuneUiState.ActiveTag.CPU_CLIFF to lanes.cpuCliffSleepMs,
            AutoTuneUiState.ActiveTag.CPU_EARLY to lanes.cpuEarlySleepMs,
            AutoTuneUiState.ActiveTag.GPU_CLIFF to lanes.gpuCliffSleepMs,
            AutoTuneUiState.ActiveTag.GPU_EARLY to lanes.gpuEarlySleepMs,
            AutoTuneUiState.ActiveTag.HASH to lanes.hashrateSleepMs,
            AutoTuneUiState.ActiveTag.CPU_PCT to lanes.cpuUtilSleepMs,
            AutoTuneUiState.ActiveTag.CPU_PKG to lanes.cpuPackageSleepMs,
        ).filter { it.second > 0L }.sortedByDescending { it.second }
        return formatLaneEntries(context, entries)
    }

    private fun formatCpuLanesLine(context: Context, lanes: ThrottleLaneUiSnapshot): String {
        val entries = listOf(
            AutoTuneUiState.ActiveTag.BATTERY to lanes.batterySleepMs,
            AutoTuneUiState.ActiveTag.CPU_CLIFF to lanes.cpuCliffSleepMs,
            AutoTuneUiState.ActiveTag.CPU_EARLY to lanes.cpuEarlySleepMs,
            AutoTuneUiState.ActiveTag.HASH to lanes.hashrateSleepMs,
            AutoTuneUiState.ActiveTag.CPU_PCT to lanes.cpuUtilSleepMs,
            AutoTuneUiState.ActiveTag.CPU_PKG to lanes.cpuPackageSleepMs,
        ).filter { it.second > 0L }
        return formatLaneEntries(context, entries)
    }

    private fun formatGpuLanesLine(context: Context, lanes: ThrottleLaneUiSnapshot): String {
        val entries = listOf(
            AutoTuneUiState.ActiveTag.BATTERY to lanes.batterySleepMs,
            AutoTuneUiState.ActiveTag.GPU_CLIFF to lanes.gpuCliffSleepMs,
            AutoTuneUiState.ActiveTag.GPU_EARLY to lanes.gpuEarlySleepMs,
            AutoTuneUiState.ActiveTag.HASH to lanes.hashrateSleepMs,
        ).filter { it.second > 0L }
        return formatLaneEntries(context, entries)
    }

    private fun formatLaneEntries(
        context: Context,
        entries: List<Pair<AutoTuneUiState.ActiveTag, Long>>,
    ): String {
        if (entries.isEmpty()) {
            return context.getString(R.string.telemetry_sheet_none_active)
        }
        val sep = context.getString(R.string.telemetry_sheet_tag_sep)
        return entries.joinToString(separator = sep) { (tag, ms) ->
            "${ThrottleActiveTagLabels.label(context, tag)} $ms"
        }
    }

    private fun formatHashRow(
        context: Context,
        row: HashRateDisplay.RowStatus,
        rateHs: Double,
    ): String = when (row) {
        HashRateDisplay.RowStatus.Hashing ->
            "${NumberFormatUtils.formatHashrateWithSpaces(rateHs)} H/s"
        HashRateDisplay.RowStatus.Initializing -> context.getString(R.string.hash_rate_initializing)
        HashRateDisplay.RowStatus.Off -> DeviceTelemetryFormat.UNAVAILABLE
    }

    private fun formatCpuHybridLine(lanes: ThrottleLaneUiSnapshot): String {
        val pkgActive = lanes.cpuPackageSleepMs > 0L
        return "hybrid: allow=${tri(lanes.cpuHybridAllowFull)} deferHunt=${tri(lanes.cpuHybridDeferHunt)} pkgActive=$pkgActive"
    }

    private fun formatGpuHybridLine(lanes: ThrottleLaneUiSnapshot): String {
        val couple = when (lanes.gpuEarlyCoupleSkip) {
            true -> "skip"
            false -> "follow"
            null -> "na"
        }
        return "hybrid: allow=${tri(lanes.gpuHybridAllowFull)} deferHunt=${tri(lanes.gpuHybridDeferHunt)} couple=$couple"
    }

    private fun tri(v: Boolean?): String = when (v) {
        true -> "true"
        false -> "false"
        null -> "na"
    }

    private fun sysfsLabel(access: DeviceTelemetryReader.SysfsAccess): String = when (access) {
        DeviceTelemetryReader.SysfsAccess.OK -> "ok"
        DeviceTelemetryReader.SysfsAccess.PARTIAL -> "partial"
        DeviceTelemetryReader.SysfsAccess.DENIED -> "denied"
    }
}