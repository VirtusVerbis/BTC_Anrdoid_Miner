package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import org.json.JSONArray
import org.json.JSONObject

internal object ThermalCalibrationJson {

    fun tickToJson(tick: ThermalCalibrationTick): String = tickToObject(tick).toString()

    fun tickToObject(tick: ThermalCalibrationTick): JSONObject = JSONObject().apply {
        put("tMs", tick.offsetMs)
        put("phase", tick.phase)
        put("batteryApiC", tick.batteryApiC)
        put("hashrateHs", tick.hashrateHs)
        put("zones", JSONArray().apply {
            for (z in tick.zones) {
                put(JSONObject().apply {
                    put("type", z.type)
                    put("group", z.group.name)
                    put("zoneId", z.zoneId)
                    if (z.cluster != null) put("cluster", z.cluster)
                    if (z.core != null) put("core", z.core)
                    put("tempC", z.tempC)
                })
            }
        })
        put("cpuClk", JSONObject().apply {
            put("curMhz", tick.cpuCurMhz)
            put("maxMhz", tick.cpuMaxMhz)
        })
        put("gpuClk", JSONObject().apply {
            put("curMhz", tick.gpuCurMhz)
            put("maxMhz", tick.gpuMaxMhz)
        })
        put("cpuPolicies", JSONArray().apply {
            for (p in tick.cpuPolicies) {
                put(JSONObject().apply {
                    put("policy", p.policyId)
                    put("curMhz", p.curMhz)
                    put("maxMhz", p.maxMhz)
                })
            }
        })
        put("shadow", JSONObject().apply {
            put("wouldThrottleCpu", tick.shadowWouldThrottleCpu)
            put("wouldThrottleGpu", tick.shadowWouldThrottleGpu)
            put("wouldStopCpu", tick.shadowWouldStopCpu)
            put("wouldStopGpu", tick.shadowWouldStopGpu)
            put("wouldEarlyWarnCpu", tick.shadowWouldEarlyWarnCpu)
            put("wouldEarlyWarnGpu", tick.shadowWouldEarlyWarnGpu)
            put("wouldCliffCpu", tick.shadowWouldCliffCpu)
            put("wouldCliffGpu", tick.shadowWouldCliffGpu)
        })
    }

    fun summaryToJson(summary: ThermalCalibrationSummary): String = JSONObject().apply {
        put("bundleId", summary.bundleId)
        put("deviceManufacturer", summary.deviceManufacturer)
        put("deviceModel", summary.deviceModel)
        put("deviceProduct", summary.deviceProduct)
        put("durationMs", summary.durationMs)
        put("tickCount", summary.tickCount)
        put("shadowStopTicks", summary.shadowStopTicks)
        put("shadowThrottleTicks", summary.shadowThrottleTicks)
        put("shadowEarlyWarningTicks", summary.shadowEarlyWarningTicks)
        put("shadowCliffTicks", summary.shadowCliffTicks)
        put("recommendedMaxCpuTempC", summary.recommendedMaxCpuTempC)
        put("recommendedMaxGpuTempC", summary.recommendedMaxGpuTempC)
        put("recommendedEarlyFullThrottlePeakC", summary.recommendedEarlyFullThrottlePeakC)
        put("recommendationNote", summary.recommendationNote)
        put("zones", JSONArray().apply {
            for (z in summary.zoneStats) {
                put(JSONObject().apply {
                    put("type", z.type)
                    put("minC", z.minC)
                    put("maxC", z.maxC)
                    put("meanC", z.meanC)
                    put("secondsAtOrAbove80", z.secondsAtOrAbove80)
                })
            }
        })
        put("domain", JSONObject().apply {
            put("cpuP95ControlC", summary.cpuP95ControlC)
            put("cpuP50ControlC", summary.cpuP50ControlC)
            put("cpuSpreadControlC", summary.cpuSpreadControlC)
            put("cpuMaxControlC", summary.cpuMaxControlC)
            put("gpuP95ControlC", summary.gpuP95ControlC)
            put("gpuP50ControlC", summary.gpuP50ControlC)
            put("gpuSpreadControlC", summary.gpuSpreadControlC)
            put("gpuMaxControlC", summary.gpuMaxControlC)
        })
        summary.osCapCpu?.let { put("osCapCpu", osCapToJson(it)) }
        summary.osCapGpu?.let { put("osCapGpu", osCapToJson(it)) }
        put("jsonlFile", summary.jsonlFileName)
    }.toString()

    fun parseSummary(json: String): ThermalCalibrationSummary? {
        return try {
            val o = JSONObject(json)
            ThermalCalibrationSummary(
                bundleId = o.getString("bundleId"),
                deviceManufacturer = o.optString("deviceManufacturer", ""),
                deviceModel = o.optString("deviceModel", ""),
                deviceProduct = o.optString("deviceProduct", ""),
                durationMs = o.getLong("durationMs"),
                tickCount = o.getInt("tickCount"),
                shadowStopTicks = o.getInt("shadowStopTicks"),
                shadowThrottleTicks = o.getInt("shadowThrottleTicks"),
                shadowEarlyWarningTicks = o.optInt("shadowEarlyWarningTicks", 0),
                shadowCliffTicks = o.optInt("shadowCliffTicks", 0),
                recommendedMaxCpuTempC = o.optInt("recommendedMaxCpuTempC", MiningConfig.COMPUTE_TEMP_DEFAULT_CPU_C),
                recommendedMaxGpuTempC = o.optInt("recommendedMaxGpuTempC", MiningConfig.COMPUTE_TEMP_DEFAULT_GPU_C),
                recommendedEarlyFullThrottlePeakC = o.optInt(
                    "recommendedEarlyFullThrottlePeakC",
                    MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C,
                ),
                recommendationNote = o.optString("recommendationNote", ""),
                zoneStats = emptyList(),
                cpuP95ControlC = domainDouble(o, "cpuP95ControlC"),
                cpuP50ControlC = domainDouble(o, "cpuP50ControlC"),
                cpuSpreadControlC = domainDouble(o, "cpuSpreadControlC"),
                cpuMaxControlC = domainDouble(o, "cpuMaxControlC"),
                gpuP95ControlC = domainDouble(o, "gpuP95ControlC"),
                gpuP50ControlC = domainDouble(o, "gpuP50ControlC"),
                gpuSpreadControlC = domainDouble(o, "gpuSpreadControlC"),
                gpuMaxControlC = domainDouble(o, "gpuMaxControlC"),
                osCapCpu = null,
                osCapGpu = null,
                jsonlFileName = o.optString("jsonlFile", ""),
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun domainDouble(summaryRoot: JSONObject, key: String): Double =
        summaryRoot.optJSONObject("domain")?.optDouble(key) ?: Double.NaN

    private fun osCapToJson(cap: ThermalCalibrationOsCapEvent): JSONObject = JSONObject().apply {
        put("firstOffsetMs", cap.firstOffsetMs)
        put("maxMhzBefore", cap.maxMhzBefore)
        put("maxMhzAfter", cap.maxMhzAfter)
        put("cpuP95AtEvent", cap.controlP95AtEvent)
        put("zonePeakAtEvent", cap.zonePeakAtEvent)
    }
}

data class ThermalCalibrationTick(
    val offsetMs: Long,
    val phase: String,
    val batteryApiC: Double?,
    val hashrateHs: Double,
    val zones: List<ThermalCalibrationZoneSample>,
    val cpuCurMhz: Double?,
    val cpuMaxMhz: Double?,
    val gpuCurMhz: Double?,
    val gpuMaxMhz: Double?,
    val cpuPolicies: List<ThermalCalibrationPolicyClock>,
    val shadowWouldThrottleCpu: Boolean,
    val shadowWouldThrottleGpu: Boolean,
    val shadowWouldStopCpu: Boolean,
    val shadowWouldStopGpu: Boolean,
    val shadowWouldEarlyWarnCpu: Boolean = false,
    val shadowWouldEarlyWarnGpu: Boolean = false,
    val shadowWouldCliffCpu: Boolean = false,
    val shadowWouldCliffGpu: Boolean = false,
)

data class ThermalCalibrationZoneSample(
    val type: String,
    val group: ThermalSensorGroup,
    val zoneId: Int?,
    val cluster: Int?,
    val core: Int?,
    val tempC: Double,
)

data class ThermalCalibrationPolicyClock(
    val policyId: Int,
    val curMhz: Double?,
    val maxMhz: Double?,
)

data class ThermalCalibrationZoneStats(
    val type: String,
    val minC: Double,
    val maxC: Double,
    val meanC: Double,
    val secondsAtOrAbove80: Int,
)

data class ThermalCalibrationOsCapEvent(
    val firstOffsetMs: Long,
    val maxMhzBefore: Double,
    val maxMhzAfter: Double,
    val controlP95AtEvent: Double,
    val zonePeakAtEvent: Double,
)

data class ThermalCalibrationSummary(
    val bundleId: String,
    val deviceManufacturer: String,
    val deviceModel: String,
    val deviceProduct: String,
    val durationMs: Long,
    val tickCount: Int,
    val shadowStopTicks: Int,
    val shadowThrottleTicks: Int,
    val shadowEarlyWarningTicks: Int = 0,
    val shadowCliffTicks: Int = 0,
    val recommendedMaxCpuTempC: Int,
    val recommendedMaxGpuTempC: Int,
    val recommendedEarlyFullThrottlePeakC: Int = MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C,
    val recommendationNote: String,
    val zoneStats: List<ThermalCalibrationZoneStats>,
    val cpuP95ControlC: Double,
    val cpuP50ControlC: Double = Double.NaN,
    val cpuSpreadControlC: Double = Double.NaN,
    val cpuMaxControlC: Double,
    val gpuP95ControlC: Double,
    val gpuP50ControlC: Double = Double.NaN,
    val gpuSpreadControlC: Double = Double.NaN,
    val gpuMaxControlC: Double,
    val osCapCpu: ThermalCalibrationOsCapEvent?,
    val osCapGpu: ThermalCalibrationOsCapEvent?,
    val jsonlFileName: String,
)