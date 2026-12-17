package com.btcminer.android.config

import android.content.Context
import java.lang.Runtime

/**
 * Single source of truth for mining config. All access goes through this repository.
 * Credentials and pool settings are stored encrypted; never log or send off-device.
 */
class MiningConfigRepository(context: Context) {

    private val storage = SecureConfigStorage(context)

    fun getConfig(): MiningConfig {
        val (gpuEnabled, gpuLocalSizeX) = loadGpuSettings()
        return MiningConfig(
            stratumUrl = storage.getStr(SecureConfigStorage.KEY_STRATUM_URL),
            stratumPort = storage.getInt(SecureConfigStorage.KEY_STRATUM_PORT, MiningConfig.DEFAULT_STRATUM_PORT)
                .let { p -> if (p in 1..65535) p else MiningConfig.DEFAULT_STRATUM_PORT },
            stratumUser = storage.getStr(SecureConfigStorage.KEY_STRATUM_USER),
            stratumPass = storage.getStr(SecureConfigStorage.KEY_STRATUM_PASS),
            bitcoinAddress = storage.getStr(SecureConfigStorage.KEY_BITCOIN_ADDRESS),
            lightningAddress = storage.getStr(SecureConfigStorage.KEY_LIGHTNING_ADDRESS),
            workerName = storage.getStr(SecureConfigStorage.KEY_WORKER_NAME),
            wifiOnly = storage.getBoolean(SecureConfigStorage.KEY_WIFI_ONLY, true),
            mineOnlyWhenCharging = storage.getBoolean(SecureConfigStorage.KEY_MINE_ONLY_WHEN_CHARGING, false),
            maxIntensityPercent = storage.getInt(
                SecureConfigStorage.KEY_MAX_INTENSITY_PERCENT,
                75
            ).coerceIn(MiningConfig.MAX_INTENSITY_MIN, MiningConfig.MAX_INTENSITY_MAX),
            maxWorkerThreads = run {
                val maxCaps = Runtime.getRuntime().availableProcessors()
                storage.getInt(SecureConfigStorage.KEY_MAX_WORKER_THREADS, minOf(4, maxCaps))
                    .coerceIn(MiningConfig.MAX_WORKER_THREADS_MIN, maxCaps)
            },
            statusUpdateIntervalMs = storage.getInt(
                SecureConfigStorage.KEY_STATUS_UPDATE_INTERVAL_MS,
                1000
            ).coerceIn(MiningConfig.STATUS_UPDATE_INTERVAL_MIN, MiningConfig.STATUS_UPDATE_INTERVAL_MAX),
            batteryTempFahrenheit = storage.getBoolean(SecureConfigStorage.KEY_BATTERY_TEMP_FAHRENHEIT, false),
            maxBatteryTempC = storage.getInt(
                SecureConfigStorage.KEY_MAX_BATTERY_TEMP_C,
                MiningConfig.BATTERY_TEMP_DEFAULT_C
            ).coerceIn(1, MiningConfig.MAX_BATTERY_TEMP_C),
            autoTuningByBatteryTemp = storage.getBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_BATTERY_TEMP, false),
            maxCpuTempC = MiningConfig.clampComputeTempC(
                storage.getInt(
                    SecureConfigStorage.KEY_MAX_CPU_TEMP_C,
                    MiningConfig.COMPUTE_TEMP_DEFAULT_CPU_C,
                ),
            ),
            maxGpuTempC = MiningConfig.clampComputeTempC(
                storage.getInt(
                    SecureConfigStorage.KEY_MAX_GPU_TEMP_C,
                    MiningConfig.COMPUTE_TEMP_DEFAULT_GPU_C,
                ),
            ),
            autoTuningByCpuTemp = storage.getBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_CPU_TEMP, false),
            autoTuningByGpuTemp = storage.getBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_GPU_TEMP, false),
            precisionTuningByCpuTemp = storage.getBoolean(
                SecureConfigStorage.KEY_PRECISION_TUNING_BY_CPU_TEMP,
                false,
            ).let { it && storage.getBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_CPU_TEMP, false) },
            precisionTuningByGpuTemp = storage.getBoolean(
                SecureConfigStorage.KEY_PRECISION_TUNING_BY_GPU_TEMP,
                false,
            ).let { it && storage.getBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_GPU_TEMP, false) },
            precisionPackageBiasEnabled = storage.getBoolean(
                SecureConfigStorage.KEY_PRECISION_PACKAGE_BIAS_ENABLED,
                false,
            ),
            unifiedThermalControlV2 = loadUnifiedThermalControlV2(),
            throttleChunkCapSec = MiningConfig.clampThrottleChunkCapSec(
                storage.getInt(
                    SecureConfigStorage.KEY_THROTTLE_CHUNK_CAP_SEC,
                    MiningConfig.THROTTLE_CHUNK_CAP_SEC_DEFAULT,
                ),
            ),
            earlyFullThrottlePeakC = run {
                if (!storage.containsKey(SecureConfigStorage.KEY_EARLY_FULL_THROTTLE_PEAK_C)) {
                    null
                } else {
                    val raw = storage.getInt(
                        SecureConfigStorage.KEY_EARLY_FULL_THROTTLE_PEAK_C,
                        MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C,
                    )
                    MiningConfig.clampEarlyFullThrottlePeakC(raw)
                }
            },
            hashrateTargetHps = storage.getStr(SecureConfigStorage.KEY_HASHRATE_TARGET_HPS).trim()
                .takeIf { it.isNotEmpty() }?.toDoubleOrNull(),
            cpuUsageTargetPercent = storage.getStr(SecureConfigStorage.KEY_CPU_USAGE_TARGET_PERCENT).trim()
                .takeIf { it.isNotEmpty() }?.toIntOrNull()?.coerceIn(MiningConfig.CPU_USAGE_TARGET_MIN, MiningConfig.CPU_USAGE_TARGET_MAX),
            gpuEnabled = gpuEnabled,
            gpuLocalSizeX = gpuLocalSizeX,
            gpuHashesPerThread = MiningConfig.clampGpuHashesPerThread(
                storage.getInt(
                    SecureConfigStorage.KEY_GPU_HASHES_PER_THREAD,
                    MiningConfig.GPU_HASHES_PER_THREAD_DEFAULT,
                ),
            ),
            gpuUtilizationPercent = storage.getInt(SecureConfigStorage.KEY_GPU_UTILIZATION_PERCENT, 75)
                .coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX),
            usePartialWakeLock = storage.getBoolean(SecureConfigStorage.KEY_USE_PARTIAL_WAKE_LOCK, false),
            profilingKeepScreenOn = storage.getBoolean(SecureConfigStorage.KEY_PROFILING_KEEP_SCREEN_ON, false),
            useLegacyAlarm = storage.getBoolean(SecureConfigStorage.KEY_USE_LEGACY_ALARM, false),
            miningThreadPriority = storage.getInt(SecureConfigStorage.KEY_MINING_THREAD_PRIORITY, 0)
                .coerceIn(MiningConfig.MINING_THREAD_PRIORITY_MIN, MiningConfig.MINING_THREAD_PRIORITY_MAX),
            useAdpfPerformanceHints = storage.getBoolean(SecureConfigStorage.KEY_USE_ADPF_PERFORMANCE_HINTS, false),
            useVulkanGlobalQueuePriority = storage.getBoolean(
                SecureConfigStorage.KEY_USE_VULKAN_GLOBAL_QUEUE_PRIORITY,
                false,
            ),
            alarmWakeIntervalSec = storage.getInt(SecureConfigStorage.KEY_ALARM_WAKE_INTERVAL_SEC, 60)
                .coerceIn(MiningConfig.ALARM_WAKE_INTERVAL_SEC_MIN, MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX),
            cpuSha256Flavor = run {
                val rawOrd = storage.getInt(
                    SecureConfigStorage.KEY_CPU_SHA256_FLAVOR,
                    CpuSha256Flavor.SCALAR.ordinal
                )
                val raw = CpuSha256Flavor.fromOrdinal(rawOrd) ?: CpuSha256Flavor.SCALAR
                CpuShaCapabilities.coerceToSupported(raw)
            },
            gpuSha256Mode = GpuSha256Mode.fromOrdinal(
                storage.getInt(SecureConfigStorage.KEY_GPU_SHA256_MODE, GpuSha256Mode.GPU_FULL.ordinal)
            ),
        )
    }

    private fun loadUnifiedThermalControlV2(): Boolean {
        if (storage.containsKey(SecureConfigStorage.KEY_UNIFIED_THERMAL_CONTROL_V2)) {
            return storage.getBoolean(SecureConfigStorage.KEY_UNIFIED_THERMAL_CONTROL_V2, false)
        }
        val precisionCpu = storage.getBoolean(SecureConfigStorage.KEY_PRECISION_TUNING_BY_CPU_TEMP, false)
        val precisionGpu = storage.getBoolean(SecureConfigStorage.KEY_PRECISION_TUNING_BY_GPU_TEMP, false)
        return precisionCpu || precisionGpu
    }

    private fun loadLegacyWorkgroups(): Int {
        val fromNewKey = storage.getInt(SecureConfigStorage.KEY_GPU_WORKGROUPS, -1)
        val raw = if (fromNewKey >= 0) {
            fromNewKey
        } else {
            storage.getInt(SecureConfigStorage.KEY_GPU_CORES_LEGACY, 0)
        }
        return raw.coerceAtLeast(0)
    }

    private fun loadGpuSettings(): Pair<Boolean, Int> {
        val legacyWorkgroups = loadLegacyWorkgroups()
        val legacyCores = storage.getInt(SecureConfigStorage.KEY_GPU_CORES_LEGACY, 0).coerceAtLeast(0)
        val hasEnabledKey = storage.containsKey(SecureConfigStorage.KEY_GPU_ENABLED)
        val hasLocalSizeKey = storage.containsKey(SecureConfigStorage.KEY_GPU_LOCAL_SIZE_X)
        val gpuEnabled = GpuConfigMigration.resolveGpuEnabled(
            hasGpuEnabledKey = hasEnabledKey,
            gpuEnabledStored = storage.getBoolean(SecureConfigStorage.KEY_GPU_ENABLED, false),
            legacyWorkgroups = legacyWorkgroups,
            legacyGpuCores = legacyCores,
        )
        val gpuLocalSizeX = GpuConfigMigration.resolveGpuLocalSizeX(
            hasLocalSizeKey = hasLocalSizeKey,
            storedLocalSizeX = storage.getInt(
                SecureConfigStorage.KEY_GPU_LOCAL_SIZE_X,
                MiningConfig.GPU_LOCAL_SIZE_X_DEFAULT,
            ),
            legacyWorkgroups = legacyWorkgroups,
            deviceMax = MiningConfig.GPU_LOCAL_SIZE_X_FALLBACK_MAX,
        )
        return gpuEnabled to gpuLocalSizeX
    }

    /** Returns the stored stratum cert pin for the given host, or null if none. Host should be normalized (no scheme, first segment). */
    fun getStratumPin(host: String): String? =
        storage.getStr(SecureConfigStorage.KEY_STRATUM_PIN_PREFIX + host, "").takeIf { it.isNotBlank() }

    /** Saves the stratum cert pin for the given host in the secure vault (encrypted). */
    fun saveStratumPin(host: String, pin: String) {
        storage.putStr(SecureConfigStorage.KEY_STRATUM_PIN_PREFIX + host, pin)
    }

    fun saveConfig(config: MiningConfig) {
        val deviceMax = GpuCapabilities.maxLocalSizeX()
        val gpuLocalSizeX = config.clampedGpuLocalSizeX(deviceMax)
        storage.commitBatch { edit ->
            edit.putString(SecureConfigStorage.KEY_STRATUM_URL, config.stratumUrl)
            edit.putInt(SecureConfigStorage.KEY_STRATUM_PORT, config.stratumPort.coerceIn(1, 65535))
            edit.putString(SecureConfigStorage.KEY_STRATUM_USER, config.stratumUser)
            edit.putString(SecureConfigStorage.KEY_STRATUM_PASS, config.stratumPass)
            edit.putString(SecureConfigStorage.KEY_BITCOIN_ADDRESS, config.bitcoinAddress)
            edit.putString(SecureConfigStorage.KEY_LIGHTNING_ADDRESS, config.lightningAddress)
            edit.putString(SecureConfigStorage.KEY_WORKER_NAME, config.workerName)
            edit.putBoolean(SecureConfigStorage.KEY_WIFI_ONLY, config.wifiOnly)
            edit.putBoolean(SecureConfigStorage.KEY_MINE_ONLY_WHEN_CHARGING, config.mineOnlyWhenCharging)
            edit.putInt(
                SecureConfigStorage.KEY_MAX_INTENSITY_PERCENT,
                config.maxIntensityPercent.coerceIn(MiningConfig.MAX_INTENSITY_MIN, MiningConfig.MAX_INTENSITY_MAX)
            )
            edit.putInt(
                SecureConfigStorage.KEY_STATUS_UPDATE_INTERVAL_MS,
                config.statusUpdateIntervalMs.coerceIn(MiningConfig.STATUS_UPDATE_INTERVAL_MIN, MiningConfig.STATUS_UPDATE_INTERVAL_MAX)
            )
            edit.putInt(
                SecureConfigStorage.KEY_MAX_WORKER_THREADS,
                config.maxWorkerThreads.coerceIn(MiningConfig.MAX_WORKER_THREADS_MIN, Runtime.getRuntime().availableProcessors())
            )
            edit.putBoolean(SecureConfigStorage.KEY_BATTERY_TEMP_FAHRENHEIT, config.batteryTempFahrenheit)
            edit.putInt(
                SecureConfigStorage.KEY_MAX_BATTERY_TEMP_C,
                config.maxBatteryTempC.coerceIn(1, MiningConfig.MAX_BATTERY_TEMP_C)
            )
            edit.putBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_BATTERY_TEMP, config.autoTuningByBatteryTemp)
            edit.putInt(
                SecureConfigStorage.KEY_MAX_CPU_TEMP_C,
                MiningConfig.clampComputeTempC(config.maxCpuTempC),
            )
            edit.putInt(
                SecureConfigStorage.KEY_MAX_GPU_TEMP_C,
                MiningConfig.clampComputeTempC(config.maxGpuTempC),
            )
            edit.putBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_CPU_TEMP, config.autoTuningByCpuTemp)
            edit.putBoolean(SecureConfigStorage.KEY_AUTO_TUNING_BY_GPU_TEMP, config.autoTuningByGpuTemp)
            val precisionCpu = config.precisionTuningByCpuTemp && config.autoTuningByCpuTemp
            val precisionGpu = config.precisionTuningByGpuTemp && config.autoTuningByGpuTemp
            edit.putBoolean(SecureConfigStorage.KEY_PRECISION_TUNING_BY_CPU_TEMP, precisionCpu)
            edit.putBoolean(SecureConfigStorage.KEY_PRECISION_TUNING_BY_GPU_TEMP, precisionGpu)
            edit.putBoolean(SecureConfigStorage.KEY_PRECISION_PACKAGE_BIAS_ENABLED, config.precisionPackageBiasEnabled)
            edit.putBoolean(SecureConfigStorage.KEY_UNIFIED_THERMAL_CONTROL_V2, config.unifiedThermalControlV2)
            edit.putInt(
                SecureConfigStorage.KEY_THROTTLE_CHUNK_CAP_SEC,
                MiningConfig.clampThrottleChunkCapSec(config.throttleChunkCapSec),
            )
            if (config.earlyFullThrottlePeakC != null) {
                edit.putInt(
                    SecureConfigStorage.KEY_EARLY_FULL_THROTTLE_PEAK_C,
                    MiningConfig.clampEarlyFullThrottlePeakC(config.earlyFullThrottlePeakC),
                )
            } else {
                edit.remove(SecureConfigStorage.KEY_EARLY_FULL_THROTTLE_PEAK_C)
            }
            edit.putString(
                SecureConfigStorage.KEY_HASHRATE_TARGET_HPS,
                config.hashrateTargetHps?.toString() ?: ""
            )
            edit.putString(
                SecureConfigStorage.KEY_CPU_USAGE_TARGET_PERCENT,
                config.cpuUsageTargetPercent?.toString() ?: ""
            )
            edit.putBoolean(SecureConfigStorage.KEY_GPU_ENABLED, config.gpuEnabled)
            edit.putInt(SecureConfigStorage.KEY_GPU_LOCAL_SIZE_X, gpuLocalSizeX)
            edit.putInt(
                SecureConfigStorage.KEY_GPU_HASHES_PER_THREAD,
                MiningConfig.clampGpuHashesPerThread(config.gpuHashesPerThread),
            )
            edit.remove(SecureConfigStorage.KEY_GPU_WORKGROUPS)
            edit.remove(SecureConfigStorage.KEY_GPU_CORES_LEGACY)
            edit.putInt(
                SecureConfigStorage.KEY_GPU_UTILIZATION_PERCENT,
                config.gpuUtilizationPercent.coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX)
            )
            edit.putBoolean(SecureConfigStorage.KEY_USE_PARTIAL_WAKE_LOCK, config.usePartialWakeLock)
            edit.putBoolean(SecureConfigStorage.KEY_PROFILING_KEEP_SCREEN_ON, config.profilingKeepScreenOn)
            edit.putBoolean(SecureConfigStorage.KEY_USE_LEGACY_ALARM, config.useLegacyAlarm)
            edit.putInt(
                SecureConfigStorage.KEY_MINING_THREAD_PRIORITY,
                config.miningThreadPriority.coerceIn(MiningConfig.MINING_THREAD_PRIORITY_MIN, MiningConfig.MINING_THREAD_PRIORITY_MAX)
            )
            edit.putBoolean(SecureConfigStorage.KEY_USE_ADPF_PERFORMANCE_HINTS, config.useAdpfPerformanceHints)
            edit.putBoolean(
                SecureConfigStorage.KEY_USE_VULKAN_GLOBAL_QUEUE_PRIORITY,
                config.useVulkanGlobalQueuePriority,
            )
            edit.putInt(
                SecureConfigStorage.KEY_ALARM_WAKE_INTERVAL_SEC,
                config.alarmWakeIntervalSec.coerceIn(MiningConfig.ALARM_WAKE_INTERVAL_SEC_MIN, MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX)
            )
            edit.putInt(
                SecureConfigStorage.KEY_CPU_SHA256_FLAVOR,
                config.cpuSha256Flavor.ordinal
            )
            edit.putInt(SecureConfigStorage.KEY_GPU_SHA256_MODE, config.gpuSha256Mode.ordinal)
        }
    }
}
