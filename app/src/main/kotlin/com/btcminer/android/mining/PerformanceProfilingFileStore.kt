package com.btcminer.android.mining

import android.content.Context
import android.content.Intent
import com.btcminer.android.AppLog
import com.btcminer.android.config.MiningConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PerformanceProfilingFileStore(context: Context) {

    private val appContext = context.applicationContext
    private val dir: File = appContext.getExternalFilesDir(null)?.let { File(it, PerformanceProfilingConstants.DIR_NAME) }
        ?: File(appContext.filesDir, PerformanceProfilingConstants.DIR_NAME)

    private val prefs = appContext.getSharedPreferences(
        PerformanceProfilingConstants.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun profilingDir(): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun newBundleId(): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "profile_${fmt.format(Date())}"
    }

    fun stateFile(bundleId: String): File = File(profilingDir(), "${bundleId}_${PerformanceProfilingConstants.STATE_FILE_NAME}")

    fun jsonlFile(bundleId: String): File = File(profilingDir(), "$bundleId.jsonl")

    fun summaryFile(bundleId: String): File = File(profilingDir(), "${bundleId}_summary.json")

    fun activeBundleId(): String? = prefs.getString(PerformanceProfilingConstants.KEY_ACTIVE_BUNDLE_ID, null)

    fun setActiveBundleId(bundleId: String?) {
        prefs.edit().apply {
            if (bundleId == null) remove(PerformanceProfilingConstants.KEY_ACTIVE_BUNDLE_ID)
            else putString(PerformanceProfilingConstants.KEY_ACTIVE_BUNDLE_ID, bundleId)
        }.apply()
    }

    fun hasIncompleteActiveRun(): Boolean {
        val id = activeBundleId() ?: return false
        val state = loadState(id) ?: return false
        return state.status !in listOf(
            PerformanceProfilingRunStatus.COMPLETE,
            PerformanceProfilingRunStatus.ABORTED_BATTERY,
            PerformanceProfilingRunStatus.DISCARDED,
        )
    }

    /** True while trials are in flight — Config edits and normal mining start stay blocked. */
    fun isProfilingSessionInProgress(state: PerformanceProfilingRunState? = loadActiveState()): Boolean {
        val status = state?.status ?: return false
        return status in PROFILING_IN_PROGRESS_STATUSES
    }

    /**
     * Effective CPU/GPU settings for dashboard only while profiling trials are running.
     * Paused/stopped runs do not override normal mining UI.
     */
    fun displayConfigForDashboard(): MiningConfig? {
        val state = loadActiveState() ?: return null
        if (!isProfilingSessionInProgress(state)) return null
        if (state.status in TERMINAL_STATUSES) return null
        val frozen = state.frozenConfig() ?: return null
        val trial = state.currentTrial
        return if (trial != null) {
            PerformanceProfilingConfigPolicy.engineConfigForTrial(frozen, trial)
        } else {
            frozen
        }
    }

    fun saveState(state: PerformanceProfilingRunState) {
        stateFile(state.bundleId).writeText(PerformanceProfilingRunStateCodec.toJson(state))
        if (!state.discarded &&
            state.status != PerformanceProfilingRunStatus.COMPLETE &&
            state.status != PerformanceProfilingRunStatus.ABORTED_BATTERY
        ) {
            setActiveBundleId(state.bundleId)
        }
    }

    fun loadState(bundleId: String): PerformanceProfilingRunState? {
        val file = stateFile(bundleId)
        if (!file.isFile) return null
        return PerformanceProfilingRunStateCodec.fromJson(file.readText())
    }

    fun loadActiveState(): PerformanceProfilingRunState? {
        val id = activeBundleId() ?: return null
        return loadState(id)
    }

    fun appendJsonlLine(bundleId: String, line: String) {
        jsonlFile(bundleId).appendText(line + "\n")
    }

    fun writeCompletedSummary(summary: PerformanceProfilingSummary) {
        summaryFile(summary.bundleId).writeText(PerformanceProfilingJson.summaryToJson(summary))
        enforceCompletedFifo()
        setActiveBundleId(null)
        prefs.edit()
            .putBoolean(PerformanceProfilingConstants.KEY_PENDING_APPLY_PROMPT, false)
            .putString(PerformanceProfilingConstants.KEY_LATEST_COMPLETED_BUNDLE_ID, summary.bundleId)
            .apply()
        appContext.sendBroadcast(
            Intent(PerformanceProfilingConstants.ACTION_SUMMARY_READY).setPackage(appContext.packageName),
        )
    }

    /**
     * Marks the active (or given) bundle discarded and clears [activeBundleId].
     * Safe to call from UI thread before refreshing Config; idempotent if already discarded.
     */
    fun discardActiveRun(bundleId: String? = null): Boolean {
        val id = bundleId ?: activeBundleId() ?: return false
        loadState(id)?.let { state ->
            if (!state.discarded) {
                saveState(state.copy(status = PerformanceProfilingRunStatus.DISCARDED, discarded = true))
            }
        }
        if (activeBundleId() == id) {
            setActiveBundleId(null)
        }
        return true
    }

    fun markDiscarded(bundleId: String) {
        discardActiveRun(bundleId)
    }

    fun hasPendingApplyPrompt(): Boolean =
        prefs.getBoolean(PerformanceProfilingConstants.KEY_PENDING_APPLY_PROMPT, false)

    fun clearPendingApplyPrompt() {
        prefs.edit().putBoolean(PerformanceProfilingConstants.KEY_PENDING_APPLY_PROMPT, false).apply()
    }

    fun loadLatestSummary(): PerformanceProfilingSummary? {
        val id = prefs.getString(PerformanceProfilingConstants.KEY_LATEST_COMPLETED_BUNDLE_ID, null) ?: return null
        val text = summaryFile(id).takeIf { it.isFile }?.readText() ?: return null
        return PerformanceProfilingJson.parseSummary(text)
    }

    fun loadSummary(bundleId: String): PerformanceProfilingSummary? {
        val text = summaryFile(bundleId).takeIf { it.isFile }?.readText() ?: return null
        return PerformanceProfilingJson.parseSummary(text)
    }

    fun buildLiveSummary(state: PerformanceProfilingRunState): PerformanceProfilingSummary =
        PerformanceProfilingSummary(
            bundleId = state.bundleId,
            focus = state.focus,
            completedAtMs = System.currentTimeMillis(),
            referenceCpuHs = state.referenceCpuHs,
            referenceGpuHs = state.referenceGpuHs,
            bestValidCpu = state.bestValidCpuResult,
            bestValidGpu = state.bestValidGpuResult,
            bestValidCpuTrial = state.bestValidCpuTrial,
            bestValidGpuTrial = state.bestValidGpuTrial,
            fastInvalidCpu = state.fastInvalidCpu,
            fastInvalidGpu = state.fastInvalidGpu,
            notes = "In progress: ${state.status.name}",
        )

    internal fun enforceCompletedFifo() {
        val bundles = profilingDir().listFiles()?.mapNotNull { file ->
            val name = file.name
            when {
                name.endsWith("_summary.json") -> name.removeSuffix("_summary.json")
                else -> null
            }
        }?.distinct()?.sorted() ?: emptyList()
        if (bundles.size <= PerformanceProfilingConstants.MAX_COMPLETED_BUNDLES) return
        val toRemove = bundles.size - PerformanceProfilingConstants.MAX_COMPLETED_BUNDLES
        bundles.take(toRemove).forEach { id ->
            jsonlFile(id).delete()
            summaryFile(id).delete()
            stateFile(id).delete()
            AppLog.d(LOG_TAG) { "FIFO removed profiling bundle $id" }
        }
    }

    companion object {
        private const val LOG_TAG = PerformanceProfilingLog.TAG
        private val TERMINAL_STATUSES = setOf(
            PerformanceProfilingRunStatus.COMPLETE,
            PerformanceProfilingRunStatus.ABORTED_BATTERY,
            PerformanceProfilingRunStatus.DISCARDED,
        )
        val PROFILING_IN_PROGRESS_STATUSES = setOf(
            PerformanceProfilingRunStatus.PREFLIGHT,
            PerformanceProfilingRunStatus.WARMUP,
            PerformanceProfilingRunStatus.MEASURING,
            PerformanceProfilingRunStatus.WAITING_STRATUM,
            PerformanceProfilingRunStatus.THERMAL_PAUSED,
        )
    }
}