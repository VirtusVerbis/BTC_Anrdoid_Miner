package com.btcminer.android.mining

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.btcminer.android.R
import com.btcminer.android.config.MiningConfigRepository

object PerformanceProfilingApplyPrompt {

    fun showIfReady(
        context: Context,
        configRepository: MiningConfigRepository,
        requirePendingFlag: Boolean,
        onDismissed: () -> Unit = {},
    ): AlertDialog? {
        val store = PerformanceProfilingFileStore(context.applicationContext)
        if (requirePendingFlag && !store.hasPendingApplyPrompt()) return null
        val summary = store.loadLatestSummary() ?: return null
        val hasCpu = summary.bestValidCpuTrial != null
        val hasGpu = summary.bestValidGpuTrial != null
        if (!hasCpu && !hasGpu) return null
        val current = configRepository.getConfig()
        val message = buildString {
            append(summary.notes).append("\n\n")
            summary.bestValidCpuTrial?.let { append("CPU: ").append(it.label).append("\n") }
            summary.bestValidCpu?.let { append("  ").append("%.0f".format(it.cpuSustainedHs)).append(" H/s\n") }
            summary.bestValidGpuTrial?.let { append("GPU: ").append(it.label).append("\n") }
            summary.bestValidGpu?.let { append("  ").append("%.0f".format(it.gpuSustainedHs)).append(" H/s\n") }
        }
        var dialog: AlertDialog? = null
        dialog = AlertDialog.Builder(context)
            .setTitle(R.string.performance_profiling_apply_title)
            .setMessage(message)
            .setPositiveButton(R.string.performance_profiling_apply_cpu) { _, _ ->
                val trial = summary.bestValidCpuTrial
                if (trial != null) {
                    configRepository.saveConfig(
                        current.copy(
                            maxWorkerThreads = trial.maxWorkerThreads ?: current.maxWorkerThreads,
                            cpuSha256Flavor = trial.cpuSha256Flavor ?: current.cpuSha256Flavor,
                            maxIntensityPercent = 100,
                        ),
                    )
                }
                store.clearPendingApplyPrompt()
            }
            .setNeutralButton(R.string.performance_profiling_apply_gpu) { _, _ ->
                val trial = summary.bestValidGpuTrial
                if (trial != null) {
                    configRepository.saveConfig(
                        current.copy(
                            gpuEnabled = true,
                            gpuSha256Mode = trial.gpuSha256Mode ?: current.gpuSha256Mode,
                            gpuLocalSizeX = trial.gpuLocalSizeX ?: current.gpuLocalSizeX,
                            gpuHashesPerThread = trial.gpuHashesPerThread ?: current.gpuHashesPerThread,
                            gpuUtilizationPercent = 100,
                        ),
                    )
                }
                store.clearPendingApplyPrompt()
            }
            .setNegativeButton(R.string.performance_profiling_apply_dismiss) { _, _ ->
                store.clearPendingApplyPrompt()
            }
            .setOnDismissListener { onDismissed() }
            .create()
        dialog.setOnShowListener {
            if (!hasCpu) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
            }
            if (!hasGpu) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = false
            }
        }
        dialog.show()
        return dialog
    }
}