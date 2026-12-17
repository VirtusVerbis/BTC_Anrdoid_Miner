package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.R

object ThrottleActiveTagLabels {

    fun label(context: Context, tag: AutoTuneUiState.ActiveTag): String = when (tag) {
        AutoTuneUiState.ActiveTag.V2 -> context.getString(R.string.auto_tune_tag_v2)
        AutoTuneUiState.ActiveTag.BATTERY -> context.getString(R.string.auto_tune_tag_battery)
        AutoTuneUiState.ActiveTag.CPU_CLIFF -> context.getString(R.string.auto_tune_tag_cpu_cliff)
        AutoTuneUiState.ActiveTag.CPU_EARLY -> context.getString(R.string.auto_tune_tag_cpu_early)
        AutoTuneUiState.ActiveTag.GPU_CLIFF -> context.getString(R.string.auto_tune_tag_gpu_cliff)
        AutoTuneUiState.ActiveTag.GPU_EARLY -> context.getString(R.string.auto_tune_tag_gpu_early)
        AutoTuneUiState.ActiveTag.HASH -> context.getString(R.string.auto_tune_tag_hash)
        AutoTuneUiState.ActiveTag.CPU_PCT -> context.getString(R.string.auto_tune_tag_cpu_pct)
        AutoTuneUiState.ActiveTag.CPU_PKG -> context.getString(R.string.auto_tune_tag_cpu_pkg)
    }
}