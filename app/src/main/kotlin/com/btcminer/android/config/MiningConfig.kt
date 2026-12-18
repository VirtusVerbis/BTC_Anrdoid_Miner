package com.btcminer.android.config

/**
 * Mining configuration persisted via [MiningConfigRepository].
 * All credential and pool data stored encrypted (EncryptedSharedPreferences + Keystore).
 */
data class MiningConfig(
    val stratumUrl: String = "",
    val stratumPort: Int = 3333,
    val stratumUser: String = "",
    val stratumPass: String = "",
    val bitcoinAddress: String = "",
    val lightningAddress: String = "",
    val workerName: String = "",
    val wifiOnly: Boolean = true,
    val mineOnlyWhenCharging: Boolean = false,
    val maxIntensityPercent: Int = 75,
    val maxWorkerThreads: Int = 4,
    val statusUpdateIntervalMs: Int = 1000,
    val batteryTempFahrenheit: Boolean = false,
    val maxBatteryTempC: Int = 30,
    val autoTuningByBatteryTemp: Boolean = false,
    val maxCpuTempC: Int = COMPUTE_TEMP_DEFAULT_CPU_C,
    val maxGpuTempC: Int = COMPUTE_TEMP_DEFAULT_GPU_C,
    val autoTuningByCpuTemp: Boolean = false,
    val autoTuningByGpuTemp: Boolean = false,
    /** Fast-sensor PI/ESC auto-tune; requires [autoTuningByCpuTemp] and CPU thermal sysfs. */
    val precisionTuningByCpuTemp: Boolean = false,
    /** Fast-sensor PI/ESC auto-tune; requires [autoTuningByGpuTemp] and GPU thermal sysfs. */
    val precisionTuningByGpuTemp: Boolean = false,
    /** When both CPU+GPU mine: optional shared package backoff on both lanes. */
    val precisionPackageBiasEnabled: Boolean = false,
    /**
     * Unified thermal control v2: when true (and [unifiedThermalV2PrerequisitesMet]),
     * [com.btcminer.android.mining.ThermalV2Coordinator] owns CPU/GPU throttle apply
     * (no 240 s legacy cliff hammer; hashrate/CPU-util lanes not applied).
     * Requires auto-tune for active hashing domains; dual-mining requires both CPU and GPU auto-tune.
     */
    val unifiedThermalControlV2: Boolean = false,
    /**
     * Max throttle sleep after each nonce chunk (seconds). Applies to v2 apply and worker [ThrottleSleep].
     * Presets: 5 / 10 / 20 / 30. Higher = cooler, lower hash average.
     */
    val throttleChunkCapSec: Int = THROTTLE_CHUNK_CAP_SEC_DEFAULT,
    /** When set, outlier early full-throttle uses this peak °C instead of the global default. */
    val earlyFullThrottlePeakC: Int? = null,
    /** When true, GPU mining is enabled via Vulkan compute. */
    val gpuEnabled: Boolean = false,
    /** Threads per workgroup (local_size_x); used only when [gpuEnabled]. */
    val gpuLocalSizeX: Int = GPU_LOCAL_SIZE_X_DEFAULT,
    /** Scalar hashes each GPU thread runs per invocation (1, 2, 4, or 8). */
    val gpuHashesPerThread: Int = GPU_HASHES_PER_THREAD_DEFAULT,
    val gpuUtilizationPercent: Int = 75,
    /** Nonces scanned per GPU worker chunk (CPU uses separate fixed chunk size). */
    val gpuChunkNonces: Long = GPU_CHUNK_NONCES_DEFAULT,
    val usePartialWakeLock: Boolean = false,
    /** When true, performance profiling keeps the display on (dim) so CPU workers stay scheduled on strict OEMs. */
    val profilingKeepScreenOn: Boolean = false,
    val useLegacyAlarm: Boolean = false,
    val miningThreadPriority: Int = 0,
    /** API 31+ ADPF hint session while mining (experimental). */
    val useAdpfPerformanceHints: Boolean = false,
    /** Request VK_EXT_global_priority HIGH on compute queue when supported (experimental). */
    val useVulkanGlobalQueuePriority: Boolean = false,
    val alarmWakeIntervalSec: Int = 60,
    val cpuSha256Flavor: CpuSha256Flavor = CpuSha256Flavor.SCALAR,
    val gpuSha256Mode: GpuSha256Mode = GpuSha256Mode.GPU_FULL,
) {
    fun isValidForMining(): Boolean =
        stratumUrl.isNotBlank() && stratumUser.isNotBlank()

    fun resolveEarlyFullThrottlePeakC(): Int =
        earlyFullThrottlePeakC?.let { MiningConfig.clampEarlyFullThrottlePeakC(it) }
            ?: MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C

    /** True when at least one of CPU worker threads or GPU mining is configured. */
    fun hasActiveHashingConfig(): Boolean = maxWorkerThreads > 0 || gpuEnabled

    /** CPU and GPU both configured to hash. */
    fun isDualMining(): Boolean = maxWorkerThreads > 0 && gpuEnabled

    /**
     * Whether [unifiedThermalControlV2] prerequisites are satisfied for the current hashing layout.
     * Dual-mining requires both compute auto-tunes; single-domain requires that domain's auto-tune.
     */
    fun unifiedThermalV2PrerequisitesMet(): Boolean {
        if (!unifiedThermalControlV2) return true
        return if (isDualMining()) {
            autoTuningByCpuTemp && autoTuningByGpuTemp
        } else {
            when {
                maxWorkerThreads > 0 -> autoTuningByCpuTemp
                gpuEnabled -> autoTuningByGpuTemp
                else -> true
            }
        }
    }

    /** Save-time validation for unified v2 master toggle. */
    fun validateUnifiedThermalV2ForSave(): Boolean = unifiedThermalV2PrerequisitesMet()

    /** Clamp [gpuLocalSizeX] to device limits (step 32). */
    fun clampedGpuLocalSizeX(deviceMax: Int): Int =
        clampGpuLocalSizeX(gpuLocalSizeX, deviceMax)

    fun throttleChunkCapMs(): Long = throttleChunkCapMsFromSec(throttleChunkCapSec)

    fun throttleChunkCapChoiceIndex(): Int {
        val idx = THROTTLE_CHUNK_CAP_SEC_CHOICES.indexOf(clampThrottleChunkCapSec(throttleChunkCapSec))
        return if (idx >= 0) idx else THROTTLE_CHUNK_CAP_SEC_CHOICES.indexOf(THROTTLE_CHUNK_CAP_SEC_DEFAULT)
    }

    fun gpuChunkChoiceIndex(): Int {
        val clamped = clampGpuChunkNonces(gpuChunkNonces)
        val idx = GPU_CHUNK_NONCES_CHOICES.indexOf(clamped)
        return if (idx >= 0) idx else GPU_CHUNK_NONCES_CHOICES.indexOf(GPU_CHUNK_NONCES_DEFAULT)
    }

    companion object {
        /** Max lengths for config strings to avoid abuse and storage bloat. */
        const val MAX_STRATUM_URL_LEN = 256
        const val MAX_STRATUM_USER_LEN = 256
        const val MAX_STRATUM_PASS_LEN = 256
        const val MAX_BITCOIN_ADDRESS_LEN = 74
        const val MAX_LIGHTNING_ADDRESS_LEN = 256
        const val MAX_WORKER_NAME_LEN = 64

        /** Remove control characters (ASCII 0–31, 127) and truncate to maxLen. */
        fun sanitize(str: String, maxLen: Int): String =
            str.filter { c -> c.code in 32..126 }.take(maxLen)
        /** Max delay (ms) per chunk when intensity is 0. 600_000 = 10 minutes. */
        const val INTENSITY_MAX_DELAY_MS = 600_000L
        /** Delay (ms) per chunk for given intensity percent. 0% = 10 min, 100% = 0. */
        fun intensityDelayMs(percent: Int): Long {
            if (percent >= 100) return 0L
            return (100 - percent.coerceIn(0, 99)) * INTENSITY_MAX_DELAY_MS / 100
        }
        const val MAX_INTENSITY_MIN = 0
        const val MAX_INTENSITY_MAX = 100
        const val MAX_WORKER_THREADS_MIN = 0
        const val DEFAULT_STRATUM_PORT = 3333
        const val STATUS_UPDATE_INTERVAL_MIN = 500
        const val STATUS_UPDATE_INTERVAL_MAX = 30_000
        const val MAX_BATTERY_TEMP_C = 45
        const val BATTERY_TEMP_DEFAULT_C = 30
        const val BATTERY_TEMP_HARD_STOP_C = 43  //anything equal to or over 43C is dangerous

        const val COMPUTE_TEMP_SLIDER_MIN = 50
        /** User max CPU/GPU temp slider; at/above → full throttle sleep (operating cliff). */
        const val COMPUTE_TEMP_SLIDER_MAX = 92
        const val COMPUTE_TEMP_DEFAULT_CPU_C = 75
        const val COMPUTE_TEMP_DEFAULT_GPU_C = 75

        /** Emergency session stop when domain average sustains at/above this (1 Hz ticks). */
        const val COMPUTE_EMERGENCY_AVG_STOP_C = 90
        const val COMPUTE_EMERGENCY_AVG_SECONDS = 7
        const val COMPUTE_EMERGENCY_HYST_AVG_C = 85

        /** Early warning: sustained outlier peak at/above this → full throttle sleep (not session stop). */
        const val COMPUTE_EARLY_FULL_THROTTLE_PEAK_C = 90
        const val COMPUTE_EARLY_OUTLIER_PEAK_SECONDS = 12
        const val COMPUTE_OUTLIER_DELTA_C = 12
        /** Spread precursor only when peak is within this many °C of user max slider. */
        const val COMPUTE_EARLY_PRECURSOR_SPREAD_MARGIN_C = 10
        const val COMPUTE_EARLY_PRECURSOR_TOP3_MARGIN_C = 5
        /** Top-3 precursor also requires top3 >= userMax * this ratio. */
        const val COMPUTE_EARLY_PRECURSOR_TOP3_MIN_RATIO = 0.90
        const val COMPUTE_GLITCH_PEAK_C = 95
        const val COMPUTE_GLITCH_COLD_AVG_C = 70
        const val COMPUTE_EARLY_PEAK_USER_MIN_C = 85
        const val COMPUTE_EARLY_PEAK_USER_MAX_C = 95

        const val COMPUTE_EARLY_PRECURSOR_STEP_MS = 1_000L

        fun clampEarlyFullThrottlePeakC(value: Int): Int =
            value.coerceIn(COMPUTE_EARLY_PEAK_USER_MIN_C, COMPUTE_EARLY_PEAK_USER_MAX_C)
        const val COMPUTE_EARLY_PRECURSOR_MAX_MS = 180_000L
        const val COMPUTE_OS_CAP_BASELINE_MS = 30_000L
        const val COMPUTE_OS_CAP_DROP_FRACTION = 0.10
        const val COMPUTE_OS_CAP_SUSTAIN_TICKS = 3

        /** Give up session if max throttle cannot cool domain for this long. */
        const val COMPUTE_COOLDOWN_GIVEUP_MS = 180_000L

        /**
         * With compute auto-tune ON: consecutive 1 Hz ticks at/above user max before full cliff sleep.
         * Below this count, cliff ramps +1 s/s instead of instant full throttle.
         */
        const val COMPUTE_CLIFF_FULL_THROTTLE_SUSTAIN_SECONDS = 4

        /**
         * Consecutive 1 Hz ticks at/above user max before cliff ramp +[stepUpMs] (full cliff uses
         * [COMPUTE_CLIFF_FULL_THROTTLE_SUSTAIN_SECONDS]).
         */
        const val COMPUTE_CLIFF_RAMP_STEP_UP_MIN_STREAK = 2

        /** EMA weight for raw [ComputeThermalControl.cliffControlTempC] fed into cliff auto-tune (0–1). */
        const val COMPUTE_CLIFF_CONTROL_TEMP_EMA_ALPHA = 0.35

        /** °C below auto-tune targetLo; at/below this extra margin, cliff sleep decays faster. */
        const val COMPUTE_AUTO_TUNE_FAST_DECAY_MARGIN_C = 5.0

        /** Multiplier on step-down when temp is at/below (targetLo - [COMPUTE_AUTO_TUNE_FAST_DECAY_MARGIN_C]). */
        const val COMPUTE_AUTO_TUNE_FAST_DECAY_MULTIPLIER = 4

        const val PRECISION_THERMAL_SCHEMA_VERSION = 1

        const val PRECISION_DELTA_CPU_DEFAULT_C = 2.0
        const val PRECISION_DELTA_GPU_DEFAULT_C = 2.5
        const val PRECISION_DELTA_MIN_C = 1.5
        const val PRECISION_DELTA_MAX_CPU_C = 4.0
        const val PRECISION_DELTA_MAX_GPU_C = 4.5
        const val PRECISION_DELTA_BASE_C = 1.0
        const val PRECISION_DELTA_K_SPREAD = 0.75
        const val PRECISION_DELTA_K_TAIL = 0.35
        const val PRECISION_SETPOINT_MIN_RATIO = 0.92
        const val PRECISION_SETPOINT_MAX_BELOW_MAX_C = 0.5

        const val PRECISION_PI_KP_MS_PER_C = 800.0
        const val PRECISION_PI_KI_MS_PER_C = 200.0
        const val PRECISION_PI_KD_MS_PER_C = 400.0
        const val PRECISION_OUTER_MARGIN_C = 0.75
        const val PRECISION_HILL_CLIMB_STEP_MS = 500L
        const val PRECISION_ESC_OMEGA_RAD_PER_SEC = 0.2
        const val PRECISION_ESC_AMPLITUDE_INITIAL_MS = 800L
        const val PRECISION_ESC_AMPLITUDE_MIN_MS = 100L
        const val PRECISION_ESC_GRAD_STEP_MS = 50L
        const val PRECISION_ESC_BUFFER_SIZE = 30
        const val PRECISION_EARLY_SLEEP_OUTER_BLOCK_MS = 2_000L
        const val PRECISION_PKG_BIAS_CAP_MS = 15_000L
        const val PRECISION_SETTLED_SLEEP_DELTA_MS = 500L
        const val PRECISION_SETTLED_STREAK_SEC = 60
        const val PRECISION_STOP_FLUSH_SETTLED_SEC = 90
        const val PRECISION_HOT_START_SLEEP_MULTIPLIER = 1.35
        const val PRECISION_HOT_START_SETPOINT_MARGIN_C = 0.5

        /** Hybrid v1: capture session CPU/GPU max/cur peaks; MHz stress is evaluated after this window. */
        const val COMPUTE_HYBRID_BASELINE_MS = 10_000L

        /** Hybrid v1: min mining time before temp-only full cliff (profile OS cap ~31 s on NX799J). */
        const val COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS = 30_000L

        const val COMPUTE_HYBRID_MAX_DROP_FRACTION = 0.10

        /** Policy cur at/below baseline × this sustains → allow full cliff. */
        const val COMPUTE_HYBRID_CUR_LOW_RATIO = 0.75

        const val COMPUTE_HYBRID_SUSTAIN_TICKS = 3

        /**
         * While cur/max ≥ this in the hunt band and [COMPUTE_HYBRID_FULL_CLIFF_MIN_ELAPSED_MS] not reached,
         * defer temp-only +1 s/s ramp (MHz still has headroom).
         */
        const val COMPUTE_HYBRID_HUNT_MIN_CUR_RATIO = 0.85

        /** GPU cliff control temp below userMax × this → eligible to skip CPU→GPU early coupling. */
        const val COMPUTE_GPU_HEALTHY_MAX_RATIO = 0.92

        /**
         * When GPU cur/max is readable and below this, SoC already limited GPU — skip CPU early mirror.
         * When at/above this, GPU still has clock headroom for the temp/early checks.
         */
        const val COMPUTE_GPU_HEALTHY_MIN_CLK_RATIO = 0.75

        /** GPU precursor sleep at/above this → not healthy (apply CPU coupling). */
        const val COMPUTE_GPU_HEALTHY_MAX_PRECURSOR_MS = 1_000L

        /** GPU cur/max below this with healthy zones → package-balanced CPU backoff may activate. */
        const val COMPUTE_PACKAGE_GPU_CLK_STRESS_RATIO = 0.45

        /** Hysteresis: release package backoff when cur/max rises above this. */
        const val COMPUTE_PACKAGE_GPU_CLK_RECOVER_RATIO = 0.55

        /** Re-read throttle policy every slice while workers sleep (avoids sticky long sleep). */
        const val THROTTLE_ENGINE_SLICE_MS = 1_000L

        /** Default [throttleChunkCapSec]; matches legacy constant. */
        const val THROTTLE_CHUNK_CAP_SEC_DEFAULT = 10

        val THROTTLE_CHUNK_CAP_SEC_CHOICES = intArrayOf(5, 10, 20, 30)

        /** Max throttle sleep applied after one nonce chunk when config unset (full cliff spreads across chunks). */
        const val THROTTLE_ENGINE_CHUNK_CAP_MS = THROTTLE_CHUNK_CAP_SEC_DEFAULT * 1_000L

        fun clampThrottleChunkCapSec(value: Int): Int =
            THROTTLE_CHUNK_CAP_SEC_CHOICES.minByOrNull { kotlin.math.abs(it - value) }
                ?: THROTTLE_CHUNK_CAP_SEC_DEFAULT

        fun throttleChunkCapMsFromSec(sec: Int): Long =
            clampThrottleChunkCapSec(sec).toLong() * 1_000L

        const val GPU_CHUNK_NONCES_DEFAULT = 2L * 1024 * 1024

        val GPU_CHUNK_NONCES_CHOICES = longArrayOf(
            GPU_CHUNK_NONCES_DEFAULT,
            1L * 1024 * 1024,
            512L * 1024,
            256L * 1024,
        )

        fun clampGpuChunkNonces(value: Long): Long =
            GPU_CHUNK_NONCES_CHOICES.minByOrNull { kotlin.math.abs(it - value) }
                ?: GPU_CHUNK_NONCES_DEFAULT

        fun gpuChunkNoncesFromChoiceIndex(index: Int): Long {
            val idx = index.coerceIn(0, GPU_CHUNK_NONCES_CHOICES.size - 1)
            return GPU_CHUNK_NONCES_CHOICES[idx]
        }

        fun clampComputeTempC(value: Int): Int =
            value.coerceIn(COMPUTE_TEMP_SLIDER_MIN, COMPUTE_TEMP_SLIDER_MAX)
        const val GPU_LOCAL_SIZE_X_MIN = 32
        const val GPU_LOCAL_SIZE_X_DEFAULT = 32
        const val GPU_LOCAL_SIZE_X_STEP = 32
        /** Upper bound when Vulkan max is unknown (64 steps × 32). */
        const val GPU_LOCAL_SIZE_X_FALLBACK_MAX = GPU_LOCAL_SIZE_X_STEP * 64

        /** Round down to step 32 and clamp to [GPU_LOCAL_SIZE_X_MIN, deviceMax aligned]. */
        fun clampGpuLocalSizeX(value: Int, deviceMax: Int): Int {
            val maxAligned = (deviceMax.coerceAtLeast(GPU_LOCAL_SIZE_X_MIN) / GPU_LOCAL_SIZE_X_STEP) * GPU_LOCAL_SIZE_X_STEP
            val clamped = value.coerceIn(GPU_LOCAL_SIZE_X_MIN, maxAligned.coerceAtLeast(GPU_LOCAL_SIZE_X_MIN))
            return (clamped / GPU_LOCAL_SIZE_X_STEP) * GPU_LOCAL_SIZE_X_STEP
        }

        val GPU_HASHES_PER_THREAD_OPTIONS = intArrayOf(1, 2, 4, 8)
        const val GPU_HASHES_PER_THREAD_DEFAULT = 1

        fun clampGpuHashesPerThread(value: Int): Int =
            GPU_HASHES_PER_THREAD_OPTIONS.minByOrNull { kotlin.math.abs(it - value) }
                ?: GPU_HASHES_PER_THREAD_DEFAULT

        fun gpuHashesPerThreadFromSliderIndex(index: Int): Int =
            GPU_HASHES_PER_THREAD_OPTIONS.getOrElse(index.coerceIn(0, GPU_HASHES_PER_THREAD_OPTIONS.lastIndex)) {
                GPU_HASHES_PER_THREAD_DEFAULT
            }

        fun gpuHashesPerThreadSliderIndex(value: Int): Int {
            val clamped = clampGpuHashesPerThread(value)
            return GPU_HASHES_PER_THREAD_OPTIONS.indexOf(clamped).coerceAtLeast(0)
        }

        const val GPU_UTILIZATION_MIN = 0
        const val GPU_UTILIZATION_MAX = 100
        const val MINING_THREAD_PRIORITY_MIN = -20 //-8
        const val MINING_THREAD_PRIORITY_MAX = 0
        const val ALARM_WAKE_INTERVAL_SEC_MIN = 0
        const val ALARM_WAKE_INTERVAL_SEC_MAX = 900
    }
}
