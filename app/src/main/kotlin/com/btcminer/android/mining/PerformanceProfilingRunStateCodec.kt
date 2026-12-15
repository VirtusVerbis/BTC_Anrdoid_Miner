package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig
import org.json.JSONArray
import org.json.JSONObject

object PerformanceProfilingRunStateCodec {

    fun toJson(state: PerformanceProfilingRunState): String = JSONObject().apply {
        put("bundleId", state.bundleId)
        put("focus", state.focus.name)
        put("status", state.status.name)
        put("startedAtMs", state.startedAtMs)
        put("frozenConfigJson", state.frozenConfigJson)
        put("envelope", envelopeToJson(state.envelope))
        put("planCpuTrials", JSONArray(state.planCpuTrials.map { PerformanceProfilingJson.trialToJson(it) }))
        put("gpuModes", JSONArray(state.gpuModes.map { it.name }))
        put("gpuLocalSizeMin", state.gpuLocalSizeMin)
        put("gpuLocalSizeMax", state.gpuLocalSizeMax)
        put("estimatedGpuSteps", state.estimatedGpuSteps)
        put("cpuTrialIndex", state.cpuTrialIndex)
        put("gpuModeIndex", state.gpuModeIndex)
        put("gpuModeStates", JSONArray(state.gpuModeStates.map { gpuModeStateToJson(it) }))
        put("pendingGpuTrials", JSONArray(state.pendingGpuTrials.map { PerformanceProfilingJson.trialToJson(it) }))
        state.currentTrial?.let { put("currentTrial", PerformanceProfilingJson.trialToJson(it)) }
        put("warmupStartedAtMs", state.warmupStartedAtMs)
        put("measureStartedAtMs", state.measureStartedAtMs)
        put("stableInRangeTicks", state.stableInRangeTicks)
        put("thermalAbortCountForCurrentTrial", state.thermalAbortCountForCurrentTrial)
        put("referenceCpuHs", state.referenceCpuHs)
        put("referenceGpuHs", state.referenceGpuHs)
        put("runBestCpuHs", state.runBestCpuHs)
        put("runBestGpuHs", state.runBestGpuHs)
        state.bestValidCpuResult?.let { put("bestValidCpuResult", PerformanceProfilingJson.trialResultToJson(it)) }
        state.bestValidGpuResult?.let { put("bestValidGpuResult", PerformanceProfilingJson.trialResultToJson(it)) }
        state.bestValidCpuTrial?.let { put("bestValidCpuTrial", PerformanceProfilingJson.trialToJson(it)) }
        state.bestValidGpuTrial?.let { put("bestValidGpuTrial", PerformanceProfilingJson.trialToJson(it)) }
        put("fastInvalidCpu", JSONArray(state.fastInvalidCpu.map { PerformanceProfilingJson.trialResultToJson(it) }))
        put("fastInvalidGpu", JSONArray(state.fastInvalidGpu.map { PerformanceProfilingJson.trialResultToJson(it) }))
        put("completedCpuSteps", state.completedCpuSteps)
        put("completedGpuSteps", state.completedGpuSteps)
        put("results", JSONArray(state.results.map { PerformanceProfilingJson.trialResultToJson(it) }))
        put("discarded", state.discarded)
    }.toString()

    fun fromJson(json: String): PerformanceProfilingRunState? = try {
        val o = JSONObject(json)
        PerformanceProfilingRunState(
            bundleId = o.getString("bundleId"),
            focus = PerformanceProfilingFocus.valueOf(o.getString("focus")),
            status = PerformanceProfilingRunStatus.valueOf(o.getString("status")),
            startedAtMs = o.getLong("startedAtMs"),
            frozenConfigJson = o.getString("frozenConfigJson"),
            envelope = envelopeFromJson(o.getJSONObject("envelope")),
            planCpuTrials = jsonArrayTrials(o.getJSONArray("planCpuTrials")),
            gpuModes = jsonArrayStrings(o.getJSONArray("gpuModes")).map { GpuSha256Mode.valueOf(it) },
            gpuLocalSizeMin = o.getInt("gpuLocalSizeMin"),
            gpuLocalSizeMax = o.getInt("gpuLocalSizeMax"),
            estimatedGpuSteps = o.getInt("estimatedGpuSteps"),
            cpuTrialIndex = o.getInt("cpuTrialIndex"),
            gpuModeIndex = o.getInt("gpuModeIndex"),
            gpuModeStates = jsonArrayGpuModes(o.getJSONArray("gpuModeStates")),
            pendingGpuTrials = jsonArrayTrials(o.optJSONArray("pendingGpuTrials") ?: JSONArray()),
            currentTrial = o.optJSONObject("currentTrial")?.let { PerformanceProfilingJson.trialFromJson(it) },
            warmupStartedAtMs = o.optLong("warmupStartedAtMs", 0L),
            measureStartedAtMs = o.optLong("measureStartedAtMs", 0L),
            stableInRangeTicks = o.optInt("stableInRangeTicks", 0),
            thermalAbortCountForCurrentTrial = o.optInt("thermalAbortCountForCurrentTrial", 0),
            referenceCpuHs = o.getDouble("referenceCpuHs"),
            referenceGpuHs = o.getDouble("referenceGpuHs"),
            runBestCpuHs = o.optDouble("runBestCpuHs", 0.0),
            runBestGpuHs = o.optDouble("runBestGpuHs", 0.0),
            bestValidCpuResult = o.optJSONObject("bestValidCpuResult")?.let { PerformanceProfilingJson.trialResultFromJson(it) },
            bestValidGpuResult = o.optJSONObject("bestValidGpuResult")?.let { PerformanceProfilingJson.trialResultFromJson(it) },
            bestValidCpuTrial = o.optJSONObject("bestValidCpuTrial")?.let { PerformanceProfilingJson.trialFromJson(it) },
            bestValidGpuTrial = o.optJSONObject("bestValidGpuTrial")?.let { PerformanceProfilingJson.trialFromJson(it) },
            fastInvalidCpu = jsonArrayResults(o.optJSONArray("fastInvalidCpu")),
            fastInvalidGpu = jsonArrayResults(o.optJSONArray("fastInvalidGpu")),
            completedCpuSteps = o.getInt("completedCpuSteps"),
            completedGpuSteps = o.getInt("completedGpuSteps"),
            results = jsonArrayResults(o.getJSONArray("results")),
            discarded = o.optBoolean("discarded", false),
        )
    } catch (_: Exception) {
        null
    }

    fun frozenConfigToJson(config: MiningConfig): String = JSONObject().apply {
        put("stratumUrl", config.stratumUrl)
        put("stratumPort", config.stratumPort)
        put("stratumUser", config.stratumUser)
        put("stratumPass", config.stratumPass)
        put("maxWorkerThreads", config.maxWorkerThreads)
        put("maxIntensityPercent", config.maxIntensityPercent)
        put("cpuSha256Flavor", config.cpuSha256Flavor.name)
        put("gpuEnabled", config.gpuEnabled)
        put("gpuLocalSizeX", config.gpuLocalSizeX)
        put("gpuHashesPerThread", config.gpuHashesPerThread)
        put("gpuUtilizationPercent", config.gpuUtilizationPercent)
        put("gpuSha256Mode", config.gpuSha256Mode.name)
        put("maxBatteryTempC", config.maxBatteryTempC)
        put("maxCpuTempC", config.maxCpuTempC)
        put("maxGpuTempC", config.maxGpuTempC)
        put("wifiOnly", config.wifiOnly)
        put("mineOnlyWhenCharging", config.mineOnlyWhenCharging)
        put("miningThreadPriority", config.miningThreadPriority)
        put("useAdpfPerformanceHints", config.useAdpfPerformanceHints)
        put("useVulkanGlobalQueuePriority", config.useVulkanGlobalQueuePriority)
    }.toString()

    fun parseFrozenConfig(json: String): MiningConfig? = try {
        val o = JSONObject(json)
        MiningConfig(
            stratumUrl = o.getString("stratumUrl"),
            stratumPort = o.getInt("stratumPort"),
            stratumUser = o.getString("stratumUser"),
            stratumPass = o.getString("stratumPass"),
            maxWorkerThreads = o.getInt("maxWorkerThreads"),
            maxIntensityPercent = o.getInt("maxIntensityPercent"),
            cpuSha256Flavor = CpuSha256Flavor.valueOf(o.getString("cpuSha256Flavor")),
            gpuEnabled = o.getBoolean("gpuEnabled"),
            gpuLocalSizeX = o.getInt("gpuLocalSizeX"),
            gpuHashesPerThread = o.getInt("gpuHashesPerThread"),
            gpuUtilizationPercent = o.getInt("gpuUtilizationPercent"),
            gpuSha256Mode = GpuSha256Mode.valueOf(o.getString("gpuSha256Mode")),
            maxBatteryTempC = o.getInt("maxBatteryTempC"),
            maxCpuTempC = o.getInt("maxCpuTempC"),
            maxGpuTempC = o.getInt("maxGpuTempC"),
            wifiOnly = o.optBoolean("wifiOnly", true),
            mineOnlyWhenCharging = o.optBoolean("mineOnlyWhenCharging", false),
            miningThreadPriority = o.optInt("miningThreadPriority", 0),
            useAdpfPerformanceHints = o.optBoolean("useAdpfPerformanceHints", false),
            useVulkanGlobalQueuePriority = o.optBoolean("useVulkanGlobalQueuePriority", false),
        )
    } catch (_: Exception) {
        null
    }

    private fun envelopeToJson(e: PerformanceProfilingFrozenEnvelope): JSONObject = JSONObject().apply {
        put("maxBatteryTempC", e.maxBatteryTempC)
        put("maxCpuTempC", e.maxCpuTempC)
        put("maxGpuTempC", e.maxGpuTempC)
    }

    private fun envelopeFromJson(o: JSONObject) = PerformanceProfilingFrozenEnvelope(
        maxBatteryTempC = o.getInt("maxBatteryTempC"),
        maxCpuTempC = o.getInt("maxCpuTempC"),
        maxGpuTempC = o.getInt("maxGpuTempC"),
    )

    private fun gpuModeStateToJson(s: PerformanceProfilingGpuModeState): JSONObject = JSONObject().apply {
        put("mode", s.mode.name)
        put("testedLocalSizes", JSONArray(s.testedLocalSizes))
        put("localSizeHs", JSONObject().apply {
            s.localSizeHs.forEach { (k, v) -> put(k.toString(), v) }
        })
        put("probesComplete", s.probesComplete)
        put("bestLocalSize", s.bestLocalSize)
        put("hashTrialsQueued", s.hashTrialsQueued)
        put("hashTrialsDone", s.hashTrialsDone)
    }

    private fun jsonArrayGpuModes(arr: JSONArray): List<PerformanceProfilingGpuModeState> =
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val hsObj = o.getJSONObject("localSizeHs")
            val hs = mutableMapOf<Int, Double>()
            hsObj.keys().forEach { key ->
                hs[key.toInt()] = hsObj.getDouble(key)
            }
            PerformanceProfilingGpuModeState(
                mode = GpuSha256Mode.valueOf(o.getString("mode")),
                testedLocalSizes = jsonArrayInts(o.getJSONArray("testedLocalSizes")),
                localSizeHs = hs,
                probesComplete = o.getBoolean("probesComplete"),
                bestLocalSize = o.getInt("bestLocalSize"),
                hashTrialsQueued = o.getBoolean("hashTrialsQueued"),
                hashTrialsDone = o.getBoolean("hashTrialsDone"),
            )
        }

    private fun jsonArrayTrials(arr: JSONArray): List<PerformanceProfilingTrial> =
        (0 until arr.length()).map { PerformanceProfilingJson.trialFromJson(arr.getJSONObject(it)) }

    private fun jsonArrayResults(arr: JSONArray?): List<PerformanceProfilingTrialResult> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { PerformanceProfilingJson.trialResultFromJson(arr.getJSONObject(it)) }
    }

    private fun jsonArrayStrings(arr: JSONArray): List<String> =
        (0 until arr.length()).map { arr.getString(it) }

    private fun jsonArrayInts(arr: JSONArray): List<Int> =
        (0 until arr.length()).map { arr.getInt(it) }
}