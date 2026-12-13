package com.btcminer.android.mining

import android.content.Context
import android.os.Build
import com.btcminer.android.config.MiningConfig

class ThermalCalibrationRecorder(
    context: Context,
) {
    private val fileStore = ThermalCalibrationFileStore(context)
    private var bundleId: String? = null
    private var sessionStartMs: Long = 0L
    private val ticks = mutableListOf<ThermalCalibrationTick>()
    private var shadowCpuEmergencyState = ComputeThermalControl.ComputeEmergencyStopState()
    private var shadowGpuEmergencyState = ComputeThermalControl.ComputeEmergencyStopState()
    private var shadowCpuThrottleState = ComputeThermalControl.ThermalThrottleState()
    private var shadowGpuThrottleState = ComputeThermalControl.ThermalThrottleState()
    private var shadowCpuEarlyState = ComputeEarlyWarning.State()
    private var shadowGpuEarlyState = ComputeEarlyWarning.State()

    fun begin(): String {
        bundleId = fileStore.newBundleId()
        sessionStartMs = System.currentTimeMillis()
        ticks.clear()
        val now = System.currentTimeMillis()
        shadowCpuEmergencyState = ComputeThermalControl.ComputeEmergencyStopState()
        shadowGpuEmergencyState = ComputeThermalControl.ComputeEmergencyStopState()
        shadowCpuThrottleState = ComputeThermalControl.ThermalThrottleState()
        shadowGpuThrottleState = ComputeThermalControl.ThermalThrottleState()
        shadowCpuEarlyState = ComputeEarlyWarning.resetSession(ComputeEarlyWarning.State(), now)
        shadowGpuEarlyState = ComputeEarlyWarning.State()
        val header = JSONObjectHeader(
            bundleId!!,
            Build.MANUFACTURER,
            Build.MODEL,
            Build.PRODUCT,
            sessionStartMs,
        )
        fileStore.appendJsonlLine(bundleId!!, header.toJson())
        return bundleId!!
    }

    fun onTick(
        config: MiningConfig,
        batteryApiC: Double?,
        hashrateHs: Double,
    ) {
        val id = bundleId ?: return
        val offsetMs = System.currentTimeMillis() - sessionStartMs
        val snap = DeviceTelemetryReader.readSnapshot()
        val zones = DeviceTelemetryReader.readZoneReadingsForCalibration().map { r ->
            ThermalCalibrationZoneSample(
                type = r.meta.type,
                group = r.meta.group,
                zoneId = r.meta.zoneId,
                cluster = r.meta.cluster,
                core = r.meta.core,
                tempC = r.tempC,
            )
        }
        val cpuPolicies = DeviceTelemetryReader.readCpuPolicyClocks().map { p ->
            ThermalCalibrationPolicyClock(
                policyId = p.policyId,
                curMhz = p.curKhz?.let { it / 1000.0 },
                maxMhz = p.maxKhz?.let { it / 1000.0 },
            )
        }
        val cpuCurMhz = snap.cpuCurKhz?.let { it / 1000.0 }
        val cpuMaxMhz = snap.cpuMaxKhz?.let { it / 1000.0 }
        val gpuCurMhz = snap.gpuCurHz?.let { it / 1_000_000.0 }
        val gpuMaxMhz = snap.gpuMaxHz?.let { it / 1_000_000.0 }

        val cpuStats = ComputeThermalControl.domainTempStats(snap, ComputeThermalControl.Domain.CPU)
        val gpuStats = ComputeThermalControl.domainTempStats(snap, ComputeThermalControl.Domain.GPU)
        var wouldStopCpu = false
        var wouldStopGpu = false
        var wouldThrottleCpu = false
        var wouldThrottleGpu = false
        var wouldEarlyWarnCpu = false
        var wouldEarlyWarnGpu = false
        var wouldCliffCpu = false
        var wouldCliffGpu = false
        var cpuEarlySleepMs = 0L
        val nowMs = System.currentTimeMillis()
        val earlyPeakC = config.resolveEarlyFullThrottlePeakC()
        if (cpuStats != null && config.maxWorkerThreads > 0) {
            val emergency = ComputeThermalControl.stepComputeEmergencyStop(cpuStats, shadowCpuEmergencyState)
            shadowCpuEmergencyState = emergency.state
            wouldStopCpu = emergency.shouldStop
            val top3 = ComputeThermalControl.top3MeanForDomain(snap, ComputeThermalControl.Domain.CPU)
            val cliffTempRaw = ComputeThermalControl.cliffControlTempC(cpuStats, top3)
            val cliffTemp = ComputeThermalControl.emaCliffControlTempC(
                cliffTempRaw,
                shadowCpuThrottleState.filteredCliffTempC,
            )
            val early = ComputeEarlyWarning.stepCpu(
                stats = cpuStats,
                top3MeanC = top3,
                userMaxC = config.maxCpuTempC,
                cpuMaxKhz = snap.cpuMaxKhz,
                nowMs = nowMs,
                previous = shadowCpuEarlyState,
                earlyFullThrottlePeakC = earlyPeakC,
            )
            shadowCpuEarlyState = early.state
            val cpuThrottlePrevious = shadowCpuThrottleState.copy(filteredCliffTempC = cliffTemp)
            val step = ComputeThermalControl.stepThermalThrottle(
                tempC = cliffTemp,
                userMaxC = config.maxCpuTempC,
                autoTuningEnabled = config.autoTuningByCpuTemp,
                previous = cpuThrottlePrevious,
            )
            shadowCpuThrottleState = step.state.copy(filteredCliffTempC = cliffTemp)
            cpuEarlySleepMs = ComputeEarlyWarning.effectiveEarlySleepMs(
                step = early,
                cliffSleepMs = step.sleepForEngineMs,
                cliffTempC = cliffTemp,
                userMaxC = config.maxCpuTempC,
                autoTuningEnabled = config.autoTuningByCpuTemp,
            )
            val combined = maxOf(step.sleepForEngineMs, cpuEarlySleepMs)
            wouldThrottleCpu = combined > 0L || step.state.lastThrottleActive || early.precursorActive
            wouldEarlyWarnCpu = early.precursorActive && !early.atFullCliff
            wouldCliffCpu = early.atFullCliff || step.sleepForEngineMs >= MiningForegroundService.THROTTLE_SLEEP_MS
        }
        if (gpuStats != null && config.gpuEnabled) {
            val emergency = ComputeThermalControl.stepComputeEmergencyStop(gpuStats, shadowGpuEmergencyState)
            shadowGpuEmergencyState = emergency.state
            wouldStopGpu = emergency.shouldStop
            val top3 = ComputeThermalControl.top3MeanForDomain(snap, ComputeThermalControl.Domain.GPU)
            val cliffTempRaw = ComputeThermalControl.cliffControlTempC(gpuStats, top3)
            val cliffTemp = ComputeThermalControl.emaCliffControlTempC(
                cliffTempRaw,
                shadowGpuThrottleState.filteredCliffTempC,
            )
            val earlyGpu = ComputeEarlyWarning.stepGpu(
                stats = gpuStats,
                top3MeanC = top3,
                userMaxC = config.maxGpuTempC,
                gpuMaxHz = snap.gpuMaxHz,
                nowMs = nowMs,
                previous = shadowGpuEarlyState,
                earlyFullThrottlePeakC = earlyPeakC,
            )
            shadowGpuEarlyState = earlyGpu.state
            val gpuThrottlePrevious = shadowGpuThrottleState.copy(filteredCliffTempC = cliffTemp)
            val step = ComputeThermalControl.stepThermalThrottle(
                tempC = cliffTemp,
                userMaxC = config.maxGpuTempC,
                autoTuningEnabled = config.autoTuningByGpuTemp,
                previous = gpuThrottlePrevious,
            )
            shadowGpuThrottleState = step.state.copy(filteredCliffTempC = cliffTemp)
            val gpuEarlyEffective = ComputeEarlyWarning.effectiveEarlySleepMs(
                step = earlyGpu,
                cliffSleepMs = step.sleepForEngineMs,
                cliffTempC = cliffTemp,
                userMaxC = config.maxGpuTempC,
                autoTuningEnabled = config.autoTuningByGpuTemp,
            )
            val gpuHealthy = ComputeEarlyWarning.isGpuHealthyForEarlyDecoupling(
                gpuCliffControlTempC = cliffTemp,
                maxGpuTempC = config.maxGpuTempC,
                earlyGpu = earlyGpu.copy(sleepMs = gpuEarlyEffective),
                gpuCurHz = snap.gpuCurHz,
                gpuMaxHz = snap.gpuMaxHz,
            )
            val gpuEarlySleep = ComputeEarlyWarning.gpuEarlySleepMs(
                cpuEarlySleepMs = cpuEarlySleepMs,
                gpuEarlySleepMs = gpuEarlyEffective,
                gpuHealthy = gpuHealthy,
            )
            val combined = maxOf(step.sleepForEngineMs, gpuEarlySleep)
            wouldThrottleGpu = combined > 0L || step.state.lastThrottleActive || earlyGpu.precursorActive
            wouldEarlyWarnGpu = earlyGpu.precursorActive && !earlyGpu.atFullCliff
            wouldCliffGpu = earlyGpu.atFullCliff || step.sleepForEngineMs >= MiningForegroundService.THROTTLE_SLEEP_MS
        }

        val tick = ThermalCalibrationTick(
            offsetMs = offsetMs,
            phase = "mining",
            batteryApiC = batteryApiC,
            hashrateHs = hashrateHs,
            zones = zones,
            cpuCurMhz = cpuCurMhz,
            cpuMaxMhz = cpuMaxMhz,
            gpuCurMhz = gpuCurMhz,
            gpuMaxMhz = gpuMaxMhz,
            cpuPolicies = cpuPolicies,
            shadowWouldThrottleCpu = wouldThrottleCpu,
            shadowWouldThrottleGpu = wouldThrottleGpu,
            shadowWouldStopCpu = wouldStopCpu,
            shadowWouldStopGpu = wouldStopGpu,
            shadowWouldEarlyWarnCpu = wouldEarlyWarnCpu,
            shadowWouldEarlyWarnGpu = wouldEarlyWarnGpu,
            shadowWouldCliffCpu = wouldCliffCpu,
            shadowWouldCliffGpu = wouldCliffGpu,
        )
        ticks.add(tick)
        fileStore.appendJsonlLine(id, ThermalCalibrationJson.tickToJson(tick))
    }

    fun finish(): ThermalCalibrationSummary? {
        val id = bundleId ?: return null
        val hasCpu = DeviceTelemetryReader.hasCpuThermalControl()
        val hasGpu = DeviceTelemetryReader.hasGpuThermalControl()
        val summary = ThermalCalibrationAnalyzer.analyze(
            ticks = ticks.toList(),
            bundleId = id,
            deviceManufacturer = Build.MANUFACTURER ?: "",
            deviceModel = Build.MODEL ?: "",
            deviceProduct = Build.PRODUCT ?: "",
            hasCpuZones = hasCpu,
            hasGpuZones = hasGpu,
            jsonlFileName = "$id.jsonl",
        )
        fileStore.writeSummary(id, ThermalCalibrationJson.summaryToJson(summary))
        bundleId = null
        ticks.clear()
        return summary
    }

    fun remainingMs(calibrationEndElapsedMs: Long): Long =
        (calibrationEndElapsedMs - (System.currentTimeMillis() - sessionStartMs)).coerceAtLeast(0L)

    private data class JSONObjectHeader(
        val bundleId: String,
        val manufacturer: String,
        val model: String,
        val product: String,
        val startMs: Long,
    ) {
        fun toJson(): String = org.json.JSONObject().apply {
            put("header", true)
            put("bundleId", bundleId)
            put("manufacturer", manufacturer)
            put("model", model)
            put("product", product)
            put("startMs", startMs)
            put("schema", 2)
        }.toString()
    }
}