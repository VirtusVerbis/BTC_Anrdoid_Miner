package com.btcminer.android.mining

import com.btcminer.android.AppLog

/** Filter logcat: `adb logcat -s PerfProfiling` */
object PerformanceProfilingLog {

    const val TAG = "PerfProfiling"

    fun d(msg: () -> String) = AppLog.d(TAG, msg)

    fun afterPersist(previous: PerformanceProfilingRunState?, next: PerformanceProfilingRunState) {
        if (previous?.status != next.status) {
            d {
                "status ${previous?.status ?: "—"} -> ${next.status} " +
                    "focus=${next.focus} " +
                    "cpu=${next.completedCpuSteps}/${next.planCpuTrials.size} " +
                    "gpu=${next.completedGpuSteps}/${next.estimatedGpuSteps}"
            }
        }
        val trial = next.currentTrial
        if (previous?.currentTrial?.id != trial?.id) {
            d {
                val label = trial?.label ?: "none"
                "trial ${trial?.id ?: "—"} ($label) phase=${trial?.phase}"
            }
        }
        if (previous?.completedCpuSteps != next.completedCpuSteps ||
            previous?.completedGpuSteps != next.completedGpuSteps
        ) {
            d {
                "step done cpu=${next.completedCpuSteps}/${next.planCpuTrials.size} " +
                    "gpu=${next.completedGpuSteps}/${next.estimatedGpuSteps}"
            }
        }
        if (next.status == PerformanceProfilingRunStatus.PREFLIGHT ||
            next.status == PerformanceProfilingRunStatus.THERMAL_PAUSED
        ) {
            val ticks = next.stableInRangeTicks
            val prevTicks = previous?.stableInRangeTicks ?: -1
            val need = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
            if (ticks != prevTicks && (ticks == 0 || ticks % 15 == 0 || ticks >= need)) {
                d { "stableInRange ticks=$ticks/$need status=${next.status}" }
            }
        }
        if (previous?.status == PerformanceProfilingRunStatus.WARMUP &&
            next.status == PerformanceProfilingRunStatus.MEASURING
        ) {
            d { "measuring ${PerformanceProfilingConstants.MEASURE_MS}ms trial=${trial?.id}" }
        }
    }

    fun trialSkippedNoHashOutput(trial: PerformanceProfilingTrial) {
        d {
            "trial skip ${trial.id} no_hash_output gateMs=${PerformanceProfilingConstants.HASH_OUTPUT_GATE_MS} " +
                "label=${trial.label}"
        }
    }

    fun trialSkippedThermalRetries(
        trial: PerformanceProfilingTrial,
        abortCount: Int,
        maxRetries: Int,
    ) {
        d {
            "trial skip ${trial.id} thermal_retry_exhausted aborts=$abortCount maxRetries=$maxRetries " +
                "label=${trial.label}"
        }
    }

    fun trialFinished(result: PerformanceProfilingTrialResult, trial: PerformanceProfilingTrial) {
        val hs = PerformanceProfilingAnalyzer.domainHs(result, trial.phase)
        d {
            "trial end ${trial.id} valid=${result.valid} fastInvalid=${result.fastButInvalid} " +
                "measureMs=${result.measureMs} hs=${"%.0f".format(hs)} " +
                "reason=${result.invalidReason ?: "—"}"
        }
    }

    fun runLifecycle(event: String, bundleId: String? = null, extra: String = "") {
        d {
            val id = bundleId?.let { " bundle=$it" }.orEmpty()
            val tail = if (extra.isNotEmpty()) " $extra" else ""
            "lifecycle $event$id$tail"
        }
    }

    fun service(event: String, detail: String = "") {
        d {
            if (detail.isEmpty()) "service $event" else "service $event — $detail"
        }
    }

    fun cooldownPending(line: String) {
        d { line }
    }
}