package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig
import org.json.JSONArray
import org.json.JSONObject

object PerformanceProfilingJson {

    fun referenceBaselineToJson(b: PerformanceProfilingReferenceBaseline): String =
        JSONObject().apply {
            put("cpu", b.cpu?.let { domainBaselineToJson(it) })
            put("gpu", b.gpu?.let { domainBaselineToJson(it) })
        }.toString()

    fun parseReferenceBaseline(json: String): PerformanceProfilingReferenceBaseline {
        val o = JSONObject(json)
        return PerformanceProfilingReferenceBaseline(
            cpu = o.optJSONObject("cpu")?.let { parseDomainBaseline(it) },
            gpu = o.optJSONObject("gpu")?.let { parseDomainBaseline(it) },
        )
    }

    private fun domainBaselineToJson(d: PerformanceProfilingDomainBaseline): JSONObject =
        JSONObject().apply {
            put("sustainedHs", d.sustainedHs)
            put("windowSec", d.windowSec)
            put("configFingerprint", d.configFingerprint)
            put("source", d.source.name)
            put("updatedAtMs", d.updatedAtMs)
        }

    private fun parseDomainBaseline(o: JSONObject): PerformanceProfilingDomainBaseline =
        PerformanceProfilingDomainBaseline(
            sustainedHs = o.getDouble("sustainedHs"),
            windowSec = o.getInt("windowSec"),
            configFingerprint = o.getString("configFingerprint"),
            source = PerformanceProfilingBaselineSource.valueOf(o.getString("source")),
            updatedAtMs = o.getLong("updatedAtMs"),
        )

    fun trialToJson(t: PerformanceProfilingTrial): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("phase", t.phase.name)
        put("kind", t.kind.name)
        put("label", t.label)
        t.maxWorkerThreads?.let { put("maxWorkerThreads", it) }
        t.cpuSha256Flavor?.let { put("cpuSha256Flavor", it.name) }
        t.gpuSha256Mode?.let { put("gpuSha256Mode", it.name) }
        t.gpuLocalSizeX?.let { put("gpuLocalSizeX", it) }
        t.gpuHashesPerThread?.let { put("gpuHashesPerThread", it) }
    }

    fun trialFromJson(o: JSONObject): PerformanceProfilingTrial = PerformanceProfilingTrial(
        id = o.getString("id"),
        phase = PerformanceProfilingPhase.valueOf(o.getString("phase")),
        kind = PerformanceProfilingTrialKind.valueOf(o.getString("kind")),
        label = o.getString("label"),
        maxWorkerThreads = o.optInt("maxWorkerThreads", -1).takeIf { it >= 0 },
        cpuSha256Flavor = o.optString("cpuSha256Flavor", "").takeIf { it.isNotEmpty() }
            ?.let { CpuSha256Flavor.valueOf(it) },
        gpuSha256Mode = o.optString("gpuSha256Mode", "").takeIf { it.isNotEmpty() }
            ?.let { GpuSha256Mode.valueOf(it) },
        gpuLocalSizeX = o.optInt("gpuLocalSizeX", -1).takeIf { it >= 0 },
        gpuHashesPerThread = o.optInt("gpuHashesPerThread", -1).takeIf { it >= 0 },
    )

    fun trialResultToJson(r: PerformanceProfilingTrialResult): JSONObject = JSONObject().apply {
        put("trialId", r.trialId)
        put("valid", r.valid)
        put("fastButInvalid", r.fastButInvalid)
        put("measureMs", r.measureMs)
        put("cpuSustainedHs", r.cpuSustainedHs)
        put("gpuSustainedHs", r.gpuSustainedHs)
        put("cpuPeakHs", r.cpuPeakHs)
        put("gpuPeakHs", r.gpuPeakHs)
        r.invalidReason?.let { put("invalidReason", it) }
    }

    fun trialResultFromJson(o: JSONObject): PerformanceProfilingTrialResult = PerformanceProfilingTrialResult(
        trialId = o.getString("trialId"),
        valid = o.getBoolean("valid"),
        fastButInvalid = o.optBoolean("fastButInvalid", false),
        measureMs = o.getLong("measureMs"),
        cpuSustainedHs = o.getDouble("cpuSustainedHs"),
        gpuSustainedHs = o.getDouble("gpuSustainedHs"),
        cpuPeakHs = o.getDouble("cpuPeakHs"),
        gpuPeakHs = o.getDouble("gpuPeakHs"),
        invalidReason = o.optString("invalidReason", "").takeIf { it.isNotEmpty() },
    )

    fun summaryToJson(s: PerformanceProfilingSummary): String = JSONObject().apply {
        put("bundleId", s.bundleId)
        put("focus", s.focus.name)
        put("completedAtMs", s.completedAtMs)
        put("referenceCpuHs", s.referenceCpuHs)
        put("referenceGpuHs", s.referenceGpuHs)
        put("bestValidCpu", s.bestValidCpu?.let { trialResultToJson(it) })
        put("bestValidGpu", s.bestValidGpu?.let { trialResultToJson(it) })
        put("bestValidCpuTrial", s.bestValidCpuTrial?.let { trialToJson(it) })
        put("bestValidGpuTrial", s.bestValidGpuTrial?.let { trialToJson(it) })
        put("fastInvalidCpu", JSONArray(s.fastInvalidCpu.map { trialResultToJson(it) }))
        put("fastInvalidGpu", JSONArray(s.fastInvalidGpu.map { trialResultToJson(it) }))
        put("notes", s.notes)
    }.toString()

    fun parseSummary(json: String): PerformanceProfilingSummary? = try {
        val o = JSONObject(json)
        PerformanceProfilingSummary(
            bundleId = o.getString("bundleId"),
            focus = PerformanceProfilingFocus.valueOf(o.getString("focus")),
            completedAtMs = o.getLong("completedAtMs"),
            referenceCpuHs = o.getDouble("referenceCpuHs"),
            referenceGpuHs = o.getDouble("referenceGpuHs"),
            bestValidCpu = o.optJSONObject("bestValidCpu")?.let { trialResultFromJson(it) },
            bestValidGpu = o.optJSONObject("bestValidGpu")?.let { trialResultFromJson(it) },
            bestValidCpuTrial = o.optJSONObject("bestValidCpuTrial")?.let { trialFromJson(it) },
            bestValidGpuTrial = o.optJSONObject("bestValidGpuTrial")?.let { trialFromJson(it) },
            fastInvalidCpu = o.optJSONArray("fastInvalidCpu")?.let { arr ->
                (0 until arr.length()).map { trialResultFromJson(arr.getJSONObject(it)) }
            } ?: emptyList(),
            fastInvalidGpu = o.optJSONArray("fastInvalidGpu")?.let { arr ->
                (0 until arr.length()).map { trialResultFromJson(arr.getJSONObject(it)) }
            } ?: emptyList(),
            notes = o.optString("notes", ""),
        )
    } catch (_: Exception) {
        null
    }
}

data class PerformanceProfilingSummary(
    val bundleId: String,
    val focus: PerformanceProfilingFocus,
    val completedAtMs: Long,
    val referenceCpuHs: Double,
    val referenceGpuHs: Double,
    val bestValidCpu: PerformanceProfilingTrialResult?,
    val bestValidGpu: PerformanceProfilingTrialResult?,
    val bestValidCpuTrial: PerformanceProfilingTrial?,
    val bestValidGpuTrial: PerformanceProfilingTrial?,
    val fastInvalidCpu: List<PerformanceProfilingTrialResult>,
    val fastInvalidGpu: List<PerformanceProfilingTrialResult>,
    val notes: String,
)