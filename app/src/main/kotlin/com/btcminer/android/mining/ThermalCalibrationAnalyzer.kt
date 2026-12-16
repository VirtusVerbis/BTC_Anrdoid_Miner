package com.btcminer.android.mining

import com.btcminer.android.config.MiningConfig
import kotlin.math.floor

object ThermalCalibrationAnalyzer {

    fun analyze(
        ticks: List<ThermalCalibrationTick>,
        bundleId: String,
        deviceManufacturer: String,
        deviceModel: String,
        deviceProduct: String,
        hasCpuZones: Boolean,
        hasGpuZones: Boolean,
        jsonlFileName: String,
    ): ThermalCalibrationSummary {
        val shadowStop = ticks.count { it.shadowWouldStopCpu || it.shadowWouldStopGpu }
        val shadowThrottle = ticks.count { it.shadowWouldThrottleCpu || it.shadowWouldThrottleGpu }
        val shadowEarly = ticks.count { it.shadowWouldEarlyWarnCpu || it.shadowWouldEarlyWarnGpu }
        val shadowCliff = ticks.count { it.shadowWouldCliffCpu || it.shadowWouldCliffGpu }
        val zoneStats = buildZoneStats(ticks)
        val analysisTicks = ticks.filter {
            it.offsetMs in ThermalCalibrationConstants.ANALYSIS_START_MS..ThermalCalibrationConstants.ANALYSIS_END_MS
        }
        val cpuControlSeries = analysisTicks.map { cpuControlTempC(it) }.filter { it.isFinite() }
        val gpuControlSeries = analysisTicks.map { gpuControlTempC(it) }.filter { it.isFinite() }
        val cpuP95 = percentile95(cpuControlSeries)
        val gpuP95 = percentile95(gpuControlSeries)
        val cpuP50 = percentile50(cpuControlSeries)
        val gpuP50 = percentile50(gpuControlSeries)
        val cpuMax = cpuControlSeries.maxOrNull() ?: Double.NaN
        val gpuMax = gpuControlSeries.maxOrNull() ?: Double.NaN
        val cpuSpread = if (cpuP95.isFinite() && cpuP50.isFinite()) (cpuP95 - cpuP50).coerceAtLeast(0.0) else Double.NaN
        val gpuSpread = if (gpuP95.isFinite() && gpuP50.isFinite()) (gpuP95 - gpuP50).coerceAtLeast(0.0) else Double.NaN
        val osCapCpu = detectOsCap(
            ticks.map { it.offsetMs to (it.cpuMaxMhz ?: Double.NaN) },
            baselineEndMs = ThermalCalibrationConstants.OS_CAP_BASELINE_WINDOW_MS,
        ) { offsetMs -> cpuTempsAtOffset(ticks, offsetMs) }
        val osCapGpu = detectOsCap(
            ticks.map { it.offsetMs to (it.gpuMaxMhz ?: Double.NaN) },
            baselineEndMs = ThermalCalibrationConstants.OS_CAP_BASELINE_WINDOW_MS,
        ) { offsetMs -> gpuTempsAtOffset(ticks, offsetMs) }
        val (recCpu, recGpu, note) = recommendCaps(
            cpuP95, gpuP95, hasCpuZones, hasGpuZones, osCapCpu, osCapGpu,
        )
        val recEarlyPeak = recommendEarlyFullThrottlePeakC(cpuMax, recCpu, hasCpuZones)
        val duration = ticks.lastOrNull()?.offsetMs ?: 0L
        return ThermalCalibrationSummary(
            bundleId = bundleId,
            deviceManufacturer = deviceManufacturer,
            deviceModel = deviceModel,
            deviceProduct = deviceProduct,
            durationMs = duration,
            tickCount = ticks.size,
            shadowStopTicks = shadowStop,
            shadowThrottleTicks = shadowThrottle,
            shadowEarlyWarningTicks = shadowEarly,
            shadowCliffTicks = shadowCliff,
            recommendedMaxCpuTempC = recCpu,
            recommendedMaxGpuTempC = recGpu,
            recommendedEarlyFullThrottlePeakC = recEarlyPeak,
            recommendationNote = note,
            zoneStats = zoneStats,
            cpuP95ControlC = cpuP95,
            cpuP50ControlC = cpuP50,
            cpuSpreadControlC = cpuSpread,
            cpuMaxControlC = cpuMax,
            gpuP95ControlC = gpuP95,
            gpuP50ControlC = gpuP50,
            gpuSpreadControlC = gpuSpread,
            gpuMaxControlC = gpuMax,
            osCapCpu = osCapCpu,
            osCapGpu = osCapGpu,
            jsonlFileName = jsonlFileName,
        )
    }

    fun top3Mean(temps: List<Double>): Double {
        if (temps.isEmpty()) return Double.NaN
        val sorted = temps.sortedDescending()
        val top = sorted.take(3)
        return top.average()
    }

    fun cpuControlTempC(tick: ThermalCalibrationTick): Double {
        val temps = tick.zones.mapNotNull { z ->
            z.tempC.takeIf {
                z.group == ThermalSensorGroup.CPU || z.group == ThermalSensorGroup.CPUSS
            }
        }
        return top3Mean(temps)
    }

    fun gpuControlTempC(tick: ThermalCalibrationTick): Double {
        val temps = tick.zones.mapNotNull { z ->
            z.tempC.takeIf {
                z.group == ThermalSensorGroup.GPU || z.group == ThermalSensorGroup.GPUSS
            }
        }
        return top3Mean(temps)
    }

    fun percentile95(values: List<Double>): Double = percentile(values, 0.95)

    fun percentile50(values: List<Double>): Double = percentile(values, 0.50)

    fun percentile(values: List<Double>, fraction: Double): Double {
        if (values.isEmpty()) return Double.NaN
        val sorted = values.sorted()
        val idx = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    fun recommendCaps(
        cpuP95: Double,
        gpuP95: Double,
        hasCpuZones: Boolean,
        hasGpuZones: Boolean,
        osCapCpu: ThermalCalibrationOsCapEvent?,
        osCapGpu: ThermalCalibrationOsCapEvent?,
    ): Triple<Int, Int, String> {
        val defaultCpu = MiningConfig.COMPUTE_TEMP_DEFAULT_CPU_C
        val defaultGpu = MiningConfig.COMPUTE_TEMP_DEFAULT_GPU_C
        val cpu = when {
            !hasCpuZones -> defaultCpu
            !cpuP95.isFinite() || cpuP95 < ThermalCalibrationConstants.LOW_P95_FALLBACK_C -> defaultCpu
            else -> MiningConfig.clampComputeTempC(
                floor(cpuP95 - ThermalCalibrationConstants.RECOMMEND_MARGIN_C).toInt(),
            )
        }
        val gpu = when {
            !hasGpuZones -> defaultGpu
            !gpuP95.isFinite() || gpuP95 < ThermalCalibrationConstants.LOW_P95_FALLBACK_C -> defaultGpu
            else -> MiningConfig.clampComputeTempC(
                floor(gpuP95 - ThermalCalibrationConstants.RECOMMEND_MARGIN_C).toInt(),
            )
        }
        val note = buildString {
            append("Based on top-3 zone mean p95 (30–180 s). Sliders throttle at max; emergency stop uses avg ≥ ")
            append(MiningConfig.COMPUTE_EMERGENCY_AVG_STOP_C)
            append("°C. ")
            if (cpuP95.isFinite() && floor(cpuP95 - ThermalCalibrationConstants.RECOMMEND_MARGIN_C) >
                MiningConfig.COMPUTE_TEMP_SLIDER_MAX
            ) {
                append("CPU p95 high; try fewer cores or lower intensity. ")
            }
            if (osCapCpu != null) append("CPU max MHz dropped at ${osCapCpu.firstOffsetMs / 1000}s. ")
            if (osCapGpu != null) append("GPU max MHz dropped at ${osCapGpu.firstOffsetMs / 1000}s. ")
            if (cpuP95.isFinite() && cpuP95 < ThermalCalibrationConstants.LOW_P95_FALLBACK_C) {
                append("CPU heat low; default cap suggested. ")
            }
            if (gpuP95.isFinite() && gpuP95 < ThermalCalibrationConstants.LOW_P95_FALLBACK_C) {
                append(
                    "GPU heat low; profile GPU cap may be conservative — warm up before profiling or keep manual GPU max. ",
                )
            }
        }.trim()
        return Triple(cpu, gpu, note)
    }

    fun recommendEarlyFullThrottlePeakC(
        cpuMaxControlC: Double,
        recommendedMaxCpuC: Int,
        hasCpuZones: Boolean,
    ): Int {
        if (!hasCpuZones || !cpuMaxControlC.isFinite()) {
            return MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C
        }
        val fromZonePeak = floor(cpuMaxControlC - 3.0).toInt()
        val fromSliderBuffer = recommendedMaxCpuC + 5
        return MiningConfig.clampEarlyFullThrottlePeakC(
            maxOf(fromSliderBuffer, fromZonePeak),
        )
    }

    internal fun detectOsCap(
        offsetToMaxMhz: List<Pair<Long, Double>>,
        baselineEndMs: Long,
        tempsAt: (Long) -> Pair<Double, Double>,
    ): ThermalCalibrationOsCapEvent? {
        val baselinePeak = offsetToMaxMhz
            .filter { (t, mhz) -> t <= baselineEndMs && mhz.isFinite() }
            .maxOfOrNull { it.second } ?: return null
        if (baselinePeak <= 0) return null
        val threshold = baselinePeak * (1.0 - ThermalCalibrationConstants.OS_CAP_DROP_FRACTION)
        var sustain = 0
        var firstOffset: Long? = null
        var afterMhz = baselinePeak
        for ((offset, mhz) in offsetToMaxMhz.sortedBy { it.first }) {
            if (offset < baselineEndMs || !mhz.isFinite()) continue
            if (mhz <= threshold) {
                sustain++
                if (firstOffset == null) {
                    firstOffset = offset
                    afterMhz = mhz
                }
                if (sustain >= ThermalCalibrationConstants.OS_CAP_SUSTAIN_TICKS && firstOffset != null) {
                    val (p95, peak) = tempsAt(firstOffset)
                    return ThermalCalibrationOsCapEvent(
                        firstOffsetMs = firstOffset,
                        maxMhzBefore = baselinePeak,
                        maxMhzAfter = afterMhz,
                        controlP95AtEvent = p95,
                        zonePeakAtEvent = peak,
                    )
                }
            } else {
                sustain = 0
                firstOffset = null
            }
        }
        return null
    }

    private fun cpuTempsAtOffset(ticks: List<ThermalCalibrationTick>, offsetMs: Long): Pair<Double, Double> =
        controlTempsAtOffset(ticks, offsetMs, ::cpuControlTempC)

    private fun gpuTempsAtOffset(ticks: List<ThermalCalibrationTick>, offsetMs: Long): Pair<Double, Double> =
        controlTempsAtOffset(ticks, offsetMs, ::gpuControlTempC)

    private fun controlTempsAtOffset(
        ticks: List<ThermalCalibrationTick>,
        offsetMs: Long,
        control: (ThermalCalibrationTick) -> Double,
    ): Pair<Double, Double> {
        val tick = ticks.minByOrNull { kotlin.math.abs(it.offsetMs - offsetMs) } ?: return Double.NaN to Double.NaN
        val controlC = control(tick)
        val peak = tick.zones.maxOfOrNull { it.tempC } ?: Double.NaN
        return controlC to peak
    }

    private fun buildZoneStats(ticks: List<ThermalCalibrationTick>): List<ThermalCalibrationZoneStats> {
        val byType = mutableMapOf<String, MutableList<Double>>()
        for (tick in ticks) {
            for (z in tick.zones) {
                byType.getOrPut(z.type) { mutableListOf() }.add(z.tempC)
            }
        }
        return byType.map { (type, temps) ->
            ThermalCalibrationZoneStats(
                type = type,
                minC = temps.min(),
                maxC = temps.max(),
                meanC = temps.average(),
                secondsAtOrAbove80 = temps.count { it >= MiningConfig.COMPUTE_EARLY_FULL_THROTTLE_PEAK_C },
            )
        }.sortedBy { it.type }
    }
}