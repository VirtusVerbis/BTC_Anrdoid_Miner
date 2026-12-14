package com.btcminer.android.mining

import android.content.Context
import org.json.JSONObject

class PerformanceProfilingRecorder(
    context: Context,
    private val bundleId: String,
) {
    private val fileStore = PerformanceProfilingFileStore(context)

    fun appendMeasureTick(
        offsetMs: Long,
        cpuHs: Double,
        gpuHs: Double,
        batteryTempC: Double?,
        snapshot: DeviceTelemetryReader.Snapshot,
        cliffActive: Boolean,
    ) {
        val line = JSONObject().apply {
            put("type", "measure_tick")
            put("offsetMs", offsetMs)
            put("cpuHs", cpuHs)
            put("gpuHs", gpuHs)
            batteryTempC?.let { put("batteryTempC", it) }
            put("cliffActive", cliffActive)
            snapshot.cpuMaxKhz?.let { put("cpuMaxKhz", it) }
            snapshot.gpuMaxHz?.let { put("gpuMaxHz", it) }
            val cpuStats = ComputeThermalControl.domainTempStats(snapshot, ComputeThermalControl.Domain.CPU)
            val gpuStats = ComputeThermalControl.domainTempStats(snapshot, ComputeThermalControl.Domain.GPU)
            cpuStats?.let { put("cpuAvgC", it.avgC) }
            gpuStats?.let { put("gpuAvgC", it.avgC) }
        }.toString()
        fileStore.appendJsonlLine(bundleId, line)
    }

    fun appendTrialResult(result: PerformanceProfilingTrialResult, trial: PerformanceProfilingTrial) {
        val line = JSONObject().apply {
            put("type", "trial_result")
            put("trial", PerformanceProfilingJson.trialToJson(trial))
            put("result", PerformanceProfilingJson.trialResultToJson(result))
        }.toString()
        fileStore.appendJsonlLine(bundleId, line)
    }
}