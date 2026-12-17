package com.btcminer.android.mining

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Build.VERSION_CODES
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.BatteryManager
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.btcminer.android.AppLog
import com.btcminer.android.MainActivity
import com.btcminer.android.R
import com.btcminer.android.config.MiningConfig
import com.btcminer.android.config.MiningConfigRepository
import com.btcminer.android.network.StratumPinCapture
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MiningForegroundService : Service() {

    private lateinit var configRepository: MiningConfigRepository
    private lateinit var statsRepository: MiningStatsRepository
    private lateinit var pendingSharesRepository: PendingSharesRepository
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRefCount = 0
    private val wakeLockLock = Any()
    private var alarmPendingIntent: PendingIntent? = null
    private val throttleStateRef = AtomicReference(ThrottleState(100, false))
    private val miningAdpfSession by lazy { MiningAdpfSession(applicationContext) }
    private val engine: MiningEngine by lazy {
        val e = NativeMiningEngine(
            throttleStateRef,
            onPoolRedirectRequested = { host, port -> handler.post { showPoolRedirectNotification(host, port) } },
            getStratumPin = configRepository::getStratumPin,
            onPinVerified = { handler.post { Toast.makeText(applicationContext, R.string.security_confirmed_pool_cert_verified, Toast.LENGTH_SHORT).show() } },
            pendingSharesRepository = pendingSharesRepository,
            isBothWifiAndDataUnavailable = { MiningConstraints.isBothWifiAndDataUnavailable(applicationContext) },
            statsLogExtra = {
                val intent = applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (intent == null) "battery=—, "
                else {
                    val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                    if (tempTenths == 0) "battery=—, " else "battery=${"%.1f".format(tempTenths / 10.0)}°C, "
                }
            },
            onGpuRetry = { attempt ->
                handler.post { gpuRetryUiListener?.onGpuRetry(attempt) }
            },
            onGpuResumed = {
                handler.post { gpuRetryUiListener?.onGpuResumed() }
            },
            onSessionBestDifficultyRecord = { recordedAtMs, difficulty ->
                handler.post {
                    val start = miningStartTimeMillis ?: return@post
                    statsRepository.appendBestDifficultyEvent(recordedAtMs, difficulty, start)
                }
            },
        )
        e.loadPersistedStats(statsRepository.get())
        e
    }
    private var constraintReceiver: BroadcastReceiver? = null
    @Volatile
    private var lastBatteryThrottleActive = false
    @Volatile
    private var lastHashrateThrottleActive = false
    @Volatile
    private var lastCpuThrottleActive = false
    /** CPU throttle delay (ms) when CPU usage target is set and over target. */
    @Volatile
    private var cpuThrottleSleepMs: Long = 0L
    private var miningStartTimeMillis: Long? = null
    /** Wall-clock start of the current hashing segment (not including paused resume gaps). */
    private var hashingSegmentStartMs: Long? = null
    private var sessionAccumulatedHashedMs: Long = 0L
    private val startInProgress = AtomicBoolean(false)
    private var watchdogPendingIntent: PendingIntent? = null

    /** Engine totals at session start; [getSessionShareDisplayedCounts] subtracts these for dashboard page 1. */
    private var sessionBaselineAcceptedShares = 0L
    private var sessionBaselineRejectedShares = 0L
    private var sessionBaselineIdentifiedShares = 0L
    private var sessionBaselineIdentifiedSharesCpu = 0L
    private var sessionBaselineIdentifiedSharesGpu = 0L
    private var sessionBaselineBlockTemplates = 0L

    /** Current throttle sleep (ms) when auto-tuning is ON. 0–60_000. */
    @Volatile
    private var autoTuningThrottleSleepMs: Long = 0L
    /** Last adjustment direction for dashboard: 0 = NONE, 1 = DECREASING, 2 = INCREASING */
    @Volatile
    private var autoTuningDirection: Int = 0

    @Volatile
    private var cpuThermalThrottleState = ComputeThermalControl.ThermalThrottleState()

    @Volatile
    private var gpuThermalThrottleState = ComputeThermalControl.ThermalThrottleState()

    @Volatile
    private var cpuPrecisionState = PrecisionThermalControl.State()

    @Volatile
    private var gpuPrecisionState = PrecisionThermalControl.State()

    private var lastCpuPrecisionTelemetry: PrecisionThermalControl.Telemetry? = null

    private var lastGpuPrecisionTelemetry: PrecisionThermalControl.Telemetry? = null

    private var precisionStopFlushCpuSettledSec = 0

    private var precisionStopFlushGpuSettledSec = 0

    private val precisionLearnerStore by lazy { PrecisionThermalLearnerStore(applicationContext) }

    private val thermalCalibrationFileStore by lazy { ThermalCalibrationFileStore(applicationContext) }

    private var lastPrecisionLogSignature: String? = null

    private val thermalEarlyLogState = ThermalEarlyDiagnostics.RateState()

    private var thermalV2State = ThermalV2Coordinator.State()

    private var lastThermalV2ShadowSignature: String? = null

    private var lastThermalV2ShadowHeartbeatMs: Long = 0L

    private var lastThermalV2ContextMs: Long = 0L

    @Volatile
    private var cpuEmergencyStopState = ComputeThermalControl.ComputeEmergencyStopState()

    @Volatile
    private var gpuEmergencyStopState = ComputeThermalControl.ComputeEmergencyStopState()

    @Volatile
    private var cpuEarlyWarningState = ComputeEarlyWarning.State()

    @Volatile
    private var gpuEarlyWarningState = ComputeEarlyWarning.State()

    @Volatile
    private var cpuCooldownState = ComputeThermalCooldown.State()

    @Volatile
    private var gpuCooldownState = ComputeThermalCooldown.State()

    @Volatile
    private var cpuHybridGateState = ComputeHybridCliffGate.SessionState()

    @Volatile
    private var gpuHybridGateState = ComputeHybridCliffGate.SessionState()

    @Volatile
    private var packageThermalPolicyState = ComputePackageThermalPolicy.State()

    @Volatile
    private var throttleLaneSnapshot = ThrottleLaneSnapshot()

    private var lastComputeThermalLogMs: Long = 0L

    /** Dedupes [maybeLogThrottleUi]; cleared on thermal session reset. */
    private var lastThrottleUiLogSignature: String? = null

    private var lastThrottleUiHeartbeatMs: Long = 0L

    @Volatile
    private var thermalCalibrationActive = false

    private var thermalCalibrationEndMs: Long = 0L

    private var thermalCalibrationRecorder: ThermalCalibrationRecorder? = null

    private var thermalCalibrationRecorderStarted = false

    private val thermalCalibrationStopPosted = AtomicBoolean(false)

    @Volatile
    private var thermalCalibrationNotificationLabel: String? = null

    @Volatile
    private var performanceProfilingActive = false

    private var performanceProfilingOrchestrator: PerformanceProfilingOrchestrator? = null

    @Volatile
    private var performanceProfilingNotificationLabel: String? = null

    private var lastProfilingEngineConfigKey: String? = null

    /** Engine stopped during [PerformanceProfilingRunStatus.THERMAL_PAUSED]; throttle loop keeps running. */
    private var profilingMiningPausedForCooling = false

    @Volatile
    private var performanceProfilingPendingWaits: List<PerformanceProfilingWaitItem> = emptyList()
    private var profilingPhaseTelemetryBlock: String = ""

    private var lastProfilingCooldownLogSignature: String = ""

    /** Inter-trial engine swap; must not run concurrently or overlap [NativeMiningEngine.stop]/start. */
    @Volatile
    private var profilingEngineRecycleInProgress = false

    /** Partial wake lock held for the whole profiling session (independent of Config Partial Wake Lock). */
    @Volatile
    private var profilingSessionWakeLockHeld = false
    private var profilingKeepScreenVisible = false

    /** Samples (timestampMs, processCpuJiffies, systemCpuJiffies) for rolling-window CPU %. */
    private val cpuUtilizationSamples = mutableListOf<Triple<Long, Long, Long>>()

    /** Throttle CPU jiffies failure logs to once per 60s to avoid log spam when /proc/stat is blocked (e.g. EACCES). */
    private var lastCpuJiffiesFailureLogMs: Long = 0
    private fun logCpuJiffiesFailureIfThrottled(msg: () -> String) {
        val now = System.currentTimeMillis()
        if (now - lastCpuJiffiesFailureLogMs >= 60_000) {
            lastCpuJiffiesFailureLogMs = now
            AppLog.d(LOG_TAG, msg)
        }
    }

    private val throttleThreadRunning = AtomicBoolean(false)
    private var throttleThread: Thread? = null

    private val handler = Handler(Looper.getMainLooper())
    private val sampleExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mining-sample").apply { isDaemon = true }
    }
    private val hashrateHistoryLock = Any()
    private val hashrateHistoryCpu = mutableListOf<Double>()
    private val hashrateHistoryGpu = mutableListOf<Double>()
    /** Wall-clock seconds since [miningStartTimeMillis] at each sample (aligned with CPU/GPU entries). */
    private val hashrateHistoryElapsedSec = mutableListOf<Float>()
    /** Per-sample battery temperature in Celsius (aligned with CPU/GPU/elapsed entries). */
    private val batteryTempHistoryCelsius = mutableListOf<Float>()
    private val telemetryHistoryCpussAvgC = mutableListOf<Float>()
    private val telemetryHistoryCpuAvgC = mutableListOf<Float>()
    private val telemetryHistoryGpussAvgC = mutableListOf<Float>()
    private val telemetryHistoryGpuAvgC = mutableListOf<Float>()
    private val telemetryHistorySkinC = mutableListOf<Float>()
    private val telemetryHistoryBatteryAvgC = mutableListOf<Float>()
    private val telemetryHistoryCpuClkMhz = mutableListOf<Float>()
    private val telemetryHistoryGpuClkMhz = mutableListOf<Float>()
    private val telemetryHistoryAvgWorkMs = mutableListOf<Float>()
    @Volatile
    private var lastChartSnapshotSaveMs: Long = 0L
    @Volatile
    private var lastMiningTimeCheckpointSaveMs: Long = 0L
    @Volatile
    private var lastThermalReadMs: Long = 0L
    /** UI-only: hashrate history and notification. Heavy work runs on [sampleExecutor]; only startForeground on main. */
    private val sampleRunnable: Runnable = object : Runnable {
        override fun run() {
            val self = this
            if (engine.isRunning()) {
                sampleExecutor.execute {
                    val status = engine.getStatus()
                    if (status.state == MiningStatus.State.Mining) {
                        val tempTenthsC = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
                        synchronized(hashrateHistoryLock) {
                            hashrateHistoryCpu.add(status.hashrateHs)
                            hashrateHistoryGpu.add(if (status.gpuAvailable) status.gpuHashrateHs else 0.0)
                            val tempC = if (tempTenthsC != 0) tempTenthsC / 10f else Float.NaN
                            val elapsedSec = (currentHashedElapsedMs() / 1000.0).toFloat()
                            hashrateHistoryElapsedSec.add(elapsedSec)
                            batteryTempHistoryCelsius.add(tempC)
                            val batteryApiTempC = if (tempTenthsC != 0) tempTenthsC / 10.0 else null
                            val telemetrySample = TelemetryChartSample.aggregateForChart(
                                DeviceTelemetryReader.readSnapshot(),
                                batteryApiTempC,
                            )
                            telemetryHistoryCpussAvgC.add(telemetrySample.cpussAvgC)
                            telemetryHistoryCpuAvgC.add(telemetrySample.cpuAvgC)
                            telemetryHistoryGpussAvgC.add(telemetrySample.gpussAvgC)
                            telemetryHistoryGpuAvgC.add(telemetrySample.gpuAvgC)
                            telemetryHistorySkinC.add(telemetrySample.skinC)
                            telemetryHistoryBatteryAvgC.add(telemetrySample.batteryAvgC)
                            telemetryHistoryCpuClkMhz.add(telemetrySample.cpuClkMhz)
                            telemetryHistoryGpuClkMhz.add(telemetrySample.gpuClkMhz)
                            telemetryHistoryAvgWorkMs.add(engine.drainChartAvgWorkMs())
                        }
                        maybeRefreshThermalUiState(tempTenthsC)
                        maybePersistRuntimeSnapshots(force = false)
                    }
                    val contentText = when {
                        performanceProfilingNotificationLabel != null -> performanceProfilingNotificationLabel!!
                        thermalCalibrationNotificationLabel != null -> thermalCalibrationNotificationLabel!!
                        MiningConstraints.isBothWifiAndDataUnavailable(applicationContext) && status.connectionLost ->
                            getString(R.string.mining_reconnecting)
                        else -> getString(R.string.mining_notification_text)
                    }
                    val notification = buildNotification(contentText)
                    handler.post {
                        if (engine.isRunning()) {
                            startForeground(NOTIFICATION_ID, notification)
                            handler.postDelayed(self, 1000L)
                        }
                    }
                }
            } else {
                handler.postDelayed(self, 1000L)
            }
        }
    }

    /**
     * Reads current process and system CPU times (jiffies). Returns null on read/parse error.
     * Process: utime+stime from /proc/self/stat; system: sum of first line of /proc/stat (cpu ...).
     */
    private fun readCpuJiffies(): Pair<Long, Long>? {
        val processStat = runCatching {
            File("/proc/self/stat").readText()
        }.getOrNull()
        if (processStat == null) {
            AppLog.d(LOG_TAG) { "readCpuJiffies: /proc/self/stat read failed" }
            return null
        }
        val rparen = processStat.lastIndexOf(')')
        if (rparen < 0) {
            AppLog.d(LOG_TAG) { "readCpuJiffies: no ')' in process stat" }
            return null
        }
        val afterComm = processStat.substring(rparen + 1).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (afterComm.size < 13) {
            AppLog.d(LOG_TAG) { "readCpuJiffies: afterComm.size=${afterComm.size} < 13" }
            return null
        }
        val utime = afterComm[11].toLongOrNull()
        val stime = afterComm[12].toLongOrNull()
        if (utime == null || stime == null) {
            AppLog.d(LOG_TAG) { "readCpuJiffies: utime/stime parse failed (utime=$utime stime=$stime)" }
            return null
        }
        val processJiffies = utime + stime
        val statLine = runCatching {
            File("/proc/stat").readLines().firstOrNull()
        }.fold(
            onSuccess = { line ->
                if (line == null) logCpuJiffiesFailureIfThrottled { "readCpuJiffies: /proc/stat first line null (empty file?)" }
                line
            },
            onFailure = { null }
        )
        if (statLine == null) {
            return null
        }
        val cpuParts = statLine.split(Regex("\\s+")).drop(1).filter { it.isNotEmpty() }.take(8)
        if (cpuParts.size < 4) {
            AppLog.d(LOG_TAG) { "readCpuJiffies: cpuParts.size=${cpuParts.size} < 4" }
            return null
        }
        var systemJiffies = 0L
        for (p in cpuParts) {
            val v = p.toLongOrNull()
            if (v == null) {
                AppLog.d(LOG_TAG) { "readCpuJiffies: system jiffies parse failed for part '$p'" }
                return null
            }
            systemJiffies += v
        }
        return processJiffies to systemJiffies
    }

    private fun nativeEngine(): NativeMiningEngine = engine as NativeMiningEngine

    private fun syncExperimentalPerformance(config: MiningConfig) {
        NativeMiner.applyVulkanPerformanceConfig(config.useVulkanGlobalQueuePriority)
        miningAdpfSession.setEnabled(config.useAdpfPerformanceHints)
        nativeEngine().performanceHintBridge =
            if (config.useAdpfPerformanceHints) miningAdpfSession.bridge else null
    }

    private fun clearExperimentalPerformance() {
        nativeEngine().performanceHintBridge = null
        miningAdpfSession.close()
    }

    /** Runs on a dedicated thread; updates throttle every second so it is not deferred during Doze. */
    private fun runThrottleLoop() {
        miningAdpfSession.bridge.registerWorkerThread()
        while (throttleThreadRunning.get()) {
            if (performanceProfilingActive) {
                if (!runProfilingThrottleLoopIteration()) return
                try {
                    Thread.sleep(1000L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }
            if (!engine.isRunning()) break
            val config = configRepository.getConfig()
            val status = engine.getStatus()
            val tempTenthsC = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val tempC = tempTenthsC / 10.0
            val totalHs = status.hashrateHs + if (status.gpuAvailable) status.gpuHashrateHs else 0.0

            val stopDueToOverheat = tempTenthsC != 0 && tempC >= MiningConfig.BATTERY_TEMP_HARD_STOP_C
            val resumeTempC = config.maxBatteryTempC * 0.9
            lastBatteryThrottleActive = when {
                tempTenthsC == 0 -> lastBatteryThrottleActive
                tempC >= config.maxBatteryTempC -> true
                tempC <= resumeTempC -> false
                else -> lastBatteryThrottleActive
            }
            val hashrateTarget = config.hashrateTargetHps
            lastHashrateThrottleActive = when {
                hashrateTarget == null -> false
                totalHs > hashrateTarget -> true
                totalHs <= hashrateTarget * 0.9 -> false
                else -> lastHashrateThrottleActive
            }
            if (stopDueToOverheat) {
                val tempAtStopC = tempTenthsC / 10f
                handler.post {
                    shutdownSessionDueToOverheat(HeatStopCause.BATTERY, tempAtStopC)
                }
                return
            }
            val telemetrySnap = DeviceTelemetryReader.readSnapshot()
            val cpuStats = ComputeThermalControl.domainTempStats(telemetrySnap, ComputeThermalControl.Domain.CPU)
            val gpuStats = ComputeThermalControl.domainTempStats(telemetrySnap, ComputeThermalControl.Domain.GPU)
            var cpuThermalSleep = 0L
            var gpuThermalSleep = 0L
            var laneBatterySleep = 0L
            var laneCpuCliffSleep = 0L
            var laneCpuEarlySleep = 0L
            var laneGpuCliffSleep = 0L
            var laneGpuEarlySleep = 0L
            var laneHashrateSleep = 0L
            var laneCpuUtilSleep = 0L
            var laneCpuHybridAllowFull: Boolean? = null
            var laneCpuHybridDeferHunt: Boolean? = null
            var laneGpuHybridAllowFull: Boolean? = null
            var laneGpuHybridDeferHunt: Boolean? = null
            var laneGpuEarlyCoupleSkip: Boolean? = null
            var laneGpuHealthyForPackage = false
            var laneCpuPackageSleep = 0L
            var v2CpuExtraTempMs = 0L
            var v2GpuExtraTempMs = 0L
            var cpuAutoTuneEngineMs = 0L
            var gpuAutoTuneEngineMs = 0L
            val unifiedV2Apply = config.unifiedThermalControlV2 &&
                config.unifiedThermalV2PrerequisitesMet() &&
                !thermalCalibrationActive &&
                !performanceProfilingActive
            val earlyPeakC = config.resolveEarlyFullThrottlePeakC()
            if (thermalCalibrationActive && engine.isRunning()) {
                maybeRunThermalCalibrationTick(config, tempC, tempTenthsC, totalHs)
                if (System.currentTimeMillis() >= thermalCalibrationEndMs &&
                    thermalCalibrationEndMs > 0L &&
                    thermalCalibrationStopPosted.compareAndSet(false, true)
                ) {
                    handler.post { completeThermalCalibrationAndStop() }
                    return
                }
            } else if (!thermalCalibrationActive) {
                val nowMs = System.currentTimeMillis()
                if (config.maxWorkerThreads > 0) {
                    cpuStats?.let { stats ->
                        val emergency = ComputeThermalControl.stepComputeEmergencyStop(stats, cpuEmergencyStopState)
                        cpuEmergencyStopState = emergency.state
                        maybeLogComputeThermal("CPU", stats, emergency.state.avgStreak, 0)
                        if (emergency.shouldStop && emergency.stopTempC != null) {
                            val temp = emergency.stopTempC.toFloat()
                            handler.post {
                                shutdownSessionDueToOverheat(HeatStopCause.CPU, temp)
                            }
                            return
                        }
                    }
                }
                if (config.gpuEnabled) {
                    gpuStats?.let { stats ->
                        val emergency = ComputeThermalControl.stepComputeEmergencyStop(stats, gpuEmergencyStopState)
                        gpuEmergencyStopState = emergency.state
                        maybeLogComputeThermal("GPU", stats, emergency.state.avgStreak, 0)
                        if (emergency.shouldStop && emergency.stopTempC != null) {
                            val temp = emergency.stopTempC.toFloat()
                            handler.post {
                                shutdownSessionDueToOverheat(HeatStopCause.GPU, temp)
                            }
                            return
                        }
                    }
                }
                var cpuEarlySleepMs = 0L
                var gpuEarlySleepMs = 0L
                var cpuEarlyFullCliff = false
                var gpuEarlyFullCliff = false
                val sessionElapsedMs = sessionElapsedForHybridGate(nowMs)
                val cpuPolicies = DeviceTelemetryReader.readCpuPolicyClocks()
                val cpuMhzSample = ComputeHybridCliffGate.cpuSampleFromSnapshot(telemetrySnap, cpuPolicies)
                cpuHybridGateState = ComputeHybridCliffGate.tickCpu(cpuHybridGateState, cpuMhzSample, sessionElapsedMs)
                val gpuMhzSample = ComputeHybridCliffGate.GpuMhzSample(
                    curHz = telemetrySnap.gpuCurHz,
                    maxHz = telemetrySnap.gpuMaxHz,
                )
                gpuHybridGateState = ComputeHybridCliffGate.tickGpu(gpuHybridGateState, gpuMhzSample, sessionElapsedMs)
                if (config.maxWorkerThreads > 0 && cpuStats != null) {
                    val top3 = ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.CPU)
                    val cpuHybrid = if (config.autoTuningByCpuTemp) {
                        ComputeHybridCliffGate.contextForCpu(cpuHybridGateState, cpuMhzSample, sessionElapsedMs)
                    } else {
                        null
                    }
                    cpuHybrid?.let {
                        laneCpuHybridAllowFull = it.allowsFullCliffThrottle
                        laneCpuHybridDeferHunt = it.deferHuntBandRamp
                    }
                    val early = ComputeEarlyWarning.stepCpu(
                        stats = cpuStats,
                        top3MeanC = top3,
                        userMaxC = config.maxCpuTempC,
                        cpuMaxKhz = telemetrySnap.cpuMaxKhz,
                        nowMs = nowMs,
                        previous = cpuEarlyWarningState,
                        earlyFullThrottlePeakC = earlyPeakC,
                    )
                    cpuEarlyWarningState = early.state
                    val cliffTemp = ComputeThermalControl.cliffControlTempC(cpuStats, top3)
                    val cliffTempForThrottle = ComputeThermalControl.emaCliffControlTempC(
                        cliffTemp,
                        cpuThermalThrottleState.filteredCliffTempC,
                    )
                    val cliffSleep = if (
                        DeviceTelemetryReader.hasCpuThermalControl()
                    ) {
                        val throttlePrevious = cpuThermalThrottleState.copy(
                            filteredCliffTempC = cliffTempForThrottle,
                        )
                        val step = stepCpuThermalAutoTune(
                            config = config,
                            cliffTempForThrottle = cliffTempForThrottle,
                            throttlePrevious = throttlePrevious,
                            cpuHybrid = cpuHybrid,
                            domainHs = status.hashrateHs,
                            earlySleepMs = early.sleepMs,
                            capEngineSleepAtChunk = unifiedV2Apply,
                        )
                        cpuThermalThrottleState = step.state.copy(filteredCliffTempC = cliffTempForThrottle)
                        cpuAutoTuneEngineMs = step.sleepForEngineMs
                        step.sleepForEngineMs
                    } else {
                        0L
                    }
                    laneCpuCliffSleep = cliffSleep
                    cpuEarlySleepMs = ComputeEarlyWarning.effectiveEarlySleepMs(
                        step = early,
                        cliffSleepMs = cliffSleep,
                        cliffTempC = cliffTemp,
                        userMaxC = config.maxCpuTempC,
                        autoTuningEnabled = config.autoTuningByCpuTemp,
                    )
                    laneCpuEarlySleep = cpuEarlySleepMs
                    if (unifiedV2Apply) {
                        val cap = config.throttleChunkCapMs()
                        v2CpuExtraTempMs = maxOf(cpuAutoTuneEngineMs.coerceAtMost(cap), cpuEarlySleepMs)
                    }
                    cpuThermalSleep = maxOf(cliffSleep, cpuEarlySleepMs)
                    cpuEarlyFullCliff = cpuThermalSleep >= THROTTLE_SLEEP_MS
                    if (DeviceTelemetryReader.hasCpuThermalControl()) {
                        ThermalEarlyDiagnostics.maybeLog(
                            ThermalEarlyDiagnostics.snapshotFromStep(
                                domain = "CPU",
                                step = early,
                                effectiveSleepMs = cpuEarlySleepMs,
                                cliffTempC = cliffTemp,
                                top3MeanC = top3,
                                cliffSleepMs = cliffSleep,
                            ),
                            thermalEarlyLogState,
                        )
                    }
                    val cool = ComputeThermalCooldown.step(
                        stats = cpuStats,
                        top3MeanC = top3,
                        userMaxC = config.maxCpuTempC,
                        domainThrottleSleepMs = cliffSleep,
                        earlySleepMs = cpuEarlySleepMs,
                        atFullCliff = cpuEarlyFullCliff,
                        nowMs = nowMs,
                        previous = cpuCooldownState,
                    )
                    cpuCooldownState = cool.state
                    if (cool.shouldGiveUp) {
                        val temp = cliffTemp.toFloat()
                        handler.post {
                            shutdownSessionDueToOverheat(HeatStopCause.CPU_COOLDOWN, temp)
                        }
                        return
                    }
                }
                if (config.gpuEnabled && gpuStats != null) {
                    val top3 = ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.GPU)
                    val earlyGpu = ComputeEarlyWarning.stepGpu(
                        stats = gpuStats,
                        top3MeanC = top3,
                        userMaxC = config.maxGpuTempC,
                        gpuMaxHz = telemetrySnap.gpuMaxHz,
                        nowMs = nowMs,
                        previous = gpuEarlyWarningState,
                        earlyFullThrottlePeakC = earlyPeakC,
                    )
                    gpuEarlyWarningState = earlyGpu.state
                    val cliffTemp = ComputeThermalControl.cliffControlTempC(gpuStats, top3)
                    val cliffTempForThrottle = ComputeThermalControl.emaCliffControlTempC(
                        cliffTemp,
                        gpuThermalThrottleState.filteredCliffTempC,
                    )
                    val gpuHybrid = if (config.autoTuningByGpuTemp) {
                        ComputeHybridCliffGate.contextForGpu(gpuHybridGateState, gpuMhzSample, sessionElapsedMs)
                    } else {
                        null
                    }
                    gpuHybrid?.let {
                        laneGpuHybridAllowFull = it.allowsFullCliffThrottle
                        laneGpuHybridDeferHunt = it.deferHuntBandRamp
                    }
                    val cliffSleep = if (DeviceTelemetryReader.hasGpuThermalControl()) {
                        val throttlePrevious = gpuThermalThrottleState.copy(
                            filteredCliffTempC = cliffTempForThrottle,
                        )
                        val step = stepGpuThermalAutoTune(
                            config = config,
                            cliffTempForThrottle = cliffTempForThrottle,
                            throttlePrevious = throttlePrevious,
                            gpuHybrid = gpuHybrid,
                            domainHs = if (status.gpuAvailable) status.gpuHashrateHs else 0.0,
                            earlySleepMs = earlyGpu.sleepMs,
                            capEngineSleepAtChunk = unifiedV2Apply,
                        )
                        gpuThermalThrottleState = step.state.copy(filteredCliffTempC = cliffTempForThrottle)
                        gpuAutoTuneEngineMs = step.sleepForEngineMs
                        step.sleepForEngineMs
                    } else {
                        0L
                    }
                    laneGpuCliffSleep = cliffSleep
                    val gpuEarlyEffective = ComputeEarlyWarning.effectiveEarlySleepMs(
                        step = earlyGpu,
                        cliffSleepMs = cliffSleep,
                        cliffTempC = cliffTemp,
                        userMaxC = config.maxGpuTempC,
                        autoTuningEnabled = config.autoTuningByGpuTemp,
                    )
                    val gpuHealthy = ComputeEarlyWarning.isGpuHealthyForEarlyDecoupling(
                        gpuCliffControlTempC = cliffTemp,
                        maxGpuTempC = config.maxGpuTempC,
                        earlyGpu = earlyGpu.copy(sleepMs = gpuEarlyEffective),
                        gpuCurHz = telemetrySnap.gpuCurHz,
                        gpuMaxHz = telemetrySnap.gpuMaxHz,
                    )
                    laneGpuEarlyCoupleSkip = gpuHealthy
                    laneGpuHealthyForPackage = gpuHealthy
                    gpuEarlySleepMs = ComputeEarlyWarning.gpuEarlySleepMs(
                        cpuEarlySleepMs = cpuEarlySleepMs,
                        gpuEarlySleepMs = gpuEarlyEffective,
                        gpuHealthy = gpuHealthy,
                    )
                    laneGpuEarlySleep = gpuEarlySleepMs
                    if (unifiedV2Apply) {
                        val cap = config.throttleChunkCapMs()
                        v2GpuExtraTempMs = maxOf(gpuAutoTuneEngineMs.coerceAtMost(cap), gpuEarlySleepMs)
                    }
                    gpuThermalSleep = maxOf(cliffSleep, gpuEarlySleepMs)
                    gpuEarlyFullCliff = gpuThermalSleep >= THROTTLE_SLEEP_MS
                    if (DeviceTelemetryReader.hasGpuThermalControl()) {
                        ThermalEarlyDiagnostics.maybeLog(
                            ThermalEarlyDiagnostics.snapshotFromStep(
                                domain = "GPU",
                                step = earlyGpu,
                                effectiveSleepMs = gpuEarlySleepMs,
                                cliffTempC = cliffTemp,
                                top3MeanC = top3,
                                cliffSleepMs = cliffSleep,
                            ),
                            thermalEarlyLogState,
                        )
                    }
                    val cool = ComputeThermalCooldown.step(
                        stats = gpuStats,
                        top3MeanC = top3,
                        userMaxC = config.maxGpuTempC,
                        domainThrottleSleepMs = cliffSleep,
                        earlySleepMs = gpuEarlySleepMs,
                        atFullCliff = gpuEarlyFullCliff,
                        nowMs = nowMs,
                        previous = gpuCooldownState,
                    )
                    gpuCooldownState = cool.state
                    if (cool.shouldGiveUp) {
                        val temp = cliffTemp.toFloat()
                        handler.post {
                            shutdownSessionDueToOverheat(HeatStopCause.GPU_COOLDOWN, temp)
                        }
                        return
                    }
                }
            }
            val throttleTickMs = System.currentTimeMillis()
            val cpuLaneSleepMs: Long
            val gpuLaneSleepMs: Long
            val pkgBiasMs: Long
            if (unifiedV2Apply) {
                val v2 = stepThermalV2Coordinator(
                    config = config,
                    batteryTempC = tempC,
                    batteryKnown = tempTenthsC != 0,
                    status = status,
                    telemetrySnap = telemetrySnap,
                    cpuStats = cpuStats,
                    gpuStats = gpuStats,
                    cpuExtraTempMs = v2CpuExtraTempMs,
                    gpuExtraTempMs = v2GpuExtraTempMs,
                    nowMs = throttleTickMs,
                )
                cpuLaneSleepMs = v2.uCpuMs
                gpuLaneSleepMs = v2.uGpuMs
                pkgBiasMs = 0L
                val throttleSleepMs = maxOf(cpuLaneSleepMs, gpuLaneSleepMs)
                throttleLaneSnapshot = ThrottleLaneSnapshot(
                    appliedSleepMs = throttleSleepMs,
                    cpuAppliedSleepMs = cpuLaneSleepMs,
                    gpuAppliedSleepMs = gpuLaneSleepMs,
                    batterySleepMs = v2.laneTargets.batt,
                    cpuCliffSleepMs = v2.laneTargets.cpuClk,
                    cpuEarlySleepMs = v2.laneTargets.cpuTemp,
                    gpuCliffSleepMs = v2.laneTargets.gpuClk,
                    gpuEarlySleepMs = v2.laneTargets.gpuTemp,
                    unifiedV2 = true,
                    v2DomCpu = v2.domCpu.name.lowercase(),
                    v2DomGpu = v2.domGpu.name.lowercase(),
                    cpuHybridAllowFull = laneCpuHybridAllowFull,
                    cpuHybridDeferHunt = laneCpuHybridDeferHunt,
                    gpuHybridAllowFull = laneGpuHybridAllowFull,
                    gpuHybridDeferHunt = laneGpuHybridDeferHunt,
                    gpuEarlyCoupleSkip = laneGpuEarlyCoupleSkip,
                )
                logThermalV2Telemetry(
                    config = config,
                    result = v2,
                    batteryTempC = tempC,
                    batteryKnown = tempTenthsC != 0,
                    status = status,
                    telemetrySnap = telemetrySnap,
                    cpuStats = cpuStats,
                    gpuStats = gpuStats,
                    cpuApplyMs = cpuLaneSleepMs,
                    gpuApplyMs = gpuLaneSleepMs,
                    nowMs = throttleTickMs,
                )
            } else {
                    val cpuSample = readCpuJiffies()
                    cpuSample?.let { (processJiffies, systemJiffies) ->
                        val nowMs = System.currentTimeMillis()
                        synchronized(cpuUtilizationSamples) {
                            cpuUtilizationSamples.add(Triple(nowMs, processJiffies, systemJiffies))
                            val cutoffMs = nowMs - CPU_UTILIZATION_ROLLING_WINDOW_SEC * 1000L
                            while (cpuUtilizationSamples.isNotEmpty() && cpuUtilizationSamples.first().first < cutoffMs) {
                                cpuUtilizationSamples.removeAt(0)
                            }
                            if (cpuUtilizationSamples.size >= 2) {
                                val oldest = cpuUtilizationSamples.first()
                                val latest = cpuUtilizationSamples.last()
                                val systemDelta = latest.third - oldest.third
                                if (systemDelta > 0L) {
                                    val processDelta = latest.second - oldest.second
                                    val pct = 100f * processDelta / systemDelta
                                    AppLog.d(LOG_TAG) { "CPU util: pct=${"%.1f".format(pct)}% samples=${cpuUtilizationSamples.size}" }
                                    val target = config.cpuUsageTargetPercent
                                    if (target != null) {
                                        val targetLo = target * 0.8f
                                        val targetHi = target.toFloat()
                                        lastCpuThrottleActive = when {
                                            pct > targetHi -> {
                                                cpuThrottleSleepMs = (cpuThrottleSleepMs + AUTO_TUNING_STEP_UP_MS)
                                                    .coerceIn(0L, AUTO_TUNING_SLEEP_MAX)
                                                true
                                            }
                                            pct <= targetLo -> {
                                                cpuThrottleSleepMs = (cpuThrottleSleepMs - AUTO_TUNING_STEP_DOWN_MS).coerceAtLeast(0L)
                                                false
                                            }
                                            else -> lastCpuThrottleActive
                                        }
                                    } else {
                                        lastCpuThrottleActive = false
                                    }
                                } else {
                                    AppLog.d(LOG_TAG) { "CPU util: systemDelta=$systemDelta <= 0, skip" }
                                }
                            } else {
                                AppLog.d(LOG_TAG) { "CPU util: samples=${cpuUtilizationSamples.size} (need 2)" }
                            }
                        }
                    }
                    if (config.cpuUsageTargetPercent == null) {
                        lastCpuThrottleActive = false
                    }
                val batterySleep = if (config.autoTuningByBatteryTemp) {
                    val targetLo = config.maxBatteryTempC * AUTO_TUNING_TARGET_LO_RATIO
                    val targetHi = config.maxBatteryTempC * AUTO_TUNING_TARGET_HI_RATIO
                    if (tempTenthsC != 0) {
                        when {
                            tempC >= config.maxBatteryTempC -> {
                                autoTuningThrottleSleepMs = THROTTLE_SLEEP_MS
                                autoTuningDirection = AUTO_TUNING_DIRECTION_NONE
                                lastBatteryThrottleActive = true
                            }
                            tempC < targetLo -> {
                                autoTuningThrottleSleepMs = (autoTuningThrottleSleepMs - AUTO_TUNING_STEP_DOWN_MS).coerceAtLeast(0L)
                                autoTuningDirection = AUTO_TUNING_DIRECTION_DECREASING
                                lastBatteryThrottleActive = false
                            }
                            tempC in targetLo..targetHi -> {
                                autoTuningDirection = AUTO_TUNING_DIRECTION_NONE
                                lastBatteryThrottleActive = false
                            }
                            else -> {
                                autoTuningThrottleSleepMs = (autoTuningThrottleSleepMs + AUTO_TUNING_STEP_UP_MS)
                                    .coerceIn(0L, AUTO_TUNING_SLEEP_MAX)
                                autoTuningDirection = AUTO_TUNING_DIRECTION_INCREASING
                                lastBatteryThrottleActive = true
                            }
                        }
                    }
                    if (tempTenthsC != 0 && tempC >= config.maxBatteryTempC) THROTTLE_SLEEP_MS else autoTuningThrottleSleepMs
                } else {
                    lastBatteryThrottleActive = when {
                        tempTenthsC == 0 -> lastBatteryThrottleActive
                        tempC >= config.maxBatteryTempC -> true
                        tempC <= config.maxBatteryTempC * 0.9 -> false
                        else -> lastBatteryThrottleActive
                    }
                    if (lastBatteryThrottleActive) THROTTLE_SLEEP_MS else 0L
                }
                val hashrateSleep = if (lastHashrateThrottleActive) THROTTLE_SLEEP_MS else 0L
                val cpuSleep = if (lastCpuThrottleActive) cpuThrottleSleepMs else 0L
                laneBatterySleep = batterySleep
                laneHashrateSleep = hashrateSleep
                laneCpuUtilSleep = cpuSleep
                val cpuThermalContribMs = maxOf(cpuThermalSleep, cpuSleep)
                val packageStep = ComputePackageThermalPolicy.step(
                    gpuEnabled = config.gpuEnabled,
                    cpuMiningActive = config.maxWorkerThreads > 0,
                    gpuHealthy = laneGpuHealthyForPackage,
                    gpuCurHz = telemetrySnap.gpuCurHz,
                    gpuMaxHz = telemetrySnap.gpuMaxHz,
                    cpuThermalContribMs = cpuThermalContribMs,
                    previous = packageThermalPolicyState,
                )
                packageThermalPolicyState = packageStep.state
                laneCpuPackageSleep = packageStep.sleepForEngineMs
                var cpuLegacy = maxOf(
                    batterySleep,
                    cpuThermalSleep,
                    hashrateSleep,
                    cpuSleep,
                    laneCpuPackageSleep,
                )
                var gpuLegacy = maxOf(batterySleep, gpuThermalSleep, hashrateSleep)
                pkgBiasMs = if (
                    config.precisionPackageBiasEnabled &&
                    config.gpuEnabled &&
                    config.maxWorkerThreads > 0 &&
                    packageThermalPolicyState.stressActive &&
                    laneCpuPackageSleep > 0L
                ) {
                    laneCpuPackageSleep.coerceAtMost(MiningConfig.PRECISION_PKG_BIAS_CAP_MS)
                } else {
                    0L
                }
                if (pkgBiasMs > 0L) {
                    cpuLegacy = maxOf(cpuLegacy, pkgBiasMs)
                    gpuLegacy = maxOf(gpuLegacy, pkgBiasMs)
                }
                cpuLaneSleepMs = cpuLegacy
                gpuLaneSleepMs = gpuLegacy
                val throttleSleepMs = maxOf(cpuLaneSleepMs, gpuLaneSleepMs)
                throttleLaneSnapshot = ThrottleLaneSnapshot(
                    appliedSleepMs = throttleSleepMs,
                    cpuAppliedSleepMs = cpuLaneSleepMs,
                    gpuAppliedSleepMs = gpuLaneSleepMs,
                    batterySleepMs = laneBatterySleep,
                    cpuCliffSleepMs = laneCpuCliffSleep,
                    cpuEarlySleepMs = laneCpuEarlySleep,
                    gpuCliffSleepMs = laneGpuCliffSleep,
                    gpuEarlySleepMs = laneGpuEarlySleep,
                    hashrateSleepMs = laneHashrateSleep,
                    cpuUtilSleepMs = laneCpuUtilSleep,
                    cpuPackageSleepMs = laneCpuPackageSleep,
                    cpuHybridAllowFull = laneCpuHybridAllowFull,
                    cpuHybridDeferHunt = laneCpuHybridDeferHunt,
                    gpuHybridAllowFull = laneGpuHybridAllowFull,
                    gpuHybridDeferHunt = laneGpuHybridDeferHunt,
                    gpuEarlyCoupleSkip = laneGpuEarlyCoupleSkip,
                )
                maybeLogThermalV2ShadowOnly(
                    config = config,
                    batteryTempC = tempC,
                    batteryKnown = tempTenthsC != 0,
                    status = status,
                    telemetrySnap = telemetrySnap,
                    cpuStats = cpuStats,
                    gpuStats = gpuStats,
                    lanes = throttleLaneSnapshot,
                    nowMs = throttleTickMs,
                    cpuExtraTempMs = 0L,
                    gpuExtraTempMs = 0L,
                )
            }
            maybeLogThrottleUi(throttleLaneSnapshot, getAutoTuneUiState())
            maybeLogPrecisionThermal(config, pkgBiasMs)
            maybeCheckpointPrecisionLearned(config)
            publishThrottleState(config, cpuLaneSleepMs, gpuLaneSleepMs)
            try {
                Thread.sleep(1000L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private val saveStatsRunnable: Runnable = object : Runnable {
        override fun run() {
            val self = this
            sampleExecutor.execute {
                statsRepository.save(engine.getStatus())
                if (engine.isRunning()) {
                    val start = miningStartTimeMillis
                    if (start != null) {
                        statsRepository.saveLastRunDuration(currentHashedElapsedMs())
                        statsRepository.saveSessionAccumulatedHashedMs(currentHashedElapsedMs())
                    }
                }
                handler.post {
                    if (engine.isRunning()) handler.postDelayed(self, STATS_SAVE_INTERVAL_MS)
                }
            }
        }
    }

    inner class LocalBinder : android.os.Binder() {
        fun getService(): MiningForegroundService = this@MiningForegroundService
    }

    fun getStatus(): MiningStatus = engine.getStatus()

    fun getCurrentStratumNbitsHex(): String? = engine.getCurrentStratumNbitsHex()

    fun getLastStratumJsonIn(): String? = engine.getLastStratumJsonIn()

    fun getLastStratumJsonOut(): String? = engine.getLastStratumJsonOut()

    fun getLastStratumJsonOutSubmitSource(): StratumOutboundSubmitSource? =
        engine.getLastStratumJsonOutSubmitSource()

    /**
     * Accepted / rejected / identified counts for the current mining session only (since last successful start).
     * Zeros when not in a timed session and mining is not requested (resume-in-progress still shows counts).
     */
    fun getSessionShareDisplayedCounts(): Triple<Long, Long, Long> {
        if (!isSessionActiveForDisplay()) return Triple(0L, 0L, 0L)
        val s = engine.getStatus()
        return Triple(
            (s.acceptedShares - sessionBaselineAcceptedShares).coerceAtLeast(0L),
            (s.rejectedShares - sessionBaselineRejectedShares).coerceAtLeast(0L),
            (s.identifiedShares - sessionBaselineIdentifiedShares).coerceAtLeast(0L),
        )
    }

    /** CPU/GPU identified share counts for the current session only. */
    fun getSessionIdentifiedShareSourceCounts(): Pair<Long, Long> {
        if (!isSessionActiveForDisplay()) return 0L to 0L
        val bySource = engine.getIdentifiedSharesBySource()
        return Pair(
            (bySource.first - sessionBaselineIdentifiedSharesCpu).coerceAtLeast(0L),
            (bySource.second - sessionBaselineIdentifiedSharesGpu).coerceAtLeast(0L),
        )
    }

    private fun recordShareSessionBaselines() {
        statsRepository.saveLastStoppedSessionShareDisplay(0L, 0L, 0L)
        statsRepository.saveLastStoppedSessionBestBlockDisplay(0.0, 0L)
        statsRepository.clearLastStoppedSessionStartWallMs()
        engine.resetSessionScopeDisplay()
        val s = engine.getStatus()
        val bySource = engine.getIdentifiedSharesBySource()
        sessionBaselineAcceptedShares = s.acceptedShares
        sessionBaselineRejectedShares = s.rejectedShares
        sessionBaselineIdentifiedShares = s.identifiedShares
        sessionBaselineIdentifiedSharesCpu = bySource.first
        sessionBaselineIdentifiedSharesGpu = bySource.second
        sessionBaselineBlockTemplates = s.blockTemplates
        persistShareSessionBaselines()
    }

    private fun persistShareSessionBaselines() {
        statsRepository.saveShareSessionBaselines(
            MiningStatsRepository.ShareSessionBaselines(
                accepted = sessionBaselineAcceptedShares,
                rejected = sessionBaselineRejectedShares,
                identified = sessionBaselineIdentifiedShares,
                identifiedCpu = sessionBaselineIdentifiedSharesCpu,
                identifiedGpu = sessionBaselineIdentifiedSharesGpu,
                blockTemplates = sessionBaselineBlockTemplates,
            ),
        )
    }

    private fun restoreShareSessionBaselines() {
        val b = statsRepository.getShareSessionBaselines()
        sessionBaselineAcceptedShares = b.accepted
        sessionBaselineRejectedShares = b.rejected
        sessionBaselineIdentifiedShares = b.identified
        sessionBaselineIdentifiedSharesCpu = b.identifiedCpu
        sessionBaselineIdentifiedSharesGpu = b.identifiedGpu
        sessionBaselineBlockTemplates = b.blockTemplates
    }

    /** Panel #1: max share difficulty this session while mining; last-stopped snapshot when idle. */
    fun getSessionBestDifficultyForDisplay(): Double =
        if (isSessionActiveForDisplay()) engine.getSessionBestShareDifficulty()
        else statsRepository.getLastStoppedSessionBestBlockDisplay().first

    /** Panel #1: block templates this session (delta) while mining; last-stopped snapshot when idle. */
    fun getSessionBlockTemplateDisplayedCount(): Long =
        if (isSessionActiveForDisplay()) {
            val s = engine.getStatus()
            (s.blockTemplates - sessionBaselineBlockTemplates).coerceAtLeast(0L)
        } else {
            statsRepository.getLastStoppedSessionBestBlockDisplay().second
        }

    /** Reset persistent UI counters (accepted/rejected/identified shares, block templates, best difficulty, nonces). */
    fun resetAllCounters() {
        engine.resetAllCounters()
        statsRepository.saveZeros()
        if (isSessionActiveForDisplay()) {
            recordShareSessionBaselines()
        }
    }

    fun getHashrateHistoryCpu(): List<Double> = synchronized(hashrateHistoryLock) { hashrateHistoryCpu.toList() }
    fun getHashrateHistoryGpu(): List<Double> = synchronized(hashrateHistoryLock) { hashrateHistoryGpu.toList() }
    fun getHashrateHistoryElapsedSec(): List<Float> = synchronized(hashrateHistoryLock) { hashrateHistoryElapsedSec.toList() }
    fun getBatteryTempHistoryCelsius(): List<Float> = synchronized(hashrateHistoryLock) { batteryTempHistoryCelsius.toList() }

    fun getTelemetryHistoryCpussAvgC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryCpussAvgC.toList() }
    fun getTelemetryHistoryCpuAvgC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryCpuAvgC.toList() }
    fun getTelemetryHistoryGpussAvgC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryGpussAvgC.toList() }
    fun getTelemetryHistoryGpuAvgC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryGpuAvgC.toList() }
    fun getTelemetryHistorySkinC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistorySkinC.toList() }
    fun getTelemetryHistoryBatteryAvgC(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryBatteryAvgC.toList() }
    fun getTelemetryHistoryCpuClkMhz(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryCpuClkMhz.toList() }
    fun getTelemetryHistoryGpuClkMhz(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryGpuClkMhz.toList() }
    fun getTelemetryHistoryAvgWorkMs(): List<Float> = synchronized(hashrateHistoryLock) { telemetryHistoryAvgWorkMs.toList() }

    fun isBatteryThrottleActive(): Boolean = lastBatteryThrottleActive
    fun isHashrateThrottleActive(): Boolean = lastHashrateThrottleActive
    fun getThermalUiState(): ThermalUiState? = DeviceTelemetryReader.getCachedUiState()

    fun getMiningStartTimeMillis(): Long? = miningStartTimeMillis

    fun isStartInProgress(): Boolean = startInProgress.get()

    fun isMiningRequested(): Boolean = statsRepository.isMiningRequested()

    fun isSessionActiveForDisplay(): Boolean =
        miningStartTimeMillis != null || statsRepository.isMiningRequested()

    private fun maybeRefreshThermalUiState(tempTenthsC: Int) {
        val now = System.currentTimeMillis()
        if (now - lastThermalReadMs < THERMAL_READ_INTERVAL_MS) return
        lastThermalReadMs = now
        val batteryApiTempC = if (tempTenthsC != 0) tempTenthsC / 10.0 else null
        val state = DeviceTelemetryReader.buildUiState(batteryApiTempC)
        if (state.readings.isNotEmpty()) {
            statsRepository.saveThermalChartState(state)
        }
    }


    /** Current auto-tuning throttle sleep (ms). Only meaningful when auto-tuning is enabled in config. */
    fun getAutoTuningThrottleSleepMs(): Long = getAutoTuneUiState().displaySleepMs

    /** 0 = NONE, 1 = DECREASING, 2 = INCREASING. For dashboard color. */
    fun getAutoTuningDirection(): Int = getAutoTuneUiState().directionForDisplay

    fun getPrecisionThermalUiSnapshot(): PrecisionThermalUiSnapshot {
        val c = configRepository.getConfig()
        return PrecisionThermalUiSnapshot(
            cpuEnabled = c.autoTuningByCpuTemp && c.precisionTuningByCpuTemp,
            gpuEnabled = c.autoTuningByGpuTemp && c.precisionTuningByGpuTemp,
            cpu = if (c.autoTuningByCpuTemp && c.precisionTuningByCpuTemp) {
                lastCpuPrecisionTelemetry
            } else {
                null
            },
            gpu = if (c.autoTuningByGpuTemp && c.precisionTuningByGpuTemp) {
                lastGpuPrecisionTelemetry
            } else {
                null
            },
        )
    }

    fun getThrottleLaneUiSnapshot(): ThrottleLaneUiSnapshot {
        val lanes = throttleLaneSnapshot
        return ThrottleLaneUiSnapshot(
            appliedSleepMs = lanes.appliedSleepMs,
            cpuAppliedSleepMs = lanes.cpuAppliedSleepMs,
            gpuAppliedSleepMs = lanes.gpuAppliedSleepMs,
            batterySleepMs = lanes.batterySleepMs,
            cpuCliffSleepMs = lanes.cpuCliffSleepMs,
            cpuEarlySleepMs = lanes.cpuEarlySleepMs,
            gpuCliffSleepMs = lanes.gpuCliffSleepMs,
            gpuEarlySleepMs = lanes.gpuEarlySleepMs,
            hashrateSleepMs = lanes.hashrateSleepMs,
            cpuUtilSleepMs = lanes.cpuUtilSleepMs,
            cpuPackageSleepMs = lanes.cpuPackageSleepMs,
            cpuHybridAllowFull = lanes.cpuHybridAllowFull,
            cpuHybridDeferHunt = lanes.cpuHybridDeferHunt,
            gpuHybridAllowFull = lanes.gpuHybridAllowFull,
            gpuHybridDeferHunt = lanes.gpuHybridDeferHunt,
            gpuEarlyCoupleSkip = lanes.gpuEarlyCoupleSkip,
        )
    }

    fun getAutoTuneUiState(): AutoTuneUiState {
        val c = configRepository.getConfig()
        if (!c.autoTuningByBatteryTemp && !c.autoTuningByCpuTemp && !c.autoTuningByGpuTemp) {
            return AutoTuneUiState.HIDDEN
        }
        val lanes = throttleLaneSnapshot
        val displayMs = lanes.appliedSleepMs
        val configured = linkedSetOf<AutoTuneUiState.AutoTuneSource>()
        var hasIncreasing = false
        var hasDecreasing = false

        if (c.autoTuningByBatteryTemp) {
            configured.add(AutoTuneUiState.AutoTuneSource.BATTERY)
            when (autoTuningDirection) {
                AUTO_TUNING_DIRECTION_INCREASING -> hasIncreasing = true
                AUTO_TUNING_DIRECTION_DECREASING -> hasDecreasing = true
            }
        }
        if (c.autoTuningByCpuTemp) {
            configured.add(AutoTuneUiState.AutoTuneSource.CPU)
            when (cpuThermalThrottleState.direction) {
                AUTO_TUNING_DIRECTION_INCREASING -> hasIncreasing = true
                AUTO_TUNING_DIRECTION_DECREASING -> hasDecreasing = true
            }
        }
        if (c.autoTuningByGpuTemp) {
            configured.add(AutoTuneUiState.AutoTuneSource.GPU)
            when (gpuThermalThrottleState.direction) {
                AUTO_TUNING_DIRECTION_INCREASING -> hasIncreasing = true
                AUTO_TUNING_DIRECTION_DECREASING -> hasDecreasing = true
            }
        }
        val activeTags = buildActiveThrottleTags(lanes)
        val direction = when {
            hasIncreasing -> AUTO_TUNING_DIRECTION_INCREASING
            hasDecreasing -> AUTO_TUNING_DIRECTION_DECREASING
            else -> AUTO_TUNING_DIRECTION_NONE
        }
        return AutoTuneUiState(displayMs, configured, activeTags, direction)
    }

    private fun buildActiveThrottleTags(lanes: ThrottleLaneSnapshot): List<AutoTuneUiState.ActiveTag> {
        data class Lane(val tag: AutoTuneUiState.ActiveTag, val sleepMs: Long)
        if (lanes.unifiedV2) {
            val tags = mutableListOf(AutoTuneUiState.ActiveTag.V2)
            val candidates = listOf(
                Lane(AutoTuneUiState.ActiveTag.BATTERY, lanes.batterySleepMs),
                Lane(AutoTuneUiState.ActiveTag.CPU_CLIFF, lanes.cpuCliffSleepMs),
                Lane(AutoTuneUiState.ActiveTag.CPU_EARLY, lanes.cpuEarlySleepMs),
                Lane(AutoTuneUiState.ActiveTag.GPU_CLIFF, lanes.gpuCliffSleepMs),
                Lane(AutoTuneUiState.ActiveTag.GPU_EARLY, lanes.gpuEarlySleepMs),
            )
            tags.addAll(
                candidates
                    .filter { it.sleepMs > 0L }
                    .sortedByDescending { it.sleepMs }
                    .map { it.tag },
            )
            return tags
        }
        val candidates = listOf(
            Lane(AutoTuneUiState.ActiveTag.BATTERY, lanes.batterySleepMs),
            Lane(AutoTuneUiState.ActiveTag.CPU_CLIFF, lanes.cpuCliffSleepMs),
            Lane(AutoTuneUiState.ActiveTag.CPU_EARLY, lanes.cpuEarlySleepMs),
            Lane(AutoTuneUiState.ActiveTag.GPU_CLIFF, lanes.gpuCliffSleepMs),
            Lane(AutoTuneUiState.ActiveTag.GPU_EARLY, lanes.gpuEarlySleepMs),
            Lane(AutoTuneUiState.ActiveTag.HASH, lanes.hashrateSleepMs),
            Lane(AutoTuneUiState.ActiveTag.CPU_PCT, lanes.cpuUtilSleepMs),
            Lane(AutoTuneUiState.ActiveTag.CPU_PKG, lanes.cpuPackageSleepMs),
        )
        return candidates
            .filter { it.sleepMs > 0L }
            .sortedByDescending { it.sleepMs }
            .map { it.tag }
    }

    private fun activeTagLogLabel(tag: AutoTuneUiState.ActiveTag): String = when (tag) {
        AutoTuneUiState.ActiveTag.BATTERY -> getString(R.string.auto_tune_tag_battery)
        AutoTuneUiState.ActiveTag.CPU_CLIFF -> getString(R.string.auto_tune_tag_cpu_cliff)
        AutoTuneUiState.ActiveTag.CPU_EARLY -> getString(R.string.auto_tune_tag_cpu_early)
        AutoTuneUiState.ActiveTag.GPU_CLIFF -> getString(R.string.auto_tune_tag_gpu_cliff)
        AutoTuneUiState.ActiveTag.GPU_EARLY -> getString(R.string.auto_tune_tag_gpu_early)
        AutoTuneUiState.ActiveTag.HASH -> getString(R.string.auto_tune_tag_hash)
        AutoTuneUiState.ActiveTag.CPU_PCT -> getString(R.string.auto_tune_tag_cpu_pct)
        AutoTuneUiState.ActiveTag.CPU_PKG -> getString(R.string.auto_tune_tag_cpu_pkg)
        AutoTuneUiState.ActiveTag.V2 -> getString(R.string.auto_tune_tag_v2)
    }

    /**
     * Logs overlay sub-text tags and per-lane sleep ms for adb correlation with hash rate.
     * Emits on tag/applied change, or every 10s while [ThrottleLaneSnapshot.appliedSleepMs] > 0.
     */
    private fun maybeLogThrottleUi(lanes: ThrottleLaneSnapshot, ui: AutoTuneUiState) {
        if (ui.configuredSources.isEmpty()) return
        val tagsStr = ui.activeTags.joinToString(" · ") { activeTagLogLabel(it) }
        val dirStr = when (ui.directionForDisplay) {
            AUTO_TUNING_DIRECTION_DECREASING -> "DEC"
            AUTO_TUNING_DIRECTION_INCREASING -> "INC"
            else -> "NONE"
        }
        val hybSig = hybridFlagsLogSignature(lanes)
        val signature = "${lanes.appliedSleepMs}|${lanes.cpuAppliedSleepMs}|${lanes.gpuAppliedSleepMs}|$tagsStr|$hybSig"
        val now = System.currentTimeMillis()
        val changed = signature != lastThrottleUiLogSignature
        val heartbeat = lanes.appliedSleepMs > 0L && now - lastThrottleUiHeartbeatMs >= 10_000L
        if (!changed && !heartbeat) return
        if (changed) lastThrottleUiLogSignature = signature
        lastThrottleUiHeartbeatMs = now
        AppLog.d(LOG_TAG) {
            val v2Suffix = if (lanes.unifiedV2) {
                " domCpu=${lanes.v2DomCpu ?: "—"} domGpu=${lanes.v2DomGpu ?: "—"}"
            } else {
                ""
            }
            "ThrottleUI: applied=${lanes.appliedSleepMs} dir=$dirStr tags=${tagsStr.ifEmpty { "—" }} " +
                "batt=${lanes.batterySleepMs} cpuCliff=${lanes.cpuCliffSleepMs} cpuEarly=${lanes.cpuEarlySleepMs} " +
                "gpuCliff=${lanes.gpuCliffSleepMs} gpuEarly=${lanes.gpuEarlySleepMs} hash=${lanes.hashrateSleepMs} " +
                "cpuPct=${lanes.cpuUtilSleepMs} cpuPkg=${lanes.cpuPackageSleepMs} " +
                "cpuApply=${lanes.cpuAppliedSleepMs} gpuApply=${lanes.gpuAppliedSleepMs} $hybSig$v2Suffix"
        }
    }

    private fun hybridFlagsLogSignature(lanes: ThrottleLaneSnapshot): String {
        fun tri(v: Boolean?) = when (v) {
            true -> "true"
            false -> "false"
            null -> "na"
        }
        val couple = when (lanes.gpuEarlyCoupleSkip) {
            true -> "skip"
            false -> "follow"
            null -> "na"
        }
        val pkgActive = lanes.cpuPackageSleepMs > 0L
        return "cpuHybridAllow=${tri(lanes.cpuHybridAllowFull)} cpuHybridDeferHunt=${tri(lanes.cpuHybridDeferHunt)} " +
            "gpuHybridAllow=${tri(lanes.gpuHybridAllowFull)} gpuHybridDeferHunt=${tri(lanes.gpuHybridDeferHunt)} " +
            "gpuCouple=$couple pkgActive=$pkgActive"
    }

    override fun onCreate() {
        super.onCreate()
        configRepository = MiningConfigRepository(applicationContext)
        statsRepository = MiningStatsRepository(applicationContext)
        statsRepository.reconcileMiningTimeCheckpoint()
        pendingSharesRepository = PendingSharesRepository(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (MiningResumePolicy.blocksNormalMiningStart(isProfilingSessionInProgress())) {
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            applicationContext,
                            R.string.performance_profiling_blocks_mining,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                } else {
                    statsRepository.setNormalMiningSession(true)
                    tryStartMining(freshSession = true)
                }
            }
            ACTION_RESUME, ACTION_WATCHDOG -> handleWatchdogOrResume()
            ACTION_STOP -> stopMining()
            ACTION_RESTART -> restartMining()
            ACTION_ALARM_WAKEUP -> handleAlarmWakeup()
            ACTION_THERMAL_CALIBRATION -> startThermalCalibrationSession()
            ACTION_PERFORMANCE_PROFILING_START -> startPerformanceProfilingSession(newRun = true)
            ACTION_PERFORMANCE_PROFILING_RESUME -> startPerformanceProfilingSession(newRun = false)
            ACTION_PERFORMANCE_PROFILING_USER_STOP -> userStopPerformanceProfiling()
            ACTION_PERFORMANCE_PROFILING_DISCARD -> discardPerformanceProfiling(intent?.getStringExtra(EXTRA_PROFILING_BUNDLE_ID))
            else -> {
                // Sticky restart (null intent) or bind-created start: resume if still wanted.
                clearStaleMiningRequestedForPausedProfiling()
                restoreProfilingSessionAfterProcessRestartIfNeeded()
                if (attemptProcessDeathResume()) {
                    startForeground(NOTIFICATION_ID, createMinimalNotification())
                    tryStartMining(freshSession = false)
                }
            }
        }
        return if (shouldKeepMiningServiceAlive()) START_STICKY else START_NOT_STICKY
    }

    private fun shouldKeepMiningServiceAlive(): Boolean =
        performanceProfilingActive ||
            statsRepository.isMiningRequested() ||
            engine.isRunning()

    /**
     * After process death, in-memory orchestrator is gone but disk may still be mid-trial with
     * [mining requested][MiningStatsRepository.isMiningRequested] true.
     */
    private fun restoreProfilingSessionAfterProcessRestartIfNeeded() {
        if (performanceProfilingActive) return
        if (!statsRepository.isMiningRequested()) return
        val store = PerformanceProfilingFileStore(applicationContext)
        val disk = store.loadActiveState() ?: return
        if (disk.status !in PerformanceProfilingFileStore.PROFILING_IN_PROGRESS_STATUSES) return
        val orchestrator = PerformanceProfilingOrchestrator(applicationContext)
        val restored = orchestrator.resumeRun(disk.bundleId) ?: return
        statsRepository.setNormalMiningSession(false)
        performanceProfilingActive = true
        performanceProfilingOrchestrator = orchestrator
        acquireProfilingSessionWakeLock()
        syncProfilingKeepScreen()
        PerformanceProfilingLog.service(
            "session_restore",
            "bundle=${restored.bundleId} status=${restored.status}",
        )
        handler.post {
            if (!throttleThreadRunning.get()) {
                attachProfilingOrchestratorWithoutEngine(freshSession = false)
            }
            scheduleWatchdog()
        }
    }

    private fun handleWatchdogOrResume() {
        startForeground(NOTIFICATION_ID, createMinimalNotification())
        restoreProfilingSessionAfterProcessRestartIfNeeded()
        if (clearStaleMiningRequestedForPausedProfiling()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (performanceProfilingActive) {
            if (!throttleThreadRunning.get()) {
                attachProfilingOrchestratorWithoutEngine(freshSession = false)
            }
            scheduleWatchdog()
            return
        }
        if (attemptProcessDeathResume()) {
            tryStartMining(freshSession = false)
        } else if (shouldKeepMiningServiceAlive()) {
            scheduleWatchdog()
        } else if (!engine.isRunning()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun hasIncompleteProfilingAwaitingManualResume(): Boolean =
        PerformanceProfilingFileStore(applicationContext).hasIncompleteActiveRun()

    private fun attemptProcessDeathResume(): Boolean =
        MiningResumePolicy.shouldAttemptResume(
            miningRequested = statsRepository.isMiningRequested(),
            engineRunning = engine.isRunning(),
            startInProgress = startInProgress.get(),
            performanceProfilingActiveOnService = performanceProfilingActive,
            hasIncompleteProfilingRun = hasIncompleteProfilingAwaitingManualResume(),
            normalMiningSessionActive = statsRepository.isNormalMiningSession(),
        )

    /** Profiling stopped or app died mid-run: drop persisted mine flag so watchdog does not auto-start. */
    private fun clearStaleMiningRequestedForPausedProfiling(): Boolean {
        if (
            !MiningResumePolicy.shouldClearStaleMiningRequestedForPausedProfiling(
                miningRequested = statsRepository.isMiningRequested(),
                performanceProfilingActiveOnService = performanceProfilingActive,
                hasIncompleteProfilingRunOnDisk = hasIncompleteProfilingAwaitingManualResume(),
                engineRunning = engine.isRunning(),
                normalMiningSessionActive = statsRepository.isNormalMiningSession(),
            )
        ) {
            return false
        }
        AppLog.d(LOG_TAG) {
            "clearStaleMiningRequestedForPausedProfiling: incomplete profiling on disk; clearing mining requested"
        }
        statsRepository.setMiningRequested(false)
        cancelWatchdog()
        return true
    }

    private fun handleAlarmWakeup() {
        startForeground(NOTIFICATION_ID, createMinimalNotification())
        if (clearStaleMiningRequestedForPausedProfiling()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        restoreProfilingSessionAfterProcessRestartIfNeeded()
        if (performanceProfilingActive) {
            if (!throttleThreadRunning.get()) {
                attachProfilingOrchestratorWithoutEngine(freshSession = false)
            }
            scheduleWatchdog()
            return
        }
        if (attemptProcessDeathResume()) {
            tryStartMining(freshSession = false)
            return
        }
        if (!shouldKeepMiningServiceAlive()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (!engine.isRunning()) {
            scheduleWatchdog()
            return
        }
        acquireWakeLock()
        val config = configRepository.getConfig()
        if (!config.useLegacyAlarm &&
            config.alarmWakeIntervalSec in 1..MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX &&
            engine.isRunning()
        ) {
            scheduleAlarm(config.alarmWakeIntervalSec, config.useLegacyAlarm)
        }
        handler.postDelayed({
            releaseWakeLock()
            if (!statsRepository.isMiningRequested() && !engine.isRunning()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }, WAKE_LOCK_HOLD_MS)
    }

    override fun onBind(intent: Intent?): IBinder = LocalBinder()

    override fun onDestroy() {
        maybePersistRuntimeSnapshots(force = true)
        handler.removeCallbacks(sampleRunnable)
        handler.removeCallbacks(saveStatsRunnable)
        sampleExecutor.shutdown()
        stopThrottleThread()
        // If the service is destroyed without [stopMining] (e.g. killed), still record lifetime once while data exists.
        if (engine.isRunning()) {
            freezeHashedClock()
            maybePersistRuntimeSnapshots(force = true)
            finalizeLifetimeStatsForEndedSession()
        }
        // stop() refreshes statusRef from atomics before save — otherwise save() could re-persist stale share counts after resetAllCounters + saveZeros (idle bind path).
        clearExperimentalPerformance()
        engine.stop()
        statsRepository.save(engine.getStatus())
        unregisterConstraintReceiver()
        cancelAlarm()
        if (!statsRepository.isMiningRequested()) {
            cancelWatchdog()
        }
        releaseProfilingSessionWakeLock()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
    }

    private fun tryStartMining(freshSession: Boolean) {
        AppLog.d(LOG_TAG) { "tryStartMining(fresh=$freshSession)" }
        startForeground(NOTIFICATION_ID, createMinimalNotification())
        if (engine.isRunning()) {
            if (statsRepository.isMiningRequested()) scheduleWatchdog()
            return
        }
        if (!startInProgress.compareAndSet(false, true)) return
        if (!freshSession && !statsRepository.isMiningRequested()) {
            restoreProfilingSessionAfterProcessRestartIfNeeded()
            if (performanceProfilingActive) {
                startInProgress.set(false)
                if (!throttleThreadRunning.get()) {
                    attachProfilingOrchestratorWithoutEngine(freshSession = false)
                }
                scheduleWatchdog()
                return
            }
            startInProgress.set(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val config = if (performanceProfilingActive) {
            performanceProfilingOrchestrator?.resolveEngineStartConfig() ?: run {
                startInProgress.set(false)
                clearPerformanceProfilingRuntimeState()
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        applicationContext,
                        R.string.performance_profiling_start_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }
        } else {
            configRepository.getConfig()
        }
        if (!config.isValidForMining() || !config.hasActiveHashingConfig()) {
            startInProgress.set(false)
            if (thermalCalibrationActive) {
                clearThermalCalibrationRuntimeState()
            }
            if (performanceProfilingActive) {
                clearPerformanceProfilingRuntimeState()
            }
            if (freshSession) {
                Handler(Looper.getMainLooper()).post {
                    if (!config.hasActiveHashingConfig()) {
                        Toast.makeText(applicationContext, R.string.mining_start_fail_both_hashers_disabled, Toast.LENGTH_SHORT).show()
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } else {
                scheduleWatchdog()
            }
            return
        }
        val chargingOk = MiningConstraints.isChargingOk(this, config)
        if (MiningResumePolicy.shouldClearRequestedBecauseChargingConstraint(config.mineOnlyWhenCharging, chargingOk)) {
            startInProgress.set(false)
            if (freshSession) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                stopMining()
            }
            return
        }
        if (freshSession && !MiningConstraints.isNetworkOk(this, config)) {
            startInProgress.set(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (freshSession) {
            statsRepository.saveLastRunDuration(0)
        } else {
            statsRepository.incrementResumeAttemptCount()
            restoreShareSessionBaselines()
            restoreChartSnapshotIfPresent()
            sessionAccumulatedHashedMs = statsRepository.getSessionAccumulatedHashedMs()
        }
        val tempTenthsForProfiling = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempCForProfiling = tempTenthsForProfiling / 10.0
        val batteryKnownForProfiling = tempTenthsForProfiling != 0
        if (performanceProfilingActive) {
            val st = performanceProfilingOrchestrator?.activeState()
            if (st != null) {
                val snap = DeviceTelemetryReader.readSnapshot()
                val waitLine = logProfilingCooldownWaits(
                    st,
                    engine.getStatus(),
                    tempCForProfiling,
                    batteryKnownForProfiling,
                    snap,
                    engine.isRunning(),
                    profilingEngineIdleForStableCount(),
                )
                PerformanceProfilingLog.service(
                    "session_throttle_only",
                    "status=${st.status} stable=${st.stableInRangeTicks}/${PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS}" +
                        waitLine?.let { " — $it" }.orEmpty(),
                )
                attachProfilingOrchestratorWithoutEngine(freshSession)
                return
            }
        }
        AppLog.d(LOG_TAG) { "startForeground done, starting engine on background thread" }
        Thread {
            val host = StratumPinCapture.normalizeHost(config.stratumUrl)
            val useTls = StratumPinCapture.indicatesTls(config.stratumUrl, config.stratumPort)
            if (useTls && configRepository.getStratumPin(host) == null) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(applicationContext, R.string.security_reminder_defaulting_to_trust, Toast.LENGTH_SHORT).show()
                }
            }
            publishThrottleState(config, 0L, 0L)
            syncExperimentalPerformance(config)
            engine.start(config)
            performanceProfilingOrchestrator?.clearPendingEngineStart()
            if (!engine.isRunning()) {
                val err = engine.getStatus().lastError ?: "Mining failed"
                AppLog.e(LOG_TAG) { "Mining start failed: $err" }
                Handler(Looper.getMainLooper()).post {
                    startInProgress.set(false)
                    if (thermalCalibrationActive) {
                        clearThermalCalibrationRuntimeState()
                    }
                    if (performanceProfilingActive) {
                        clearPerformanceProfilingRuntimeState()
                    }
                    if (freshSession) {
                        val toastText = when (err) {
                            NativeMiningEngine.SHA256_SELFTEST_LAST_ERROR ->
                                getString(R.string.mining_start_fail_sha_selftest)
                            NativeMiningEngine.GPU_SHA256_SELFTEST_LAST_ERROR ->
                                getString(R.string.mining_start_fail_gpu_sha_selftest)
                            NativeMiningEngine.BOTH_HASHERS_DISABLED_LAST_ERROR ->
                                getString(R.string.mining_start_fail_both_hashers_disabled)
                            NativeMiningEngine.NO_HASHING_BACKEND_LAST_ERROR ->
                                getString(R.string.mining_failed_no_hashing_backend)
                            else -> getString(R.string.mining_failed, err)
                        }
                        Toast.makeText(applicationContext, toastText, Toast.LENGTH_LONG).show()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        scheduleWatchdog()
                    }
                }
                return@Thread
            }
            Handler(Looper.getMainLooper()).post {
                if (freshSession) {
                    statsRepository.clearHeatStopForNewSession()
                    statsRepository.clearResumeStateForNewSession()
                    statsRepository.clearChartSnapshot()
                    statsRepository.clearThermalChartState()
                    statsRepository.clearMiningTimeCheckpoint()
                    sessionAccumulatedHashedMs = 0L
                    lastChartSnapshotSaveMs = 0L
                    lastMiningTimeCheckpointSaveMs = 0L
                    lastThermalReadMs = 0L
                    recordShareSessionBaselines()
                    beginHashingClock(0L)
                    statsRepository.setMiningRequested(true)
                } else {
                    lastThermalReadMs = 0L
                    beginHashingClock(sessionAccumulatedHashedMs)
                }
                val c = configRepository.getConfig()
                resetThermalAutoTuneState(c)
                publishThrottleState(c, 0L, 0L)
                lastBatteryThrottleActive = false
                lastHashrateThrottleActive = false
                if (c.usePartialWakeLock) {
                    when {
                        c.alarmWakeIntervalSec == 0 -> acquireWakeLock()
                        c.alarmWakeIntervalSec in 1..MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX -> scheduleAlarm(c.alarmWakeIntervalSec, c.useLegacyAlarm)
                        else -> { }
                    }
                }
                scheduleWatchdog()
                if (freshSession) {
                    Toast.makeText(applicationContext, getString(R.string.mining_started), Toast.LENGTH_SHORT).show()
                }
                registerConstraintReceiver()
                throttleThreadRunning.set(true)
                lastCpuJiffiesFailureLogMs = 0L
                throttleThread = Thread { runThrottleLoop() }.apply { isDaemon = true; start() }
                handler.post(sampleRunnable)
                handler.postDelayed(saveStatsRunnable, STATS_SAVE_INTERVAL_MS)
                startInProgress.set(false)
            }
        }.start()
    }

    private fun profilingEnvelopeAllowsEngineStart(
        state: PerformanceProfilingRunState,
        batteryTempC: Double,
        batteryKnown: Boolean,
        snapshot: DeviceTelemetryReader.Snapshot,
        status: MiningStatus,
    ): Boolean {
        val input = PerformanceProfilingEnvelope.tickInput(
            trial = state.currentTrial,
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = snapshot,
            forUpcomingEngineStart = true,
        )
        return PerformanceProfilingEnvelope.inOperatingRange(state.envelope, input) &&
            PerformanceProfilingEnvelope.batteryWithinPreFlight(state.envelope, batteryTempC, batteryKnown)
    }

    /** Foreground + profiling throttle loop only; engine starts when envelope + preflight allow. */
    private fun attachProfilingOrchestratorWithoutEngine(freshSession: Boolean) {
        handler.post {
            if (freshSession) {
                statsRepository.clearHeatStopForNewSession()
                statsRepository.clearResumeStateForNewSession()
                statsRepository.clearChartSnapshot()
                statsRepository.clearThermalChartState()
                statsRepository.clearMiningTimeCheckpoint()
                sessionAccumulatedHashedMs = 0L
                lastChartSnapshotSaveMs = 0L
                lastMiningTimeCheckpointSaveMs = 0L
                lastThermalReadMs = 0L
                recordShareSessionBaselines()
                beginHashingClock(0L)
                statsRepository.setMiningRequested(true)
            } else {
                lastThermalReadMs = 0L
                beginHashingClock(sessionAccumulatedHashedMs)
            }
            scheduleWatchdog()
            registerConstraintReceiver()
            throttleThreadRunning.set(true)
            lastCpuJiffiesFailureLogMs = 0L
            throttleThread = Thread { runThrottleLoop() }.apply { isDaemon = true; start() }
            startInProgress.set(false)
        }
    }

    private fun profilingEngineIdleForStableCount(): Boolean =
        !engine.isRunning() && !profilingEngineRecycleInProgress && !startInProgress.get()

    /**
     * No pool hashing while stabilizing (stable below 60 ticks) or in thermal pause.
     * After stable gate passes, engine may run briefly in PREFLIGHT until orchestrator enters WARMUP.
     */
    private fun ensureProfilingEngineStoppedForIdlePhase(state: PerformanceProfilingRunState) {
        if (profilingEngineRecycleInProgress || startInProgress.get()) return
        if (!engine.isRunning()) return
        when (state.status) {
            PerformanceProfilingRunStatus.THERMAL_PAUSED -> requestProfilingEngineStopForCooling()
            PerformanceProfilingRunStatus.PREFLIGHT -> {
                if (state.stableInRangeTicks < PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS) {
                    requestProfilingEngineStopForCooling()
                }
            }
            else -> { }
        }
    }

    private fun maybeStartProfilingEngineWhenReady(
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
    ) {
        if (!performanceProfilingActive || profilingEngineRecycleInProgress ||
            engine.isRunning() || startInProgress.get()
        ) {
            return
        }
        if (!profilingEngineIdleForStableCount()) return
        val st = performanceProfilingOrchestrator?.activeState() ?: return
        if (st.status == PerformanceProfilingRunStatus.THERMAL_PAUSED ||
            st.status == PerformanceProfilingRunStatus.WAITING_STRATUM
        ) {
            return
        }
        if (!profilingEnvelopeAllowsEngineStart(st, batteryTempC, batteryKnown, telemetrySnap, status)) return
        if (st.status == PerformanceProfilingRunStatus.PREFLIGHT &&
            st.stableInRangeTicks < PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
        ) {
            return
        }
        val trialConfig = performanceProfilingOrchestrator?.resolveEngineStartConfig() ?: return
        PerformanceProfilingLog.service("engine_start", "envelope ok trial=${st.currentTrial?.id}")
        profilingStartEngineTrial(trialConfig)
        lastProfilingEngineConfigKey =
            trialConfig.perfFingerprint() + "@" + (st.currentTrial?.id ?: "")
        profilingMiningPausedForCooling = false
    }

    private fun requestProfilingEngineStopForCooling() {
        handler.post {
            if (startInProgress.get() || profilingEngineRecycleInProgress) return@post
            if (!engine.isRunning()) return@post
            PerformanceProfilingLog.service("engine_stop", "profiling idle / cooldown")
            handler.removeCallbacks(sampleRunnable)
            engine.stop()
            profilingMiningPausedForCooling = true
        }
    }

    private fun sessionElapsedForHybridGate(nowMs: Long): Long {
        val start = hashingSegmentStartMs ?: miningStartTimeMillis ?: return 0L
        return (nowMs - start).coerceAtLeast(0L)
    }

    private fun publishThrottleState(
        config: MiningConfig,
        cpuLaneSleepMs: Long,
        gpuLaneSleepMs: Long,
        stopDueToOverheat: Boolean = false,
    ) {
        val applied = maxOf(cpuLaneSleepMs, gpuLaneSleepMs)
        throttleStateRef.set(
            ThrottleState(
                effectiveIntensityPercent = config.maxIntensityPercent,
                stopDueToOverheat = stopDueToOverheat,
                throttleSleepMs = applied,
                cpuThrottleSleepMs = cpuLaneSleepMs,
                gpuThrottleSleepMs = gpuLaneSleepMs,
                effectiveGpuUtilizationPercent = config.gpuUtilizationPercent,
            ),
        )
    }

    private fun maybeLogComputeThermal(
        domain: String,
        stats: ComputeThermalControl.DomainTempStats,
        emergencyStreak: Int,
        earlySleepMs: Long,
    ) {
        if (emergencyStreak == 0 && earlySleepMs == 0L) return
        val now = System.currentTimeMillis()
        if (now - lastComputeThermalLogMs < 10_000L) return
        lastComputeThermalLogMs = now
        AppLog.d(LOG_TAG) {
            "ComputeThermal $domain avg=${"%.1f".format(stats.avgC)} peak=${"%.1f".format(stats.peakC)} " +
                "emergencyStreak=$emergencyStreak earlySleepMs=$earlySleepMs"
        }
    }

    private fun resetThermalAutoTuneState(c: MiningConfig) {
        val now = System.currentTimeMillis()
        cpuEmergencyStopState = ComputeThermalControl.ComputeEmergencyStopState()
        gpuEmergencyStopState = ComputeThermalControl.ComputeEmergencyStopState()
        cpuEarlyWarningState = ComputeEarlyWarning.resetSession(ComputeEarlyWarning.State(), now)
        gpuEarlyWarningState = ComputeEarlyWarning.State()
        cpuCooldownState = ComputeThermalCooldown.State()
        gpuCooldownState = ComputeThermalCooldown.State()
        lastComputeThermalLogMs = 0L
        lastThrottleUiLogSignature = null
        lastThrottleUiHeartbeatMs = 0L
        if (c.autoTuningByBatteryTemp) {
            autoTuningThrottleSleepMs = AUTO_TUNING_DEFAULT_SLEEP_MS
            autoTuningDirection = AUTO_TUNING_DIRECTION_NONE
        }
        if (c.autoTuningByCpuTemp) {
            cpuThermalThrottleState = ComputeThermalControl.ThermalThrottleState()
            cpuPrecisionState = PrecisionThermalControl.State()
            if (c.precisionTuningByCpuTemp && DeviceTelemetryReader.hasCpuThermalControl()) {
                seedPrecisionWarmStart(
                    domain = ComputeThermalControl.Domain.CPU,
                    config = c,
                    setFilter = { cpuPrecisionState = it },
                    setThermal = { cpuThermalThrottleState = it },
                )
            }
        } else {
            cpuPrecisionState = PrecisionThermalControl.State()
        }
        if (c.autoTuningByGpuTemp) {
            gpuThermalThrottleState = ComputeThermalControl.ThermalThrottleState()
            gpuPrecisionState = PrecisionThermalControl.State()
            if (c.precisionTuningByGpuTemp && DeviceTelemetryReader.hasGpuThermalControl()) {
                seedPrecisionWarmStart(
                    domain = ComputeThermalControl.Domain.GPU,
                    config = c,
                    setFilter = { gpuPrecisionState = it },
                    setThermal = { gpuThermalThrottleState = it },
                )
            }
        } else {
            gpuPrecisionState = PrecisionThermalControl.State()
        }
        lastCpuPrecisionTelemetry = null
        lastGpuPrecisionTelemetry = null
        precisionStopFlushCpuSettledSec = 0
        precisionStopFlushGpuSettledSec = 0
        lastPrecisionLogSignature = null
        thermalEarlyLogState.lastCpuSignature = null
        thermalEarlyLogState.lastGpuSignature = null
        thermalEarlyLogState.lastCpuHeartbeatMs = 0L
        thermalEarlyLogState.lastGpuHeartbeatMs = 0L
        thermalV2State = ThermalV2Coordinator.State()
        lastThermalV2ShadowSignature = null
        lastThermalV2ShadowHeartbeatMs = 0L
        lastThermalV2ContextMs = 0L
        cpuHybridGateState = ComputeHybridCliffGate.SessionState()
        gpuHybridGateState = ComputeHybridCliffGate.SessionState()
        packageThermalPolicyState = ComputePackageThermalPolicy.State()
        if (c.cpuUsageTargetPercent != null) {
            cpuThrottleSleepMs = 0L
            lastCpuThrottleActive = false
            synchronized(cpuUtilizationSamples) { cpuUtilizationSamples.clear() }
        }
    }

    private fun stopThrottleThread() {
        throttleThreadRunning.set(false)
        throttleThread?.interrupt()
        throttleThread = null
    }

    private fun restartMining() {
        AppLog.d(LOG_TAG) { "restartMining()" }
        if (!engine.isRunning()) return
        handler.removeCallbacks(sampleRunnable)
        handler.removeCallbacks(saveStatsRunnable)
        stopThrottleThread()
        synchronized(hashrateHistoryLock) {
            hashrateHistoryCpu.clear()
            hashrateHistoryGpu.clear()
            hashrateHistoryElapsedSec.clear()
            batteryTempHistoryCelsius.clear()
            clearTelemetryHistoryLocked()
        }
        unregisterConstraintReceiver()
        cancelAlarm()
        releaseWakeLock()
        engine.stop()
        Thread {
            val config = configRepository.getConfig()
            if (!config.isValidForMining() || !MiningConstraints.canStartMining(this@MiningForegroundService, config)) {
                Handler(Looper.getMainLooper()).post { stopMining() }
                return@Thread
            }
            val host = StratumPinCapture.normalizeHost(config.stratumUrl)
            val useTls = StratumPinCapture.indicatesTls(config.stratumUrl, config.stratumPort)
            if (useTls && configRepository.getStratumPin(host) == null) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(applicationContext, R.string.security_reminder_defaulting_to_trust, Toast.LENGTH_SHORT).show()
                }
            }
            publishThrottleState(config, 0L, 0L)
            syncExperimentalPerformance(config)
            engine.start(config)
            if (!engine.isRunning()) {
                Handler(Looper.getMainLooper()).post { stopMining() }
                return@Thread
            }
            Handler(Looper.getMainLooper()).post {
                val now = System.currentTimeMillis()
                hashingSegmentStartMs?.let { seg ->
                    statsRepository.addTotalMiningTimeMs((now - seg).coerceAtLeast(0L))
                }
                statsRepository.clearMiningTimeCheckpoint()
                statsRepository.clearChartSnapshot()
                statsRepository.clearThermalChartState()
                lastChartSnapshotSaveMs = 0L
                lastMiningTimeCheckpointSaveMs = 0L
                lastThermalReadMs = 0L
                recordShareSessionBaselines()
                beginHashingClock(0L)
                val c = configRepository.getConfig()
                resetThermalAutoTuneState(c)
                publishThrottleState(c, 0L, 0L)
                lastBatteryThrottleActive = false
                lastHashrateThrottleActive = false
                if (c.usePartialWakeLock) {
                    when {
                        c.alarmWakeIntervalSec == 0 -> acquireWakeLock()
                        c.alarmWakeIntervalSec in 1..MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX -> scheduleAlarm(c.alarmWakeIntervalSec, c.useLegacyAlarm)
                        else -> { }
                    }
                }
                scheduleWatchdog()
                Toast.makeText(applicationContext, getString(R.string.mining_restarted), Toast.LENGTH_SHORT).show()
                registerConstraintReceiver()
                throttleThreadRunning.set(true)
                lastCpuJiffiesFailureLogMs = 0L
                throttleThread = Thread { runThrottleLoop() }.apply { isDaemon = true; start() }
                handler.post(sampleRunnable)
                handler.postDelayed(saveStatsRunnable, STATS_SAVE_INTERVAL_MS)
            }
        }.start()
    }

    private fun registerConstraintReceiver() {
        if (constraintReceiver != null) return
        constraintReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val config = configRepository.getConfig()
                if (!engine.isRunning()) return
                if (MiningConstraints.canStartMining(this@MiningForegroundService, config)) return
                // Allow offline mining: do not stop when the only failing constraint is network.
                val onlyNetworkGone = config.isValidForMining() &&
                    MiningConstraints.isChargingOk(this@MiningForegroundService, config) &&
                    !MiningConstraints.isNetworkOk(this@MiningForegroundService, config)
                if (!onlyNetworkGone) stopMining()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_POWER_CONNECTED)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Context.RECEIVER_NOT_EXPORTED
        } else {
            @Suppress("InlinedApi") 0
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            registerReceiver(constraintReceiver, filter, flags)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(constraintReceiver, filter)
        }
    }

    private fun unregisterConstraintReceiver() {
        constraintReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) { }
            constraintReceiver = null
        }
    }

    private fun acquireWakeLock() {
        synchronized(wakeLockLock) {
            wakeLockRefCount++
            if (wakeLockRefCount == 1) {
                wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "btcminer:wake").apply { acquire() }
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockLock) {
            if (wakeLockRefCount > 0) {
                wakeLockRefCount--
            }
            if (wakeLockRefCount == 0) {
                try {
                    wakeLock?.let { if (it.isHeld) it.release() }
                } catch (_: Exception) { }
                wakeLock = null
            }
        }
    }

    private fun acquireProfilingSessionWakeLock() {
        if (profilingSessionWakeLockHeld) return
        acquireWakeLock()
        profilingSessionWakeLockHeld = true
        PerformanceProfilingLog.service("wake_lock", "acquire (profiling session)")
    }

    private fun syncProfilingKeepScreen() {
        val want = performanceProfilingActive && configRepository.getConfig().profilingKeepScreenOn
        if (want && !profilingKeepScreenVisible) {
            profilingKeepScreenVisible = true
            val intent = Intent(this, ProfilingKeepScreenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            PerformanceProfilingLog.service("keep_screen", "start")
        } else if (!want) {
            stopProfilingKeepScreenIfShown()
        }
    }

    private fun stopProfilingKeepScreenIfShown() {
        if (!profilingKeepScreenVisible) return
        profilingKeepScreenVisible = false
        val intent = Intent(this, ProfilingKeepScreenActivity::class.java).apply {
            action = ProfilingKeepScreenActivity.ACTION_STOP
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        startActivity(intent)
        PerformanceProfilingLog.service("keep_screen", "stop")
    }

    private fun releaseProfilingSessionWakeLock() {
        if (!profilingSessionWakeLockHeld) return
        profilingSessionWakeLockHeld = false
        releaseWakeLock()
        PerformanceProfilingLog.service("wake_lock", "release (profiling session)")
    }

    private fun scheduleAlarm(intervalSec: Int, useLegacyAlarm: Boolean) {
        val intervalMs = (intervalSec * 1000).toLong()
        val pending = PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_ALARM_WAKEUP).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmPendingIntent = pending
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (useLegacyAlarm) {
            val triggerAt = SystemClock.elapsedRealtime() + 1000L
            alarmManager.setRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                intervalMs,
                pending
            )
        } else {
            val triggerAt = SystemClock.elapsedRealtime() + intervalMs
            AlarmScheduleHelper.scheduleElapsedRealtimeWakeup(
                alarmManager,
                triggerAt,
                pending,
                preferExact = true,
            )
        }
    }

    private fun cancelAlarm() {
        alarmPendingIntent?.let { pi ->
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi)
            alarmPendingIntent = null
        }
    }

    private fun scheduleWatchdog() {
        val pending = PendingIntent.getBroadcast(
            this,
            WATCHDOG_REQUEST_CODE,
            Intent(ACTION_WATCHDOG).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        watchdogPendingIntent = pending
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = SystemClock.elapsedRealtime() + MiningConstants.PROCESS_RESUME_WATCHDOG_INTERVAL_MS
        AlarmScheduleHelper.scheduleElapsedRealtimeWakeup(
            alarmManager,
            triggerAt,
            pending,
            preferExact = true,
        )
    }

    private fun cancelWatchdog() {
        watchdogPendingIntent?.let { pi ->
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi)
            watchdogPendingIntent = null
        }
    }

    private fun currentHashedElapsedMs(): Long {
        val extra = hashingSegmentStartMs?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) } ?: 0L
        return sessionAccumulatedHashedMs + extra
    }

    private fun beginHashingClock(accumulatedMs: Long) {
        sessionAccumulatedHashedMs = accumulatedMs.coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        hashingSegmentStartMs = now
        miningStartTimeMillis = now - sessionAccumulatedHashedMs
        statsRepository.saveSessionAccumulatedHashedMs(sessionAccumulatedHashedMs)
        statsRepository.saveLastRunDuration(sessionAccumulatedHashedMs)
    }

    private fun freezeHashedClock() {
        val hashed = currentHashedElapsedMs()
        sessionAccumulatedHashedMs = hashed
        statsRepository.saveSessionAccumulatedHashedMs(hashed)
        if (hashed > 0L) statsRepository.saveLastRunDuration(hashed)
        hashingSegmentStartMs = null
        miningStartTimeMillis = null
    }

    private fun restoreChartSnapshotIfPresent() {
        val snap = statsRepository.getChartSnapshotOrNull() ?: return
        synchronized(hashrateHistoryLock) {
            hashrateHistoryCpu.clear()
            hashrateHistoryCpu.addAll(snap.cpu.map { it.toDouble() })
            hashrateHistoryGpu.clear()
            hashrateHistoryGpu.addAll(snap.gpu.map { it.toDouble() })
            hashrateHistoryElapsedSec.clear()
            hashrateHistoryElapsedSec.addAll(snap.elapsedSec)
            batteryTempHistoryCelsius.clear()
            batteryTempHistoryCelsius.addAll(snap.batteryTempC)
            telemetryHistoryCpussAvgC.clear()
            telemetryHistoryCpussAvgC.addAll(snap.cpussAvgC)
            telemetryHistoryCpuAvgC.clear()
            telemetryHistoryCpuAvgC.addAll(snap.cpuAvgC)
            telemetryHistoryGpussAvgC.clear()
            telemetryHistoryGpussAvgC.addAll(snap.gpussAvgC)
            telemetryHistoryGpuAvgC.clear()
            telemetryHistoryGpuAvgC.addAll(snap.gpuAvgC)
            telemetryHistorySkinC.clear()
            telemetryHistorySkinC.addAll(snap.skinC)
            telemetryHistoryBatteryAvgC.clear()
            telemetryHistoryBatteryAvgC.addAll(snap.telemetryBatteryAvgC)
            telemetryHistoryCpuClkMhz.clear()
            telemetryHistoryCpuClkMhz.addAll(snap.cpuClkMhz)
            telemetryHistoryGpuClkMhz.clear()
            telemetryHistoryGpuClkMhz.addAll(snap.gpuClkMhz)
            telemetryHistoryAvgWorkMs.clear()
            telemetryHistoryAvgWorkMs.addAll(snap.avgWorkMs)
        }
    }

    /**
     * Session-end average for lifetime stats: mean of per-chunk averages (~10 min of samples at ~1 Hz).
     * If [history] is empty, uses [fallbackHs] once when above [MiningStatsRepository.LIFETIME_HASHRATE_EPSILON].
     */
    private fun sessionAverageHashrateForLifetime(history: List<Double>, fallbackHs: Double): Double {
        if (history.isNotEmpty()) {
            val chunk = LIFETIME_SESSION_AVG_CHUNK_SAMPLES
            if (history.size <= chunk) return history.average()
            val chunkAvgs = mutableListOf<Double>()
            var i = 0
            while (i + chunk <= history.size) {
                chunkAvgs.add(history.subList(i, i + chunk).average())
                i += chunk
            }
            if (i < history.size) {
                chunkAvgs.add(history.subList(i, history.size).average())
            }
            return chunkAvgs.average()
        }
        return if (kotlin.math.abs(fallbackHs) > MiningStatsRepository.LIFETIME_HASHRATE_EPSILON) fallbackHs else 0.0
    }

    /**
     * Persists this session's nonces and sum-of-session-average CPU/GPU hash rates.
     * Must run while [engine] status and hashrate histories are still meaningful, **before** histories are cleared.
     *
     * Process kill / crash may skip this — acceptable per product note.
     */
    private fun finalizeLifetimeStatsForEndedSession() {
        val status = engine.getStatus()
        val cpuHist = synchronized(hashrateHistoryLock) { hashrateHistoryCpu.toList() }
        val gpuHist = synchronized(hashrateHistoryLock) { hashrateHistoryGpu.toList() }
        val avgCpu = sessionAverageHashrateForLifetime(cpuHist, status.hashrateHs)
        val avgGpu = sessionAverageHashrateForLifetime(
            gpuHist,
            if (status.gpuAvailable) status.gpuHashrateHs else 0.0,
        )
        if (!performanceProfilingActive) {
            statsRepository.addLifetimeSessionContribution(status.noncesScanned, avgCpu, avgGpu)
            val cfg = configRepository.getConfig()
            statsRepository.saveLastSessionHashratesForProfiling(avgCpu, avgGpu, cfg.perfFingerprint())
            PerformanceProfilingBaselineStore(applicationContext).seedFromSessionIfEmpty(cfg, avgCpu, avgGpu)
        }
    }

    /**
     * Saves last-run duration, page-1 idle snapshots, cumulative total mining time, optional heat-stop snapshot;
     * clears [miningStartTimeMillis]. No-op if not in a timed session.
     */
    private fun persistSessionWallClockSnapshotsAndTotal(
        heatStop: Boolean,
        heatStopTempC: Float?,
        heatStopCause: HeatStopCause = HeatStopCause.NONE,
    ) {
        val hashed = currentHashedElapsedMs()
        val segmentStart = hashingSegmentStartMs
        val now = System.currentTimeMillis()
        val hadClock = miningStartTimeMillis != null || segmentStart != null || hashed > 0L
        if (!hadClock) {
            statsRepository.setMiningRequested(false)
            cancelWatchdog()
            return
        }
        val segmentDelta = segmentStart?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        val virtualStart = miningStartTimeMillis ?: (now - hashed)
        val s = engine.getStatus()
        val acc = (s.acceptedShares - sessionBaselineAcceptedShares).coerceAtLeast(0L)
        val rej = (s.rejectedShares - sessionBaselineRejectedShares).coerceAtLeast(0L)
        val idf = (s.identifiedShares - sessionBaselineIdentifiedShares).coerceAtLeast(0L)
        val blockDelta = (s.blockTemplates - sessionBaselineBlockTemplates).coerceAtLeast(0L)
        statsRepository.saveLastRunDuration(hashed)
        statsRepository.addTotalMiningTimeMs(segmentDelta)
        statsRepository.saveLastStoppedSessionShareDisplay(acc, rej, idf)
        statsRepository.saveLastStoppedSessionBestBlockDisplay(engine.getSessionBestShareDifficulty(), blockDelta)
        statsRepository.saveLastStoppedSessionStartWallMs(virtualStart)
        if (heatStop && heatStopTempC != null) {
            statsRepository.setHeatStopSnapshot(hashed, heatStopTempC, heatStopCause)
        }
        statsRepository.clearMiningTimeCheckpoint()
        statsRepository.saveSessionAccumulatedHashedMs(0L)
        statsRepository.setMiningRequested(false)
        cancelWatchdog()
        sessionAccumulatedHashedMs = 0L
        hashingSegmentStartMs = null
        miningStartTimeMillis = null
    }

    private fun maybePersistRuntimeSnapshots(force: Boolean) {
        val start = hashingSegmentStartMs ?: return
        val now = System.currentTimeMillis()

        if (force || now - lastMiningTimeCheckpointSaveMs >= MINING_TIME_CHECKPOINT_INTERVAL_MS) {
            statsRepository.saveMiningTimeCheckpoint(start, now)
            lastMiningTimeCheckpointSaveMs = now
        }

        if (force || now - lastChartSnapshotSaveMs >= CHART_SNAPSHOT_SAVE_INTERVAL_MS) {
            val cpuHist: List<Double>
            val gpuHist: List<Double>
            val elapsedHist: List<Float>
            val battHist: List<Float>
            val cpussHist: List<Float>
            val cpuAvgHist: List<Float>
            val gpussHist: List<Float>
            val gpuAvgHist: List<Float>
            val skinHist: List<Float>
            val telemetryBattHist: List<Float>
            val cpuClkHist: List<Float>
            val gpuClkHist: List<Float>
            val avgWorkMsHist: List<Float>
            synchronized(hashrateHistoryLock) {
                cpuHist = hashrateHistoryCpu.toList()
                gpuHist = hashrateHistoryGpu.toList()
                elapsedHist = hashrateHistoryElapsedSec.toList()
                battHist = batteryTempHistoryCelsius.toList()
                cpussHist = telemetryHistoryCpussAvgC.toList()
                cpuAvgHist = telemetryHistoryCpuAvgC.toList()
                gpussHist = telemetryHistoryGpussAvgC.toList()
                gpuAvgHist = telemetryHistoryGpuAvgC.toList()
                skinHist = telemetryHistorySkinC.toList()
                telemetryBattHist = telemetryHistoryBatteryAvgC.toList()
                cpuClkHist = telemetryHistoryCpuClkMhz.toList()
                gpuClkHist = telemetryHistoryGpuClkMhz.toList()
                avgWorkMsHist = telemetryHistoryAvgWorkMs.toList()
            }
            if (cpuHist.isNotEmpty() && gpuHist.isNotEmpty() && elapsedHist.isNotEmpty() && battHist.isNotEmpty()) {
                val src = getSessionIdentifiedShareSourceCounts()
                statsRepository.saveChartSnapshot(
                    cpu = cpuHist,
                    gpu = gpuHist,
                    elapsedSec = elapsedHist,
                    batteryTempC = battHist,
                    donutCpuShares = src.first,
                    donutGpuShares = src.second,
                    sessionStartMs = miningStartTimeMillis ?: start,
                    savedAtMs = now,
                    cpussAvgC = cpussHist,
                    cpuAvgC = cpuAvgHist,
                    gpussAvgC = gpussHist,
                    gpuAvgC = gpuAvgHist,
                    skinC = skinHist,
                    telemetryBatteryAvgC = telemetryBattHist,
                    cpuClkMhz = cpuClkHist,
                    gpuClkMhz = gpuClkHist,
                    avgWorkMs = avgWorkMsHist,
                )
                lastChartSnapshotSaveMs = now
            }
        }
    }

  /** Profiling orchestrator tick each second; engine may be stopped while cooling. */
    private fun runProfilingThrottleLoopIteration(): Boolean {
        val config = configRepository.getConfig()
        val status = engine.getStatus()
        val tempTenthsC = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = tempTenthsC / 10.0
        if (tempTenthsC != 0 && tempC >= MiningConfig.BATTERY_TEMP_HARD_STOP_C) {
            val tempAtStopC = tempTenthsC / 10f
            handler.post {
                performanceProfilingOrchestrator?.abortBattery()
                clearPerformanceProfilingRuntimeState()
                Toast.makeText(
                    applicationContext,
                    R.string.performance_profiling_aborted_battery,
                    Toast.LENGTH_LONG,
                ).show()
                stopMining()
            }
            return false
        }
        val telemetrySnap = DeviceTelemetryReader.readSnapshot()
        runPerformanceProfilingThrottleTick(config, status, tempC, tempTenthsC != 0, telemetrySnap)
        return true
    }

    private fun runPerformanceProfilingThrottleTick(
        repositoryConfig: MiningConfig,
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
    ) {
        val orchestrator = performanceProfilingOrchestrator ?: return
        val preTickState = orchestrator.activeState()
        if (preTickState != null &&
            (
                preTickState.status == PerformanceProfilingRunStatus.PREFLIGHT ||
                    preTickState.status == PerformanceProfilingRunStatus.THERMAL_PAUSED
                )
        ) {
            ensureProfilingEngineStoppedForIdlePhase(preTickState)
        }
        val engineIdle = profilingEngineIdleForStableCount()
        orchestrator.onThrottleTick(
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = telemetrySnap,
            connectionLost = status.connectionLost,
            engineIdleForStableCount = engineIdle,
        )
        val postTickState = orchestrator.activeState()
        if (postTickState != null) {
            logProfilingCooldownWaits(
                postTickState,
                status,
                batteryTempC,
                batteryKnown,
                telemetrySnap,
                engine.isRunning(),
                profilingEngineIdleForStableCount(),
            )
            performanceProfilingNotificationLabel = formatProfilingNotification(postTickState)
        }
        val cooldownForTelemetry = postTickState?.let {
            PerformanceProfilingCooldown.formatCompactTicker(performanceProfilingPendingWaits)
        }.orEmpty()
        profilingPhaseTelemetryBlock = postTickState?.let { runState ->
            PerformanceProfilingLiveTelemetry.formatPhaseDetailsBlock(
                runState,
                status,
                telemetrySnap,
                cooldownForTelemetry,
            )
        }.orEmpty()
        if (postTickState?.status == PerformanceProfilingRunStatus.PREFLIGHT ||
            postTickState?.status == PerformanceProfilingRunStatus.THERMAL_PAUSED
        ) {
            ensureProfilingEngineStoppedForIdlePhase(postTickState)
            publishThrottleState(repositoryConfig, 0L, 0L)
            maybeStartProfilingEngineWhenReady(status, batteryTempC, batteryKnown, telemetrySnap)
            return
        }
        maybeStartProfilingEngineWhenReady(status, batteryTempC, batteryKnown, telemetrySnap)
        if (!engine.isRunning()) {
            publishThrottleState(repositoryConfig, 0L, 0L)
            return
        }
        val trialConfig = orchestrator.activeState()?.currentTrial?.let { trial ->
            postTickState?.frozenConfig()?.applyTrial(trial)
        } ?: orchestrator.pendingEngineStart ?: repositoryConfig
        val envelope = postTickState?.envelope
        val batterySleep = if (envelope != null && batteryKnown && batteryTempC >= envelope.maxBatteryTempC) {
            THROTTLE_SLEEP_MS
        } else {
            0L
        }
        var cpuSleep = 0L
        var gpuSleep = 0L
        if (envelope != null) {
            val trial = orchestrator.activeState()?.currentTrial
            if (trial?.phase == PerformanceProfilingPhase.CPU) {
                val stats = ComputeThermalControl.domainTempStats(telemetrySnap, ComputeThermalControl.Domain.CPU)
                if (stats != null) {
                    val top3 = ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.CPU)
                    val cliff = ComputeThermalControl.cliffControlTempC(stats, top3)
                    if (cliff >= envelope.maxCpuTempC) cpuSleep = THROTTLE_SLEEP_MS
                }
            }
            if (trial?.phase == PerformanceProfilingPhase.GPU) {
                val stats = ComputeThermalControl.domainTempStats(telemetrySnap, ComputeThermalControl.Domain.GPU)
                if (stats != null) {
                    val top3 = ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.GPU)
                    val cliff = ComputeThermalControl.cliffControlTempC(stats, top3)
                    if (cliff >= envelope.maxGpuTempC) gpuSleep = THROTTLE_SLEEP_MS
                }
            }
        }
        val lane = maxOf(batterySleep, cpuSleep, gpuSleep)
        publishThrottleState(trialConfig, lane, lane)
        if (performanceProfilingOrchestrator?.activeState() == null) {
            handler.post { completePerformanceProfilingAndStop() }
        }
    }

    private fun formatProfilingNotification(state: PerformanceProfilingRunState): String {
        val waitDetail = PerformanceProfilingStatusLabels.formatWaitDetail(
            this,
            performanceProfilingPendingWaits,
        )
        val statusStr = PerformanceProfilingStatusLabels.statusWithWaits(
            this,
            state.status,
            waitDetail,
        )
        return getString(
            R.string.performance_profiling_notification,
            statusStr,
            PerformanceProfilingStatusLabels.formatProgressSegment(this, state.cpuProgressPercent()),
            PerformanceProfilingStatusLabels.formatProgressSegment(this, state.gpuProgressPercent()),
        )
    }

    /**
     * Updates [performanceProfilingPendingWaits] and logs when the pending set changes
     * (or on stable-tick milestones). Returns the log line when logged.
     */
    private fun logProfilingCooldownWaits(
        state: PerformanceProfilingRunState,
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        snapshot: DeviceTelemetryReader.Snapshot,
        engineRunning: Boolean,
        engineIdleForStableCount: Boolean,
    ): String? {
        val waits = PerformanceProfilingCooldown.evaluate(
            envelope = state.envelope,
            runStatus = state.status,
            trial = state.currentTrial,
            stableTicks = state.stableInRangeTicks,
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = snapshot,
            connectionLost = status.connectionLost,
            engineRunning = engineRunning,
            engineIdleForStableCount = engineIdleForStableCount,
        )
        performanceProfilingPendingWaits = waits
        val sig = PerformanceProfilingCooldown.signature(waits)
        val stableMilestone = waits.any { it.code == PerformanceProfilingWaitItem.CODE_STABLE } &&
            (
                state.stableInRangeTicks == 0 ||
                    state.stableInRangeTicks % 15 == 0 ||
                    state.stableInRangeTicks >= PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
                )
        val shouldLog = sig != lastProfilingCooldownLogSignature ||
            (waits.isNotEmpty() && stableMilestone)
        if (!shouldLog) return null
        lastProfilingCooldownLogSignature = sig
        val line = PerformanceProfilingCooldown.formatLogLine(waits)
        PerformanceProfilingLog.cooldownPending(line)
        return line
    }

    /** Start trial engine without tearing down the profiling throttle loop (e.g. after thermal cool-down). */
    private fun profilingStartEngineTrial(trialConfig: MiningConfig) {
        if (startInProgress.getAndSet(true)) return
        Thread {
            try {
                publishThrottleState(trialConfig, 0L, 0L)
                engine.start(trialConfig)
                Handler(Looper.getMainLooper()).post {
                    if (engine.isRunning()) {
                        handler.post(sampleRunnable)
                    }
                    startInProgress.set(false)
                }
            } catch (t: Throwable) {
                AppLog.e(LOG_TAG) { "profilingStartEngineTrial failed: ${t.message}" }
                Handler(Looper.getMainLooper()).post { startInProgress.set(false) }
            }
        }.apply { isDaemon = true; name = "ProfilingEngineStart" }.start()
    }

    private fun profilingRecycleEngine(trialConfig: MiningConfig) {
        if (profilingEngineRecycleInProgress) return
        profilingEngineRecycleInProgress = true
        handler.removeCallbacks(sampleRunnable)
        Thread {
            try {
                engine.stop()
                publishThrottleState(trialConfig, 0L, 0L)
                engine.start(trialConfig)
                handler.post {
                    if (engine.isRunning()) {
                        handler.post(sampleRunnable)
                    } else {
                        PerformanceProfilingLog.service(
                            "engine_recycle_failed",
                            "trial start did not run",
                        )
                    }
                }
            } catch (t: Throwable) {
                AppLog.e(LOG_TAG) { "profilingRecycleEngine failed: ${t.message}" }
                PerformanceProfilingLog.service("engine_recycle_failed", t.message ?: t.javaClass.simpleName)
            } finally {
                profilingEngineRecycleInProgress = false
            }
        }.apply { isDaemon = true; name = "ProfilingEngineRecycle" }.start()
    }

    private fun startPerformanceProfilingSession(newRun: Boolean) {
        if (thermalCalibrationActive) return
        val orchestrator = PerformanceProfilingOrchestrator(applicationContext)
        val focusOrd = pendingProfilingFocusExtra
        val focus = focusOrd?.let { PerformanceProfilingFocus.entries.getOrNull(it) }
            ?: PerformanceProfilingFocus.CPU
        pendingProfilingFocusExtra = null
        val config = configRepository.getConfig()
        if (!config.isValidForMining()) {
            Toast.makeText(applicationContext, R.string.performance_profiling_need_pool, Toast.LENGTH_LONG).show()
            return
        }
        val maxCores = Runtime.getRuntime().availableProcessors()
        val maxLs = com.btcminer.android.config.GpuCapabilities.maxLocalSizeX()
        val vulkan = com.btcminer.android.config.GpuCapabilities.isVulkanAvailable()
        if (!PerformanceProfilingConfigPolicy.focusIsRunnable(focus, vulkan)) {
            Toast.makeText(applicationContext, R.string.performance_profiling_need_gpu, Toast.LENGTH_LONG).show()
            return
        }
        val state = if (newRun) {
            if (PerformanceProfilingFileStore(applicationContext).hasIncompleteActiveRun()) {
                Toast.makeText(applicationContext, R.string.performance_profiling_resume_existing, Toast.LENGTH_LONG).show()
                return
            }
            orchestrator.createNewRun(focus, config, maxCores, maxLs)
        } else {
            val id = PerformanceProfilingFileStore(applicationContext).activeBundleId() ?: run {
                Toast.makeText(applicationContext, R.string.performance_profiling_nothing_to_resume, Toast.LENGTH_LONG).show()
                return
            }
            orchestrator.resumeRun(id)
        }
        if (state == null) {
            Toast.makeText(applicationContext, R.string.performance_profiling_start_failed, Toast.LENGTH_LONG).show()
            return
        }
        statsRepository.setNormalMiningSession(false)
        performanceProfilingActive = true
        performanceProfilingOrchestrator = orchestrator
        acquireProfilingSessionWakeLock()
        syncProfilingKeepScreen()
        profilingMiningPausedForCooling = false
        lastProfilingEngineConfigKey = null
        performanceProfilingNotificationLabel = getString(R.string.performance_profiling_notification_starting)
        PerformanceProfilingLog.service(
            "session_start",
            "newRun=$newRun focus=$focus bundle=${state.bundleId} status=${state.status}",
        )
        statsRepository.setMiningRequested(true)
        tryStartMining(freshSession = true)
    }

    private fun userStopPerformanceProfiling() {
        performanceProfilingOrchestrator?.userStop()
        performanceProfilingNotificationLabel = null
        clearPerformanceProfilingRuntimeState()
        statsRepository.setMiningRequested(false)
        stopMining()
    }

    private fun discardPerformanceProfiling(bundleId: String?) {
        val store = PerformanceProfilingFileStore(applicationContext)
        val id = bundleId ?: store.activeBundleId()
        if (id != null) {
            store.discardActiveRun(id)
            performanceProfilingOrchestrator?.discardActive(id)
        }
        clearPerformanceProfilingRuntimeState()
        stopMining()
    }

    private fun completePerformanceProfilingAndStop() {
        Toast.makeText(applicationContext, R.string.performance_profiling_complete, Toast.LENGTH_LONG).show()
        clearPerformanceProfilingRuntimeState()
        stopMining()
    }

    private fun clearPerformanceProfilingRuntimeState() {
        stopProfilingKeepScreenIfShown()
        releaseProfilingSessionWakeLock()
        performanceProfilingActive = false
        performanceProfilingOrchestrator = null
        performanceProfilingNotificationLabel = null
        lastProfilingEngineConfigKey = null
        profilingMiningPausedForCooling = false
        performanceProfilingPendingWaits = emptyList()
        profilingPhaseTelemetryBlock = ""
        lastProfilingCooldownLogSignature = ""
        profilingEngineRecycleInProgress = false
    }

    fun getPerformanceProfilingUiState(): PerformanceProfilingUiState {
        if (!performanceProfilingActive) {
            val store = PerformanceProfilingFileStore(applicationContext)
            val saved = store.loadActiveState()
            if (saved != null && saved.status != PerformanceProfilingRunStatus.COMPLETE) {
                val running = saved.status in PerformanceProfilingFileStore.PROFILING_IN_PROGRESS_STATUSES
                return PerformanceProfilingUiState(
                    active = running,
                    status = saved.status,
                    focus = saved.focus,
                    cpuProgressPercent = saved.cpuProgressPercent(),
                    gpuProgressPercent = saved.gpuProgressPercent(),
                    phaseDetail = profilingPhaseDetail(saved),
                    waitDetail = "",
                    cooldownTicker = offlineProfilingCooldownTicker(saved),
                    phaseTelemetry = "",
                    bundleId = saved.bundleId,
                )
            }
            return PerformanceProfilingUiState.HIDDEN
        }
        val st = performanceProfilingOrchestrator?.activeState() ?: return PerformanceProfilingUiState.HIDDEN
        val waitDetail = PerformanceProfilingStatusLabels.formatWaitDetail(
            this,
            performanceProfilingPendingWaits,
        )
        val cooldownTicker = PerformanceProfilingCooldown.formatCompactTicker(performanceProfilingPendingWaits)
        return PerformanceProfilingUiState(
            active = true,
            status = st.status,
            focus = st.focus,
            cpuProgressPercent = st.cpuProgressPercent(),
            gpuProgressPercent = st.gpuProgressPercent(),
            phaseDetail = profilingPhaseDetail(st, waitDetail),
            waitDetail = waitDetail,
            cooldownTicker = cooldownTicker,
            phaseTelemetry = profilingPhaseTelemetryBlock,
            bundleId = st.bundleId,
        )
    }

    private fun offlineProfilingCooldownTicker(saved: PerformanceProfilingRunState): String {
        if (saved.status != PerformanceProfilingRunStatus.PREFLIGHT &&
            saved.status != PerformanceProfilingRunStatus.THERMAL_PAUSED
        ) {
            return ""
        }
        val need = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS
        if (saved.stableInRangeTicks >= need) return "engine_starting"
        return "stable ${saved.stableInRangeTicks}/$need"
    }

    /**
     * True only while this service instance is running the profiling orchestrator through trials
     * (including thermal cool-down with engine paused). Persisted bundle state alone does not count.
     */
    fun isProfilingSessionInProgress(): Boolean {
        if (!performanceProfilingActive) return false
        val status = performanceProfilingOrchestrator?.activeState()?.status ?: return false
        return status in PerformanceProfilingFileStore.PROFILING_IN_PROGRESS_STATUSES
    }

    fun isPerformanceProfilingBlockingMining(): Boolean = isProfilingSessionInProgress()

    /** Trial overlay for dashboard hash rows only during an active profiling session. */
    fun getPerformanceProfilingDisplayConfig(): com.btcminer.android.config.MiningConfig? {
        if (!isProfilingSessionInProgress()) return null
        performanceProfilingOrchestrator?.activeState()?.let { st ->
            val frozen = st.frozenConfig() ?: return@let null
            val trial = st.currentTrial ?: return frozen
            return PerformanceProfilingConfigPolicy.engineConfigForTrial(frozen, trial)
        }
        return PerformanceProfilingFileStore(applicationContext).displayConfigForDashboard()
    }

    private fun profilingPhaseDetail(
        state: PerformanceProfilingRunState,
        waitDetail: String = "",
    ): String {
        val trial = state.currentTrial
        if (waitDetail.isNotEmpty() &&
            (
                state.status == PerformanceProfilingRunStatus.THERMAL_PAUSED ||
                    state.status == PerformanceProfilingRunStatus.PREFLIGHT ||
                    state.status == PerformanceProfilingRunStatus.WAITING_STRATUM
                )
        ) {
            return waitDetail
        }
        return when {
            state.status == PerformanceProfilingRunStatus.THERMAL_PAUSED ->
                getString(R.string.performance_profiling_status_cooling)
            state.status == PerformanceProfilingRunStatus.USER_STOPPED ->
                getString(R.string.performance_profiling_status_user_stopped)
            trial == null -> ""
            trial.phase == PerformanceProfilingPhase.CPU ->
                getString(
                    R.string.performance_profiling_phase_cpu,
                    state.completedCpuSteps + 1,
                    state.planCpuTrials.size,
                )
            else ->
                getString(
                    R.string.performance_profiling_phase_gpu,
                    state.completedGpuSteps + 1,
                    state.estimatedGpuSteps.coerceAtLeast(1),
                )
        }
    }

    private fun tearDownMiningEngineAndHistories() {
        flushPrecisionLearnedOnStop()
        clearThermalCalibrationRuntimeState()
        cancelAlarm()
        releaseWakeLock()
        handler.removeCallbacks(sampleRunnable)
        handler.removeCallbacks(saveStatsRunnable)
        stopThrottleThread()
        finalizeLifetimeStatsForEndedSession()
        statsRepository.save(engine.getStatus())
        synchronized(hashrateHistoryLock) {
            hashrateHistoryCpu.clear()
            hashrateHistoryGpu.clear()
            hashrateHistoryElapsedSec.clear()
            batteryTempHistoryCelsius.clear()
            clearTelemetryHistoryLocked()
        }
        unregisterConstraintReceiver()
        clearExperimentalPerformance()
        engine.stop()
    }

    private fun clearTelemetryHistoryLocked() {
        telemetryHistoryCpussAvgC.clear()
        telemetryHistoryCpuAvgC.clear()
        telemetryHistoryGpussAvgC.clear()
        telemetryHistoryGpuAvgC.clear()
        telemetryHistorySkinC.clear()
        telemetryHistoryBatteryAvgC.clear()
        telemetryHistoryCpuClkMhz.clear()
        telemetryHistoryGpuClkMhz.clear()
        telemetryHistoryAvgWorkMs.clear()
    }

    private fun shutdownSessionDueToOverheat(cause: HeatStopCause, tempAtStopC: Float) {
        AppLog.d(LOG_TAG) { "shutdownSessionDueToOverheat cause=$cause temp=${tempAtStopC}C" }
        maybePersistRuntimeSnapshots(force = true)
        persistSessionWallClockSnapshotsAndTotal(
            heatStop = true,
            heatStopTempC = tempAtStopC,
            heatStopCause = cause,
        )
        setOverheatBannerFlag(true)
        showOverheatNotification(cause)
        val ts = throttleStateRef.get()
        throttleStateRef.set(
            ts.copy(stopDueToOverheat = true),
        )
        NativeMiner.gpuRequestInterrupt()
        NativeMiner.cpuRequestInterrupt()
        tearDownMiningEngineAndHistories()
        Toast.makeText(applicationContext, R.string.battery_too_hot_toast, Toast.LENGTH_LONG).show()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startThermalCalibrationSession() {
        DeviceTelemetryReader.discoverZones()
        if (!DeviceTelemetryReader.hasCpuThermalControl() && !DeviceTelemetryReader.hasGpuThermalControl()) {
            Toast.makeText(applicationContext, R.string.thermal_calibration_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        statsRepository.setNormalMiningSession(false)
        thermalCalibrationActive = true
        thermalCalibrationStopPosted.set(false)
        thermalCalibrationRecorderStarted = false
        thermalCalibrationEndMs = 0L
        thermalCalibrationRecorder = ThermalCalibrationRecorder(applicationContext)
        thermalCalibrationNotificationLabel = getString(R.string.thermal_calibration_notification_starting)
        statsRepository.setMiningRequested(true)
        tryStartMining(freshSession = true)
    }

    private fun maybeRunThermalCalibrationTick(
        config: MiningConfig,
        batteryTempC: Double,
        tempTenthsC: Int,
        totalHs: Double,
    ) {
        val recorder = thermalCalibrationRecorder ?: return
        if (!thermalCalibrationRecorderStarted) {
            recorder.begin()
            thermalCalibrationRecorderStarted = true
            thermalCalibrationEndMs = System.currentTimeMillis() + ThermalCalibrationConstants.DURATION_MS
        }
        val batteryApi = if (tempTenthsC != 0) batteryTempC else null
        recorder.onTick(config, batteryApi, totalHs)
        val remainingMs = (thermalCalibrationEndMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val totalSec = remainingMs / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        thermalCalibrationNotificationLabel = getString(R.string.thermal_calibration_notification, min, sec)
    }

    private fun completeThermalCalibrationAndStop() {
        AppLog.d(LOG_TAG) { "completeThermalCalibrationAndStop()" }
        thermalCalibrationRecorder?.finish()
        clearThermalCalibrationRuntimeState()
        Toast.makeText(applicationContext, R.string.thermal_calibration_complete, Toast.LENGTH_LONG).show()
        stopMining()
    }

    private fun clearThermalCalibrationRuntimeState() {
        thermalCalibrationActive = false
        thermalCalibrationEndMs = 0L
        thermalCalibrationRecorder = null
        thermalCalibrationRecorderStarted = false
        thermalCalibrationStopPosted.set(false)
        thermalCalibrationNotificationLabel = null
    }

    private fun stopMining() {
        AppLog.d(LOG_TAG) { "stopMining()" }
        maybePersistRuntimeSnapshots(force = true)
        persistSessionWallClockSnapshotsAndTotal(heatStop = false, heatStopTempC = null)
        tearDownMiningEngineAndHistories()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Builds a notification without touching [engine]. Use for first startForeground() to avoid timeout. */
    private fun createMinimalNotification(): Notification {
        createNotificationChannel()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.mining_notification_title))
            .setContentText(getString(R.string.mining_notification_text))
            .setSmallIcon(R.drawable.ic_mining_notification)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    /** Builds mining notification with given content text. Safe to call from background thread. */
    private fun buildNotification(contentText: String): Notification {
        createNotificationChannel()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopProfiling = PendingIntent.getService(
            this,
            31,
            Intent(this, MiningForegroundService::class.java).apply {
                action = ACTION_PERFORMANCE_PROFILING_USER_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.mining_notification_title))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_mining_notification)
            .setContentIntent(open)
            .setOngoing(true)
        if (performanceProfilingActive) {
            builder.addAction(
                0,
                getString(R.string.performance_profiling_stop_action),
                stopProfiling,
            )
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.mining_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
            val redirectChannel = NotificationChannel(
                REDIRECT_CHANNEL_ID,
                getString(R.string.pool_redirect_notification_title),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { setShowBadge(false) }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(redirectChannel)
            val overheatChannel = NotificationChannel(
                OVERHEAT_CHANNEL_ID,
                getString(R.string.overheat_notification_title),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { setShowBadge(true) }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(overheatChannel)
        }
    }

    private fun setOverheatBannerFlag(show: Boolean) {
        getSharedPreferences(OVERHEAT_BANNER_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOW_OVERHEAT_BANNER, show).apply()
    }

    /** Shows a persistent, user-dismissible notification when mining stops due to overheat. */
    private fun showOverheatNotification(cause: HeatStopCause) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = when (cause) {
            HeatStopCause.CPU ->
                getString(R.string.overheat_notification_body_cpu, MiningConfig.COMPUTE_EMERGENCY_AVG_STOP_C)
            HeatStopCause.GPU ->
                getString(R.string.overheat_notification_body_gpu, MiningConfig.COMPUTE_EMERGENCY_AVG_STOP_C)
            HeatStopCause.CPU_COOLDOWN ->
                getString(R.string.overheat_notification_body_cpu_cooldown)
            HeatStopCause.GPU_COOLDOWN ->
                getString(R.string.overheat_notification_body_gpu_cooldown)
            HeatStopCause.BATTERY ->
                getString(R.string.overheat_notification_body, MiningConfig.BATTERY_TEMP_HARD_STOP_C)
            HeatStopCause.NONE ->
                getString(R.string.overheat_notification_body, MiningConfig.BATTERY_TEMP_HARD_STOP_C)
        }
        val notification = NotificationCompat.Builder(this, OVERHEAT_CHANNEL_ID)
            .setContentTitle(getString(R.string.overheat_notification_title))
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_mining_notification)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(OVERHEAT_NOTIFICATION_ID, notification)
    }

    /** Shows a persistent, user-dismissible notification when the pool sends client.reconnect (redirect not applied). */
    private fun showPoolRedirectNotification(host: String, port: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, REDIRECT_CHANNEL_ID)
            .setContentTitle(getString(R.string.pool_redirect_notification_title))
            .setContentText(getString(R.string.pool_redirect_notification_text, host, port))
            .setSmallIcon(R.drawable.ic_mining_notification)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(REDIRECT_NOTIFICATION_ID, notification)
    }

    private fun stepCpuThermalAutoTune(
        config: MiningConfig,
        cliffTempForThrottle: Double,
        throttlePrevious: ComputeThermalControl.ThermalThrottleState,
        cpuHybrid: ComputeHybridCliffGate.Context?,
        domainHs: Double,
        earlySleepMs: Long,
        capEngineSleepAtChunk: Boolean = false,
    ): ComputeThermalControl.ThermalThrottleStepResult =
        stepDomainThermalAutoTune(
            domain = ComputeThermalControl.Domain.CPU,
            config = config,
            userMaxC = config.maxCpuTempC,
            cliffTempForThrottle = cliffTempForThrottle,
            throttlePrevious = throttlePrevious,
            hybrid = cpuHybrid,
            domainHs = domainHs,
            earlySleepMs = earlySleepMs,
            precisionEnabled = config.precisionTuningByCpuTemp,
            autoTuningEnabled = config.autoTuningByCpuTemp,
            precisionState = cpuPrecisionState,
            onPrecisionState = { cpuPrecisionState = it },
            onTelemetry = { lastCpuPrecisionTelemetry = it },
            onSettledTick = { precisionStopFlushCpuSettledSec = it },
            settledCounter = precisionStopFlushCpuSettledSec,
            capEngineSleepAtChunk = capEngineSleepAtChunk,
        )

    private fun stepGpuThermalAutoTune(
        config: MiningConfig,
        cliffTempForThrottle: Double,
        throttlePrevious: ComputeThermalControl.ThermalThrottleState,
        gpuHybrid: ComputeHybridCliffGate.Context?,
        domainHs: Double,
        earlySleepMs: Long,
        capEngineSleepAtChunk: Boolean = false,
    ): ComputeThermalControl.ThermalThrottleStepResult =
        stepDomainThermalAutoTune(
            domain = ComputeThermalControl.Domain.GPU,
            config = config,
            userMaxC = config.maxGpuTempC,
            cliffTempForThrottle = cliffTempForThrottle,
            throttlePrevious = throttlePrevious,
            hybrid = gpuHybrid,
            domainHs = domainHs,
            earlySleepMs = earlySleepMs,
            precisionEnabled = config.precisionTuningByGpuTemp,
            autoTuningEnabled = config.autoTuningByGpuTemp,
            precisionState = gpuPrecisionState,
            onPrecisionState = { gpuPrecisionState = it },
            onTelemetry = { lastGpuPrecisionTelemetry = it },
            onSettledTick = { precisionStopFlushGpuSettledSec = it },
            settledCounter = precisionStopFlushGpuSettledSec,
            capEngineSleepAtChunk = capEngineSleepAtChunk,
        )

    private fun stepDomainThermalAutoTune(
        domain: ComputeThermalControl.Domain,
        config: MiningConfig,
        userMaxC: Int,
        cliffTempForThrottle: Double,
        throttlePrevious: ComputeThermalControl.ThermalThrottleState,
        hybrid: ComputeHybridCliffGate.Context?,
        domainHs: Double,
        earlySleepMs: Long,
        precisionEnabled: Boolean,
        autoTuningEnabled: Boolean,
        precisionState: PrecisionThermalControl.State,
        onPrecisionState: (PrecisionThermalControl.State) -> Unit,
        onTelemetry: (PrecisionThermalControl.Telemetry) -> Unit,
        onSettledTick: (Int) -> Unit,
        settledCounter: Int,
        capEngineSleepAtChunk: Boolean = false,
    ): ComputeThermalControl.ThermalThrottleStepResult {
        val chunkCap = config.throttleChunkCapMs()
        if (!autoTuningEnabled) {
            return ComputeThermalControl.stepThermalThrottle(
                tempC = cliffTempForThrottle,
                userMaxC = userMaxC,
                autoTuningEnabled = false,
                previous = throttlePrevious,
                hybrid = hybrid,
            )
        }
        val usePrecision = precisionEnabled &&
            !performanceProfilingActive &&
            !thermalCalibrationActive
        if (!usePrecision) {
            if (capEngineSleepAtChunk) {
                return ComputeThermalControl.ThermalThrottleStepResult(
                    state = throttlePrevious,
                    sleepForEngineMs = 0L,
                )
            }
            return ComputeThermalControl.stepThermalThrottle(
                tempC = cliffTempForThrottle,
                userMaxC = userMaxC,
                autoTuningEnabled = true,
                previous = throttlePrevious,
                hybrid = hybrid,
            )
        }
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        val setpoint = PrecisionThermalSetpoint.resolve(domain, userMaxC, summary)
        val mergedPrecision = precisionState.copy(
            throttleSleepMs = throttlePrevious.throttleSleepMs,
            direction = throttlePrevious.direction,
            atMaxStreak = throttlePrevious.atMaxStreak,
            filteredCliffTempC = cliffTempForThrottle,
            lastBaselineSleepMs = precisionState.lastBaselineSleepMs.takeIf { it > 0 }
                ?: throttlePrevious.throttleSleepMs,
        )
        val result = PrecisionThermalControl.step(
            domain = domain,
            tempC = cliffTempForThrottle,
            userMaxC = userMaxC,
            setpoint = setpoint,
            domainHs = domainHs,
            earlySleepMs = earlySleepMs,
            previous = mergedPrecision,
            hybrid = hybrid,
        )
        onPrecisionState(result.state.copy(filteredCliffTempC = cliffTempForThrottle))
        onTelemetry(result.telemetry)
        val nextSettled = if (result.state.settledStreakSec > 0) settledCounter + 1 else 0
        onSettledTick(nextSettled)
        val engineSleep = if (capEngineSleepAtChunk) {
            result.sleepForEngineMs.coerceAtMost(chunkCap)
        } else {
            result.sleepForEngineMs
        }
        return ComputeThermalControl.ThermalThrottleStepResult(
            state = result.throttleState,
            sleepForEngineMs = engineSleep,
        )
    }

    private fun seedPrecisionWarmStart(
        domain: ComputeThermalControl.Domain,
        config: MiningConfig,
        setFilter: (PrecisionThermalControl.State) -> Unit,
        setThermal: (ComputeThermalControl.ThermalThrottleState) -> Unit,
    ) {
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        val setpoint = PrecisionThermalSetpoint.resolve(
            domain,
            when (domain) {
                ComputeThermalControl.Domain.CPU -> config.maxCpuTempC
                ComputeThermalControl.Domain.GPU -> config.maxGpuTempC
            },
            summary,
        )
        val warm = precisionLearnerStore.loadWarmStart(
            domain = domain,
            config = config,
            calibrationBundleId = setpoint.calibrationBundleId,
            currentControlTempC = Double.NaN,
            setpointC = setpoint.setpointC,
        ) ?: return
        val seeded = PrecisionThermalControl.State(
            throttleSleepMs = warm.throttleSleepMs,
            lastBaselineSleepMs = warm.throttleSleepMs,
            piIntegral = warm.piIntegral,
            escBiasMs = warm.escBiasMs,
            setpointC = setpoint.setpointC,
            deltaC = setpoint.deltaC,
            calibrationBundleId = setpoint.calibrationBundleId,
        )
        setFilter(seeded)
        setThermal(PrecisionThermalControl.thermalStateFromPrecision(seeded))
    }

    private fun maybeCheckpointPrecisionLearned(config: MiningConfig) {
        if (performanceProfilingActive || thermalCalibrationActive) return
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        if (config.precisionTuningByCpuTemp && cpuPrecisionState.settledStreakSec >= MiningConfig.PRECISION_SETTLED_STREAK_SEC) {
            val bundleId = summary?.bundleId
            val temp = lastCpuPrecisionTelemetry?.controlTempC ?: Double.NaN
            precisionLearnerStore.saveCheckpoint(
                ComputeThermalControl.Domain.CPU,
                config,
                cpuPrecisionState,
                temp,
                bundleId,
            )
        }
        if (config.precisionTuningByGpuTemp && gpuPrecisionState.settledStreakSec >= MiningConfig.PRECISION_SETTLED_STREAK_SEC) {
            val bundleId = summary?.bundleId
            val temp = lastGpuPrecisionTelemetry?.controlTempC ?: Double.NaN
            precisionLearnerStore.saveCheckpoint(
                ComputeThermalControl.Domain.GPU,
                config,
                gpuPrecisionState,
                temp,
                bundleId,
            )
        }
    }

    private fun flushPrecisionLearnedOnStop() {
        val config = try {
            configRepository.getConfig()
        } catch (_: Exception) {
            return
        }
        if (performanceProfilingActive || thermalCalibrationActive) return
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        val bundleId = summary?.bundleId
        if (
            config.precisionTuningByCpuTemp &&
            precisionStopFlushCpuSettledSec >= MiningConfig.PRECISION_STOP_FLUSH_SETTLED_SEC
        ) {
            precisionLearnerStore.saveCheckpoint(
                ComputeThermalControl.Domain.CPU,
                config,
                cpuPrecisionState,
                lastCpuPrecisionTelemetry?.controlTempC ?: Double.NaN,
                bundleId,
            )
        }
        if (
            config.precisionTuningByGpuTemp &&
            precisionStopFlushGpuSettledSec >= MiningConfig.PRECISION_STOP_FLUSH_SETTLED_SEC
        ) {
            precisionLearnerStore.saveCheckpoint(
                ComputeThermalControl.Domain.GPU,
                config,
                gpuPrecisionState,
                lastGpuPrecisionTelemetry?.controlTempC ?: Double.NaN,
                bundleId,
            )
        }
    }

    private fun thermalV2ControlAndSetpoints(
        config: MiningConfig,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
        cpuStats: ComputeThermalControl.DomainTempStats?,
        gpuStats: ComputeThermalControl.DomainTempStats?,
    ): ThermalV2SetpointContext {
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        val cpuTop3 = if (cpuStats != null) {
            ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.CPU)
        } else {
            Double.NaN
        }
        val gpuTop3 = if (gpuStats != null) {
            ComputeThermalControl.top3MeanForDomain(telemetrySnap, ComputeThermalControl.Domain.GPU)
        } else {
            Double.NaN
        }
        val cpuControl = cpuStats?.let { ComputeThermalControl.cliffControlTempC(it, cpuTop3) }
        val gpuControl = gpuStats?.let { ComputeThermalControl.cliffControlTempC(it, gpuTop3) }
        val cpuSet = if (DeviceTelemetryReader.hasCpuThermalControl()) {
            PrecisionThermalSetpoint.resolve(
                ComputeThermalControl.Domain.CPU,
                config.maxCpuTempC,
                summary,
            ).setpointC
        } else {
            null
        }
        val gpuSet = if (DeviceTelemetryReader.hasGpuThermalControl()) {
            PrecisionThermalSetpoint.resolve(
                ComputeThermalControl.Domain.GPU,
                config.maxGpuTempC,
                summary,
            ).setpointC
        } else {
            null
        }
        return ThermalV2SetpointContext(cpuControl, gpuControl, cpuSet, gpuSet)
    }

    private data class ThermalV2SetpointContext(
        val cpuControlTempC: Double?,
        val gpuControlTempC: Double?,
        val cpuSetpointC: Double?,
        val gpuSetpointC: Double?,
    )

    private fun stepThermalV2Coordinator(
        config: MiningConfig,
        batteryTempC: Double,
        batteryKnown: Boolean,
        status: MiningStatus,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
        cpuStats: ComputeThermalControl.DomainTempStats?,
        gpuStats: ComputeThermalControl.DomainTempStats?,
        cpuExtraTempMs: Long,
        gpuExtraTempMs: Long,
        nowMs: Long,
    ): ThermalV2Coordinator.Result {
        val ctx = thermalV2ControlAndSetpoints(config, telemetrySnap, cpuStats, gpuStats)
        val battC = if (batteryKnown) batteryTempC else Double.NaN
        val input = ThermalV2Coordinator.Input(
            nowMs = nowMs,
            batteryTempC = battC,
            batteryKnown = batteryKnown,
            maxBatteryTempC = config.maxBatteryTempC,
            chunkCapMs = config.throttleChunkCapMs(),
            cpuControlTempC = ctx.cpuControlTempC,
            gpuControlTempC = ctx.gpuControlTempC,
            cpuSetpointC = ctx.cpuSetpointC,
            gpuSetpointC = ctx.gpuSetpointC,
            cpuMaxKhz = telemetrySnap.cpuMaxKhz,
            gpuCurHz = telemetrySnap.gpuCurHz,
            gpuMaxHz = telemetrySnap.gpuMaxHz,
            dualMining = config.isDualMining(),
            cpuExtraTempMs = cpuExtraTempMs,
            gpuExtraTempMs = gpuExtraTempMs,
        )
        val result = ThermalV2Coordinator.step(thermalV2State, input)
        thermalV2State = result.state
        return result
    }

    private fun logThermalV2Telemetry(
        config: MiningConfig,
        result: ThermalV2Coordinator.Result,
        batteryTempC: Double,
        batteryKnown: Boolean,
        status: MiningStatus,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
        cpuStats: ComputeThermalControl.DomainTempStats?,
        gpuStats: ComputeThermalControl.DomainTempStats?,
        cpuApplyMs: Long,
        gpuApplyMs: Long,
        nowMs: Long,
    ) {
        if (!config.unifiedThermalControlV2) return
        val hsGpu = if (status.gpuAvailable) status.gpuHashrateHs else 0.0
        val line = ThermalV2Coordinator.formatLogLine(
            result = result,
            cpuApplyMs = cpuApplyMs,
            gpuApplyMs = gpuApplyMs,
            batteryTempC = if (batteryKnown) batteryTempC else Double.NaN,
            hsCpu = status.hashrateHs,
            hsGpu = hsGpu,
            gpuCurHz = telemetrySnap.gpuCurHz,
            gpuMaxHz = telemetrySnap.gpuMaxHz,
        )
        val changed = line != lastThermalV2ShadowSignature
        val heartbeat = nowMs - lastThermalV2ShadowHeartbeatMs >= 10_000L
        if (changed || heartbeat) {
            if (changed) lastThermalV2ShadowSignature = line
            lastThermalV2ShadowHeartbeatMs = nowMs
            AppLog.d("ThermalV2Shadow") { line }
        }
        if (nowMs - lastThermalV2ContextMs >= 10_000L) {
            lastThermalV2ContextMs = nowMs
            val ctx = thermalV2ControlAndSetpoints(config, telemetrySnap, cpuStats, gpuStats)
            val contextLine = ThermalV2Coordinator.formatContextLine(
                batteryTempC = if (batteryKnown) batteryTempC else Double.NaN,
                cpuControlTempC = ctx.cpuControlTempC,
                gpuControlTempC = ctx.gpuControlTempC,
                cpuSetpointC = ctx.cpuSetpointC,
                gpuSetpointC = ctx.gpuSetpointC,
                cpuPrecisionSleepMs = lastCpuPrecisionTelemetry?.sleepMs,
                gpuPrecisionSleepMs = lastGpuPrecisionTelemetry?.sleepMs,
                cpuOuter = lastCpuPrecisionTelemetry?.outerMode,
                gpuOuter = lastGpuPrecisionTelemetry?.outerMode,
            )
            AppLog.d("ThermalV2Shadow") { contextLine }
        }
    }

    /** Shadow-only step when v2 master is on but legacy apply path is active (e.g. prerequisites not met). */
    private fun maybeLogThermalV2ShadowOnly(
        config: MiningConfig,
        batteryTempC: Double,
        batteryKnown: Boolean,
        status: MiningStatus,
        telemetrySnap: DeviceTelemetryReader.Snapshot,
        cpuStats: ComputeThermalControl.DomainTempStats?,
        gpuStats: ComputeThermalControl.DomainTempStats?,
        lanes: ThrottleLaneSnapshot,
        nowMs: Long,
        cpuExtraTempMs: Long,
        gpuExtraTempMs: Long,
    ) {
        if (!config.unifiedThermalControlV2) return
        if (thermalCalibrationActive || performanceProfilingActive) return
        val hasCompute = DeviceTelemetryReader.hasCpuThermalControl() ||
            DeviceTelemetryReader.hasGpuThermalControl()
        if (!hasCompute) return
        val result = stepThermalV2Coordinator(
            config = config,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            status = status,
            telemetrySnap = telemetrySnap,
            cpuStats = cpuStats,
            gpuStats = gpuStats,
            cpuExtraTempMs = cpuExtraTempMs,
            gpuExtraTempMs = gpuExtraTempMs,
            nowMs = nowMs,
        )
        logThermalV2Telemetry(
            config = config,
            result = result,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            status = status,
            telemetrySnap = telemetrySnap,
            cpuStats = cpuStats,
            gpuStats = gpuStats,
            cpuApplyMs = lanes.cpuAppliedSleepMs,
            gpuApplyMs = lanes.gpuAppliedSleepMs,
            nowMs = nowMs,
        )
    }

    private fun maybeLogPrecisionThermal(config: MiningConfig, pkgBiasMs: Long) {
        val cpuTelem = lastCpuPrecisionTelemetry
        val gpuTelem = lastGpuPrecisionTelemetry
        if (cpuTelem == null && gpuTelem == null) return
        val summary = thermalCalibrationFileStore.loadLatestSummary()
        val bundleId = summary?.bundleId
        val lines = buildList {
            if (config.precisionTuningByCpuTemp && cpuTelem != null) {
                add(
                    PrecisionThermalControl.formatLogLine(
                        cpuTelem,
                        precisionLearnerStore.fingerprintShort(
                            config,
                            ComputeThermalControl.Domain.CPU,
                            bundleId,
                        ),
                    ),
                )
            }
            if (config.precisionTuningByGpuTemp && gpuTelem != null) {
                add(
                    PrecisionThermalControl.formatLogLine(
                        gpuTelem,
                        precisionLearnerStore.fingerprintShort(
                            config,
                            ComputeThermalControl.Domain.GPU,
                            bundleId,
                        ),
                    ),
                )
            }
        }
        val signature = lines.joinToString("|") + "|pkg=$pkgBiasMs"
        if (signature == lastPrecisionLogSignature) return
        lastPrecisionLogSignature = signature
        for (line in lines) {
            AppLog.d("PrecisionThermal") { line }
        }
        if (pkgBiasMs > 0L) {
            AppLog.d("PrecisionThermal") { "packageBiasMs=$pkgBiasMs" }
        }
    }

    companion object {
        /** Sleep duration (ms) after each chunk when battery or hashrate throttle is active. Adjust for testing. */
        const val THROTTLE_SLEEP_MS = 240_000L //120_000L //60_000L
        /** Per-second increase (ms) when temp in 95–100% band. */
        const val AUTO_TUNING_STEP_UP_MS = 1_000L
        /** Per-second decrease (ms) when temp below 90%; faster recovery. */
        const val AUTO_TUNING_STEP_DOWN_MS = 5_000L
        const val AUTO_TUNING_SLEEP_MAX = 240_000L //120_000L //60_000L
        /** Default throttle sleep (ms) when auto-tuning starts; no persistence. */
        const val AUTO_TUNING_DEFAULT_SLEEP_MS = 0L // 30_000L
        /** Fraction of max battery temp for auto-tune band low bound (below this → decrease delay). */
        const val AUTO_TUNING_TARGET_LO_RATIO: Double = 0.90 // 0.85 //0.70
        /** Fraction of max battery temp for auto-tune band high bound (above this up to 100% → increase delay). */
        const val AUTO_TUNING_TARGET_HI_RATIO: Double = 0.95 // 0.90
        const val AUTO_TUNING_DIRECTION_NONE = 0
        const val AUTO_TUNING_DIRECTION_DECREASING = 1
        const val AUTO_TUNING_DIRECTION_INCREASING = 2
        /** Rolling window (seconds) for CPU utilization %; samples older than this are dropped. */
        const val CPU_UTILIZATION_ROLLING_WINDOW_SEC = 60
        private const val STATS_SAVE_INTERVAL_MS = 60_000L
        private const val CHART_SNAPSHOT_SAVE_INTERVAL_MS = 10_000L
        private const val THERMAL_READ_INTERVAL_MS = 5_000L
        private const val MINING_TIME_CHECKPOINT_INTERVAL_MS = 10_000L
        /** ~1 dashboard sample/s; chunk session averages into ~10 min segments, then mean of chunk means. */
        private const val LIFETIME_SESSION_AVG_CHUNK_SAMPLES = 10 * 60
        private const val LOG_TAG = "Mining"
        const val ACTION_START = "com.btcminer.android.mining.START"
        const val ACTION_RESUME = "com.btcminer.android.mining.RESUME"
        const val ACTION_STOP = "com.btcminer.android.mining.STOP"
        const val ACTION_RESTART = "com.btcminer.android.mining.RESTART"
        const val ACTION_ALARM_WAKEUP = "com.btcminer.android.mining.ALARM_WAKEUP"
        const val ACTION_WATCHDOG = "com.btcminer.android.mining.WATCHDOG"
        const val ACTION_THERMAL_CALIBRATION = "com.btcminer.android.mining.THERMAL_CALIBRATION"
        const val WAKE_LOCK_HOLD_MS = 55_000L
        private const val WATCHDOG_REQUEST_CODE = 17
        private const val CHANNEL_ID = "mining"
        private const val NOTIFICATION_ID = 1
        private const val REDIRECT_CHANNEL_ID = "pool_redirect"
        private const val REDIRECT_NOTIFICATION_ID = 2
        private const val OVERHEAT_CHANNEL_ID = "overheat"
        private const val OVERHEAT_NOTIFICATION_ID = 3
        const val OVERHEAT_BANNER_PREFS = "overheat_banner"
        const val KEY_SHOW_OVERHEAT_BANNER = "show_overheat_stopped_banner"

        @Volatile
        var gpuRetryUiListener: GpuRetryUiListener? = null

        fun startAsForeground(context: Context, action: String) {
            val intent = Intent(context, MiningForegroundService::class.java).apply { this.action = action }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startThermalCalibration(context: Context) {
            startAsForeground(context, ACTION_THERMAL_CALIBRATION)
        }

        const val ACTION_PERFORMANCE_PROFILING_START = "com.btcminer.android.mining.PERFORMANCE_PROFILING_START"
        const val ACTION_PERFORMANCE_PROFILING_RESUME = "com.btcminer.android.mining.PERFORMANCE_PROFILING_RESUME"
        const val ACTION_PERFORMANCE_PROFILING_USER_STOP = "com.btcminer.android.mining.PERFORMANCE_PROFILING_USER_STOP"
        const val ACTION_PERFORMANCE_PROFILING_DISCARD = "com.btcminer.android.mining.PERFORMANCE_PROFILING_DISCARD"
        const val EXTRA_PROFILING_FOCUS = "profiling_focus"
        const val EXTRA_PROFILING_BUNDLE_ID = "profiling_bundle_id"

        @Volatile
        var pendingProfilingFocusExtra: Int? = null

        fun startPerformanceProfiling(context: Context, focus: PerformanceProfilingFocus) {
            pendingProfilingFocusExtra = focus.ordinal
            startAsForeground(context, ACTION_PERFORMANCE_PROFILING_START)
        }

        fun resumePerformanceProfiling(context: Context) {
            startAsForeground(context, ACTION_PERFORMANCE_PROFILING_RESUME)
        }

        fun userStopPerformanceProfiling(context: Context) {
            val intent = Intent(context, MiningForegroundService::class.java).apply {
                action = ACTION_PERFORMANCE_PROFILING_USER_STOP
            }
            context.startService(intent)
        }

        fun discardPerformanceProfiling(context: Context, bundleId: String? = null) {
            val intent = Intent(context, MiningForegroundService::class.java).apply {
                action = ACTION_PERFORMANCE_PROFILING_DISCARD
                bundleId?.let { putExtra(EXTRA_PROFILING_BUNDLE_ID, it) }
            }
            context.startService(intent)
        }
    }

    interface GpuRetryUiListener {
        fun onGpuRetry(attempt: Int)
        fun onGpuResumed()
    }

    private data class ThrottleLaneSnapshot(
        val appliedSleepMs: Long = 0L,
        val cpuAppliedSleepMs: Long = 0L,
        val gpuAppliedSleepMs: Long = 0L,
        val batterySleepMs: Long = 0L,
        val cpuCliffSleepMs: Long = 0L,
        val cpuEarlySleepMs: Long = 0L,
        val gpuCliffSleepMs: Long = 0L,
        val gpuEarlySleepMs: Long = 0L,
        val hashrateSleepMs: Long = 0L,
        val cpuUtilSleepMs: Long = 0L,
        val cpuPackageSleepMs: Long = 0L,
        val unifiedV2: Boolean = false,
        val v2DomCpu: String? = null,
        val v2DomGpu: String? = null,
        val cpuHybridAllowFull: Boolean? = null,
        val cpuHybridDeferHunt: Boolean? = null,
        val gpuHybridAllowFull: Boolean? = null,
        val gpuHybridDeferHunt: Boolean? = null,
        val gpuEarlyCoupleSkip: Boolean? = null,
    )

    private fun trimLevelName(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
        else -> "UNKNOWN"
    }
}
