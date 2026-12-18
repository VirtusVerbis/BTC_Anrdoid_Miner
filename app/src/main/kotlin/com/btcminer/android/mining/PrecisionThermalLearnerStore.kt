package com.btcminer.android.mining

import android.content.Context
import android.os.Build
import com.btcminer.android.BuildConfig
import com.btcminer.android.config.MiningConfig
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Persists precision thermal equilibrium between mining sessions. */
class PrecisionThermalLearnerStore(context: Context) {

    private val appContext = context.applicationContext
    private val dir: File =
        appContext.getExternalFilesDir(null) ?: appContext.filesDir

    data class LearnedBlob(
        val precisionSchemaVersion: Int,
        val appVersionCode: Int,
        val fingerprintHash: String,
        val equilibriumSleepMs: Long,
        val piIntegral: Double,
        val escBiasMs: Long,
        val deltaC: Double,
        val lastControlTempC: Double,
        val calibrationBundleId: String?,
        val updatedAtMs: Long,
    )

    data class WarmStart(
        val throttleSleepMs: Long,
        val piIntegral: Double,
        val escBiasMs: Long,
        val applyHotGuard: Boolean,
    )

    fun loadWarmStart(
        domain: ComputeThermalControl.Domain,
        config: MiningConfig,
        calibrationBundleId: String?,
        currentControlTempC: Double,
        setpointC: Double,
    ): WarmStart? {
        val fp = PrecisionThermalFingerprint.hash(config, domain, calibrationBundleId)
        val blob = readBlob(domain) ?: return null
        if (blob.fingerprintHash != fp) return null
        if (blob.precisionSchemaVersion != MiningConfig.PRECISION_THERMAL_SCHEMA_VERSION) return null
        val integral = if (blob.appVersionCode != BuildConfig.VERSION_CODE) 0.0 else blob.piIntegral
        val escBias = if (blob.appVersionCode != BuildConfig.VERSION_CODE) 0L else blob.escBiasMs
        val hot = currentControlTempC.isFinite() &&
            currentControlTempC >= setpointC - MiningConfig.PRECISION_HOT_START_SETPOINT_MARGIN_C
        val sleep = if (hot) {
            (blob.equilibriumSleepMs * MiningConfig.PRECISION_HOT_START_SLEEP_MULTIPLIER).toLong()
        } else {
            blob.equilibriumSleepMs
        }
        return WarmStart(
            throttleSleepMs = sleep.coerceAtLeast(0L),
            piIntegral = if (hot) 0.0 else integral,
            escBiasMs = if (hot) 0L else escBias,
            applyHotGuard = hot,
        )
    }

    fun saveCheckpoint(
        domain: ComputeThermalControl.Domain,
        config: MiningConfig,
        state: PrecisionThermalControl.State,
        controlTempC: Double,
        calibrationBundleId: String?,
    ) {
        val fp = PrecisionThermalFingerprint.hash(config, domain, calibrationBundleId)
        val blob = LearnedBlob(
            precisionSchemaVersion = MiningConfig.PRECISION_THERMAL_SCHEMA_VERSION,
            appVersionCode = BuildConfig.VERSION_CODE,
            fingerprintHash = fp,
            equilibriumSleepMs = state.throttleSleepMs,
            piIntegral = state.piIntegral,
            escBiasMs = state.escBiasMs,
            deltaC = state.deltaC,
            lastControlTempC = controlTempC,
            calibrationBundleId = calibrationBundleId,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeBlob(domain, blob)
    }

    fun fingerprintShort(config: MiningConfig, domain: ComputeThermalControl.Domain, calibrationBundleId: String?): String =
        PrecisionThermalFingerprint.hash(config, domain, calibrationBundleId).take(8)

    private fun blobFile(domain: ComputeThermalControl.Domain): File =
        File(dir, "precision_thermal_${domain.name.lowercase()}.json")

    private fun readBlob(domain: ComputeThermalControl.Domain): LearnedBlob? {
        val text = blobFile(domain).takeIf { it.isFile }?.readText() ?: return null
        return try {
            val o = JSONObject(text)
            LearnedBlob(
                precisionSchemaVersion = o.getInt("precisionSchemaVersion"),
                appVersionCode = o.getInt("appVersionCode"),
                fingerprintHash = o.getString("fingerprintHash"),
                equilibriumSleepMs = o.getLong("equilibriumSleepMs"),
                piIntegral = o.getDouble("piIntegral"),
                escBiasMs = o.getLong("escBiasMs"),
                deltaC = o.getDouble("deltaC"),
                lastControlTempC = o.optDouble("lastControlTempC", Double.NaN),
                calibrationBundleId = o.optString("calibrationBundleId").takeIf { it.isNotBlank() },
                updatedAtMs = o.getLong("updatedAtMs"),
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeBlob(domain: ComputeThermalControl.Domain, blob: LearnedBlob) {
        val json = JSONObject().apply {
            put("precisionSchemaVersion", blob.precisionSchemaVersion)
            put("appVersionCode", blob.appVersionCode)
            put("fingerprintHash", blob.fingerprintHash)
            put("equilibriumSleepMs", blob.equilibriumSleepMs)
            put("piIntegral", blob.piIntegral)
            put("escBiasMs", blob.escBiasMs)
            put("deltaC", blob.deltaC)
            put("lastControlTempC", blob.lastControlTempC)
            put("calibrationBundleId", blob.calibrationBundleId ?: "")
            put("updatedAtMs", blob.updatedAtMs)
        }
        blobFile(domain).writeText(json.toString())
    }
}

object PrecisionThermalFingerprint {

    fun hash(
        config: MiningConfig,
        domain: ComputeThermalControl.Domain,
        calibrationBundleId: String?,
    ): String {
        val parts = buildList {
            add(Build.MODEL ?: "")
            add(Build.PRODUCT ?: "")
            when (domain) {
                ComputeThermalControl.Domain.CPU -> {
                    add(config.maxCpuTempC.toString())
                    add(config.precisionTuningByCpuTemp.toString())
                }
                ComputeThermalControl.Domain.GPU -> {
                    add(config.maxGpuTempC.toString())
                    add(config.precisionTuningByGpuTemp.toString())
                }
            }
            add(config.maxWorkerThreads.toString())
            add(config.maxIntensityPercent.toString())
            add(config.cpuSha256Flavor.name)
            add(config.gpuEnabled.toString())
            add(config.gpuLocalSizeX.toString())
            add(config.gpuHashesPerThread.toString())
            add(config.gpuUtilizationPercent.toString())
            add(config.gpuChunkNonces.toString())
            add(config.gpuSha256Mode.name)
            add(calibrationBundleId ?: "")
        }
        val raw = parts.joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}