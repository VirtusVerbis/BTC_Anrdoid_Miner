package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.config.MiningConfig
import org.json.JSONObject
import java.io.File

enum class PerformanceProfilingBaselineSource {
    NONE,
    HISTORICAL_SESSION,
    PROFILER_TRIAL,
    USER_RESET,
}

data class PerformanceProfilingDomainBaseline(
    val sustainedHs: Double,
    val windowSec: Int,
    val configFingerprint: String,
    val source: PerformanceProfilingBaselineSource,
    val updatedAtMs: Long,
)

data class PerformanceProfilingReferenceBaseline(
    val cpu: PerformanceProfilingDomainBaseline?,
    val gpu: PerformanceProfilingDomainBaseline?,
)

class PerformanceProfilingBaselineStore(context: Context) {

    private val appContext = context.applicationContext
    private val file: File
        get() {
            val base = appContext.getExternalFilesDir(null)?.let {
                File(it, PerformanceProfilingConstants.DIR_NAME)
            } ?: File(appContext.filesDir, PerformanceProfilingConstants.DIR_NAME)
            if (!base.exists()) base.mkdirs()
            return File(base, PerformanceProfilingConstants.REFERENCE_BASELINE_FILE)
        }

    fun load(): PerformanceProfilingReferenceBaseline {
        if (!file.isFile) return PerformanceProfilingReferenceBaseline(null, null)
        return try {
            PerformanceProfilingJson.parseReferenceBaseline(file.readText())
        } catch (_: Exception) {
            PerformanceProfilingReferenceBaseline(null, null)
        }
    }

    fun cpuSustainedHs(): Double = load().cpu?.sustainedHs?.takeIf { it > 0 } ?: 0.0

    fun gpuSustainedHs(): Double = load().gpu?.sustainedHs?.takeIf { it > 0 } ?: 0.0

    fun tryPromote(
        domain: PerformanceProfilingPhase,
        sustainedHs: Double,
        fingerprint: String,
        source: PerformanceProfilingBaselineSource,
    ): Boolean {
        if (sustainedHs <= 0) return false
        val current = load()
        val existing = when (domain) {
            PerformanceProfilingPhase.CPU -> current.cpu
            PerformanceProfilingPhase.GPU -> current.gpu
        }
        if (existing != null && existing.sustainedHs > 0) {
            if (sustainedHs < existing.sustainedHs * PerformanceProfilingConstants.IMPROVEMENT_RATIO) {
                return false
            }
        }
        val now = System.currentTimeMillis()
        val entry = PerformanceProfilingDomainBaseline(
            sustainedHs = sustainedHs,
            windowSec = (PerformanceProfilingConstants.MEASURE_MS / 1000).toInt(),
            configFingerprint = fingerprint,
            source = source,
            updatedAtMs = now,
        )
        val updated = when (domain) {
            PerformanceProfilingPhase.CPU -> current.copy(cpu = entry)
            PerformanceProfilingPhase.GPU -> current.copy(gpu = entry)
        }
        file.writeText(PerformanceProfilingJson.referenceBaselineToJson(updated))
        return true
    }

    fun seedFromSessionIfEmpty(
        config: MiningConfig,
        sessionAvgCpuHs: Double,
        sessionAvgGpuHs: Double,
    ) {
        val current = load()
        val fp = config.perfFingerprint()
        var cpu = current.cpu
        var gpu = current.gpu
        val now = System.currentTimeMillis()
        val windowSec = (PerformanceProfilingConstants.MEASURE_MS / 1000).toInt()
        if (cpu == null || cpu.sustainedHs <= 0) {
            if (sessionAvgCpuHs > 0 && config.maxWorkerThreads > 0) {
                cpu = PerformanceProfilingDomainBaseline(
                    sustainedHs = sessionAvgCpuHs,
                    windowSec = windowSec,
                    configFingerprint = fp,
                    source = PerformanceProfilingBaselineSource.HISTORICAL_SESSION,
                    updatedAtMs = now,
                )
            }
        }
        if (gpu == null || gpu.sustainedHs <= 0) {
            if (sessionAvgGpuHs > 0 && config.gpuEnabled) {
                gpu = PerformanceProfilingDomainBaseline(
                    sustainedHs = sessionAvgGpuHs,
                    windowSec = windowSec,
                    configFingerprint = fp,
                    source = PerformanceProfilingBaselineSource.HISTORICAL_SESSION,
                    updatedAtMs = now,
                )
            }
        }
        if (cpu != current.cpu || gpu != current.gpu) {
            file.writeText(
                PerformanceProfilingJson.referenceBaselineToJson(
                    PerformanceProfilingReferenceBaseline(cpu, gpu),
                ),
            )
        }
    }

    fun reset() {
        file.writeText(
            PerformanceProfilingJson.referenceBaselineToJson(
                PerformanceProfilingReferenceBaseline(null, null),
            ),
        )
    }
}