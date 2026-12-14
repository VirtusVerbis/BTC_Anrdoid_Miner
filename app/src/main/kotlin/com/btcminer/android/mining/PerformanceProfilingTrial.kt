package com.btcminer.android.mining

import com.btcminer.android.config.CpuSha256Flavor
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig

enum class PerformanceProfilingFocus {
    CPU,
    GPU,
    BOTH,
}

enum class PerformanceProfilingPhase {
    CPU,
    GPU,
}

enum class PerformanceProfilingRunStatus {
    IDLE,
    PREFLIGHT,
    WARMUP,
    MEASURING,
    THERMAL_PAUSED,
    USER_STOPPED,
    WAITING_STRATUM,
    COMPLETE,
    ABORTED_BATTERY,
    DISCARDED,
}

enum class PerformanceProfilingTrialKind {
    CPU_CORES_FLAVOR,
    GPU_LOCAL_SIZE_PROBE,
    GPU_HASHES_PER_THREAD,
}

data class PerformanceProfilingTrial(
    val id: String,
    val phase: PerformanceProfilingPhase,
    val kind: PerformanceProfilingTrialKind,
    val label: String,
    val maxWorkerThreads: Int? = null,
    val cpuSha256Flavor: CpuSha256Flavor? = null,
    val gpuSha256Mode: GpuSha256Mode? = null,
    val gpuLocalSizeX: Int? = null,
    val gpuHashesPerThread: Int? = null,
)

data class PerformanceProfilingTrialResult(
    val trialId: String,
    val valid: Boolean,
    val fastButInvalid: Boolean,
    val measureMs: Long,
    val cpuSustainedHs: Double,
    val gpuSustainedHs: Double,
    val cpuPeakHs: Double,
    val gpuPeakHs: Double,
    val invalidReason: String? = null,
)

data class PerformanceProfilingFrozenEnvelope(
    val maxBatteryTempC: Int,
    val maxCpuTempC: Int,
    val maxGpuTempC: Int,
)

fun MiningConfig.perfFingerprint(): String =
    listOf(
        maxWorkerThreads,
        maxIntensityPercent,
        cpuSha256Flavor.name,
        gpuEnabled,
        gpuLocalSizeX,
        gpuHashesPerThread,
        gpuUtilizationPercent,
        gpuSha256Mode.name,
    ).joinToString("|")

fun MiningConfig.applyTrial(trial: PerformanceProfilingTrial): MiningConfig =
    PerformanceProfilingConfigPolicy.engineConfigForTrial(this, trial)

fun MiningConfig.applyTrialUnchecked(trial: PerformanceProfilingTrial): MiningConfig = when (trial.phase) {
    PerformanceProfilingPhase.CPU -> copy(
        gpuEnabled = false,
        maxIntensityPercent = 100,
        maxWorkerThreads = (trial.maxWorkerThreads ?: maxWorkerThreads).coerceAtLeast(1),
        cpuSha256Flavor = trial.cpuSha256Flavor ?: cpuSha256Flavor,
        autoTuningByBatteryTemp = false,
        autoTuningByCpuTemp = false,
        autoTuningByGpuTemp = false,
        hashrateTargetHps = null,
        cpuUsageTargetPercent = null,
    )
    PerformanceProfilingPhase.GPU -> copy(
        maxWorkerThreads = 0,
        gpuEnabled = true,
        maxIntensityPercent = 100,
        gpuUtilizationPercent = 100,
        gpuSha256Mode = trial.gpuSha256Mode ?: gpuSha256Mode,
        gpuLocalSizeX = trial.gpuLocalSizeX ?: gpuLocalSizeX,
        gpuHashesPerThread = trial.gpuHashesPerThread ?: gpuHashesPerThread,
        autoTuningByBatteryTemp = false,
        autoTuningByCpuTemp = false,
        autoTuningByGpuTemp = false,
        hashrateTargetHps = null,
        cpuUsageTargetPercent = null,
    )
}

/** Saved user settings stay in [frozen]; engine uses trial overlay with CPU/GPU forced on per phase. */
object PerformanceProfilingConfigPolicy {

    fun focusNeedsVulkan(focus: PerformanceProfilingFocus): Boolean =
        focus == PerformanceProfilingFocus.GPU || focus == PerformanceProfilingFocus.BOTH

    fun focusIsRunnable(focus: PerformanceProfilingFocus, vulkanAvailable: Boolean): Boolean =
        !focusNeedsVulkan(focus) || vulkanAvailable

    /** Engine/mining config for one trial; does not mutate persisted user Config. */
    fun engineConfigForTrial(frozenUserConfig: MiningConfig, trial: PerformanceProfilingTrial): MiningConfig =
        frozenUserConfig.applyTrialUnchecked(trial)
}