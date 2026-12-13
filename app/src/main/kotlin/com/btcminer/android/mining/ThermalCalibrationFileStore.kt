package com.btcminer.android.mining

import android.content.Context
import android.content.Intent
import com.btcminer.android.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ThermalCalibrationFileStore(context: Context) {

    private val appContext = context.applicationContext
    private val dir: File = appContext.getExternalFilesDir(null)?.let { File(it, ThermalCalibrationConstants.DIR_NAME) }
        ?: File(appContext.filesDir, ThermalCalibrationConstants.DIR_NAME)

    private val prefs = appContext.getSharedPreferences(
        ThermalCalibrationConstants.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun calibrationDir(): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun newBundleId(): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "thermal_calibration_${fmt.format(Date())}"
    }

    fun jsonlFile(bundleId: String): File = File(calibrationDir(), "$bundleId.jsonl")

    fun summaryFile(bundleId: String): File = File(calibrationDir(), "${bundleId}_summary.json")

    fun appendJsonlLine(bundleId: String, line: String) {
        jsonlFile(bundleId).appendText(line + "\n")
    }

    fun writeSummary(bundleId: String, summaryJson: String) {
        summaryFile(bundleId).writeText(summaryJson)
        enforceFifo()
        prefs.edit()
            .putBoolean(ThermalCalibrationConstants.KEY_PENDING_APPLY_PROMPT, true)
            .putString(ThermalCalibrationConstants.KEY_LATEST_BUNDLE_ID, bundleId)
            .apply()
        appContext.sendBroadcast(
            Intent(ThermalCalibrationConstants.ACTION_SUMMARY_READY).setPackage(appContext.packageName),
        )
    }

    fun hasPendingApplyPrompt(): Boolean =
        prefs.getBoolean(ThermalCalibrationConstants.KEY_PENDING_APPLY_PROMPT, false)

    fun clearPendingApplyPrompt() {
        prefs.edit().putBoolean(ThermalCalibrationConstants.KEY_PENDING_APPLY_PROMPT, false).apply()
    }

    fun latestBundleId(): String? = prefs.getString(ThermalCalibrationConstants.KEY_LATEST_BUNDLE_ID, null)

    fun loadLatestSummary(): ThermalCalibrationSummary? {
        val id = latestBundleId() ?: return null
        val text = summaryFile(id).takeIf { it.isFile }?.readText() ?: return null
        return ThermalCalibrationJson.parseSummary(text)
    }

    fun loadLatestSummaryJson(): String? {
        val id = latestBundleId() ?: return null
        return summaryFile(id).takeIf { it.isFile }?.readText()
    }

    fun calibrationDirPath(): String = calibrationDir().absolutePath

    internal fun enforceFifo() {
        val bundles = calibrationDir().listFiles()?.mapNotNull { file ->
            val name = file.name
            when {
                name.endsWith(".jsonl") -> name.removeSuffix(".jsonl")
                name.endsWith("_summary.json") -> name.removeSuffix("_summary.json")
                else -> null
            }
        }?.distinct()?.sorted() ?: emptyList()
        if (bundles.size <= ThermalCalibrationConstants.MAX_BUNDLES) return
        val toRemove = bundles.size - ThermalCalibrationConstants.MAX_BUNDLES
        bundles.take(toRemove).forEach { id ->
            jsonlFile(id).delete()
            summaryFile(id).delete()
            AppLog.d(LOG_TAG) { "FIFO removed calibration bundle $id" }
        }
    }

    companion object {
        private const val LOG_TAG = "ThermalCalibration"
    }
}