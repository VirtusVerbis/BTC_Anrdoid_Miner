package com.btcminer.android.mining

import android.content.Context
import com.btcminer.android.config.MiningConfig
import com.btcminer.android.mining.MiningStatus.State

class PerformanceProfilingOrchestrator(
    context: Context,
    private val fileStore: PerformanceProfilingFileStore = PerformanceProfilingFileStore(context),
    private val baselineStore: PerformanceProfilingBaselineStore = PerformanceProfilingBaselineStore(context),
) {
    private val appContext = context.applicationContext
    private var state: PerformanceProfilingRunState? = null
    private var recorder: PerformanceProfilingRecorder? = null
    private val measureSamples = mutableListOf<Pair<Long, Pair<Double, Double>>>()
    private var cliffDuringMeasure = false
    private var trialHashGateNonceBaseline: Long? = null
    private var trialHashGateStartedAtMs: Long = 0L
    private var measureNonceBaseline: Long = 0L
    private var measureMaxNonces: Long = 0L

    var pendingEngineStart: MiningConfig? = null
        private set

    fun activeState(): PerformanceProfilingRunState? = state

    /** Trial engine config for mining start / recycle; never writes to user Config repository. */
    fun resolveEngineStartConfig(): MiningConfig? {
        pendingEngineStart?.let { return it }
        val s = state ?: return null
        val frozen = s.frozenConfig() ?: return null
        val trial = s.currentTrial ?: return null
        return PerformanceProfilingConfigPolicy.engineConfigForTrial(frozen, trial)
    }

    fun createNewRun(
        focus: PerformanceProfilingFocus,
        config: MiningConfig,
        maxCpuCores: Int,
        deviceMaxLocalSizeX: Int,
    ): PerformanceProfilingRunState? {
        if (fileStore.hasIncompleteActiveRun()) return null
        val plan = PerformanceProfilingPlanner.buildPlan(focus, maxCpuCores, deviceMaxLocalSizeX)
        val ref = baselineStore.load()
        val refCpu = ref.cpu?.sustainedHs ?: 0.0
        val refGpu = ref.gpu?.sustainedHs ?: 0.0
        val bundleId = fileStore.newBundleId()
        val gpuModeStates = plan.gpuModes.map {
            PerformanceProfilingGpuModeState(
                mode = it,
                testedLocalSizes = emptyList(),
                localSizeHs = emptyMap(),
                probesComplete = false,
                bestLocalSize = plan.gpuLocalSizeMin,
                hashTrialsQueued = false,
                hashTrialsDone = false,
            )
        }
        val envelope = PerformanceProfilingFrozenEnvelope(
            maxBatteryTempC = config.maxBatteryTempC,
            maxCpuTempC = config.maxCpuTempC,
            maxGpuTempC = config.maxGpuTempC,
        )
        val newState = PerformanceProfilingRunState(
            bundleId = bundleId,
            focus = focus,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            startedAtMs = System.currentTimeMillis(),
            frozenConfigJson = PerformanceProfilingRunStateCodec.frozenConfigToJson(config),
            envelope = envelope,
            planCpuTrials = plan.cpuTrials,
            gpuModes = plan.gpuModes,
            gpuLocalSizeMin = plan.gpuLocalSizeMin,
            gpuLocalSizeMax = plan.gpuLocalSizeMax,
            estimatedGpuSteps = plan.estimatedGpuTrialSlots,
            cpuTrialIndex = 0,
            gpuModeIndex = 0,
            gpuModeStates = gpuModeStates,
            pendingGpuTrials = emptyList(),
            currentTrial = null,
            warmupStartedAtMs = 0L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 0,
            thermalAbortCountForCurrentTrial = 0,
            referenceCpuHs = refCpu,
            referenceGpuHs = refGpu,
            runBestCpuHs = refCpu,
            runBestGpuHs = refGpu,
            bestValidCpuResult = null,
            bestValidGpuResult = null,
            bestValidCpuTrial = null,
            bestValidGpuTrial = null,
            fastInvalidCpu = emptyList(),
            fastInvalidGpu = emptyList(),
            completedCpuSteps = 0,
            completedGpuSteps = 0,
            results = emptyList(),
            discarded = false,
        )
        persist(newState)
        bind(newState)
        PerformanceProfilingLog.runLifecycle(
            "create",
            newState.bundleId,
            "focus=$focus cpuTrials=${plan.cpuTrials.size} gpuEst=${plan.estimatedGpuTrialSlots}",
        )
        queueNextTrial()
        return state
    }

    fun resumeRun(bundleId: String): PerformanceProfilingRunState? {
        val loaded = fileStore.loadState(bundleId) ?: return null
        if (loaded.discarded || loaded.status == PerformanceProfilingRunStatus.COMPLETE) return null
        PerformanceProfilingLog.runLifecycle("resume", bundleId, "status=${loaded.status}")
        bind(loaded)
        when (loaded.status) {
            PerformanceProfilingRunStatus.USER_STOPPED,
            PerformanceProfilingRunStatus.WAITING_STRATUM,
            -> {
                persist(
                    loaded.copy(
                        status = PerformanceProfilingRunStatus.PREFLIGHT,
                        stableInRangeTicks = 0,
                    ),
                )
                queueNextTrial()
            }
            PerformanceProfilingRunStatus.THERMAL_PAUSED -> {
                persist(
                    loaded.copy(
                        status = PerformanceProfilingRunStatus.PREFLIGHT,
                        stableInRangeTicks = 0,
                    ),
                )
                if (state?.currentTrial == null) {
                    queueNextTrial()
                } else {
                    scheduleEngineForCurrentTrial()
                }
            }
            else -> {
                if (state?.currentTrial == null) {
                    queueNextTrial()
                } else {
                    scheduleEngineForCurrentTrial()
                }
            }
        }
        return state
    }

    fun userStop() {
        val s = state ?: return
        PerformanceProfilingLog.runLifecycle("user_stop", s.bundleId)
        persist(s.copy(status = PerformanceProfilingRunStatus.USER_STOPPED))
        pendingEngineStart = null
    }

    fun userResume() {
        val s = state ?: return
        if (s.status != PerformanceProfilingRunStatus.USER_STOPPED) return
        PerformanceProfilingLog.runLifecycle("user_resume", s.bundleId)
        val next = s.copy(status = PerformanceProfilingRunStatus.PREFLIGHT, stableInRangeTicks = 0)
        persist(next)
        queueNextTrial()
    }

    fun discardActive(bundleId: String) {
        PerformanceProfilingLog.runLifecycle("discard", bundleId)
        fileStore.markDiscarded(bundleId)
        clear()
    }

    fun onThrottleTick(
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        snapshot: DeviceTelemetryReader.Snapshot,
        connectionLost: Boolean,
        engineIdleForStableCount: Boolean,
    ) {
        val s = state ?: return
        if (s.status == PerformanceProfilingRunStatus.USER_STOPPED ||
            s.status == PerformanceProfilingRunStatus.COMPLETE ||
            s.status == PerformanceProfilingRunStatus.ABORTED_BATTERY
        ) {
            return
        }
        val trial = s.currentTrial
        val idleStablePhase =
            (
                s.status == PerformanceProfilingRunStatus.PREFLIGHT ||
                    s.status == PerformanceProfilingRunStatus.THERMAL_PAUSED
                ) &&
                engineIdleForStableCount
        val envInputRunning = PerformanceProfilingEnvelope.tickInput(
            trial = trial,
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = snapshot,
            forUpcomingEngineStart = false,
        )
        val envInputIdleStable = if (idleStablePhase) {
            PerformanceProfilingEnvelope.tickInput(
                trial = trial,
                status = status,
                batteryTempC = batteryTempC,
                batteryKnown = batteryKnown,
                snapshot = snapshot,
                forUpcomingEngineStart = true,
            )
        } else {
            envInputRunning
        }
        val envInput = if (idleStablePhase) envInputIdleStable else envInputRunning
        if (connectionLost && s.status != PerformanceProfilingRunStatus.WAITING_STRATUM) {
            persist(s.copy(status = PerformanceProfilingRunStatus.WAITING_STRATUM))
            resetMeasureSession()
            return
        }
        if (s.status == PerformanceProfilingRunStatus.WAITING_STRATUM) {
            if (connectionLost || status.state != State.Mining) return
            persist(s.copy(status = PerformanceProfilingRunStatus.PREFLIGHT, stableInRangeTicks = 0))
            scheduleEngineForCurrentTrial()
            return
        }
        val inRange = PerformanceProfilingEnvelope.inOperatingRange(s.envelope, envInput) &&
            PerformanceProfilingEnvelope.batteryWithinPreFlight(s.envelope, batteryTempC, batteryKnown)
        val gateStableTicks = when (s.status) {
            PerformanceProfilingRunStatus.PREFLIGHT,
            PerformanceProfilingRunStatus.THERMAL_PAUSED,
            -> engineIdleForStableCount
            else -> true
        }
        val stable = if (gateStableTicks) {
            PerformanceProfilingEnvelope.stepStableTicks(s.stableInRangeTicks, inRange)
        } else {
            s.stableInRangeTicks
        }
        if (!inRange && s.status != PerformanceProfilingRunStatus.THERMAL_PAUSED) {
            val fromActiveHashing = s.status == PerformanceProfilingRunStatus.WARMUP ||
                s.status == PerformanceProfilingRunStatus.MEASURING
            if (fromActiveHashing) {
                val newCount = s.thermalAbortCountForCurrentTrial + 1
                if (newCount > PerformanceProfilingConstants.THERMAL_ABORT_MAX_RETRIES_PER_TRIAL) {
                    skipTrialDueToThermalRetryExhausted(newCount)
                    return
                }
                persist(
                    s.copy(
                        status = PerformanceProfilingRunStatus.THERMAL_PAUSED,
                        stableInRangeTicks = 0,
                        thermalAbortCountForCurrentTrial = newCount,
                    ),
                )
            } else {
                persist(s.copy(status = PerformanceProfilingRunStatus.THERMAL_PAUSED, stableInRangeTicks = 0))
            }
            resetMeasureSession()
            pendingEngineStart = null
            return
        }
        if (s.status == PerformanceProfilingRunStatus.THERMAL_PAUSED) {
            if (PerformanceProfilingEnvelope.canAutoResume(stable)) {
                persist(s.copy(status = PerformanceProfilingRunStatus.PREFLIGHT, stableInRangeTicks = stable))
                scheduleEngineForCurrentTrial()
            } else {
                persist(s.copy(stableInRangeTicks = stable))
            }
            return
        }
        if (!inRange) {
            persist(s.copy(stableInRangeTicks = stable))
            return
        }
        if (s.status == PerformanceProfilingRunStatus.PREFLIGHT) {
            if (!PerformanceProfilingEnvelope.canAutoResume(stable)) {
                persist(s.copy(stableInRangeTicks = stable))
                return
            }
            if (trial == null) {
                persist(s.copy(stableInRangeTicks = stable))
                queueNextTrial()
                return
            }
            // Stable gate is satisfied with engine off; persist before Mining checks so the service
            // can start the trial engine via maybeStartProfilingEngineWhenReady.
            persist(s.copy(stableInRangeTicks = stable))
            if (status.state != State.Mining) return
            if (trialEngineNonceBaseline(status) == null) return
            val backendOk = when (trial.phase) {
                PerformanceProfilingPhase.CPU -> status.hashrateHs > 0.0 ||
                    nonceProgressSinceTrialGate(status)
                PerformanceProfilingPhase.GPU ->
                    status.gpuAvailable &&
                        (status.gpuHashrateHs > 0.0 || nonceProgressSinceTrialGate(status))
            }
            if (!backendOk) {
                if (trialHashGateStartedAtMs > 0L &&
                    nowMs() - trialHashGateStartedAtMs >= PerformanceProfilingConstants.HASH_OUTPUT_GATE_MS
                ) {
                    skipTrialDueToNoHashOutput()
                }
                return
            }
            persist(
                s.copy(
                    status = PerformanceProfilingRunStatus.WARMUP,
                    warmupStartedAtMs = System.currentTimeMillis(),
                    stableInRangeTicks = stable,
                ),
            )
            resetMeasureSession()
            return
        }
        val now = System.currentTimeMillis()
        if (s.status == PerformanceProfilingRunStatus.WARMUP) {
            if (now - s.warmupStartedAtMs < PerformanceProfilingConstants.WARMUP_MS) return
            persist(
                s.copy(
                    status = PerformanceProfilingRunStatus.MEASURING,
                    measureStartedAtMs = now,
                ),
            )
            measureSamples.clear()
            cliffDuringMeasure = false
            measureNonceBaseline = status.noncesScanned
            measureMaxNonces = status.noncesScanned
            return
        }
        if (s.status == PerformanceProfilingRunStatus.MEASURING) {
            if (PerformanceProfilingEnvelope.cliffWouldFire(s.envelope, envInput)) {
                cliffDuringMeasure = true
            }
            val cpuHs = status.hashrateHs
            val gpuHs = if (status.gpuAvailable) status.gpuHashrateHs else 0.0
            measureMaxNonces = maxOf(measureMaxNonces, status.noncesScanned)
            measureSamples.add(now to (cpuHs to gpuHs))
            recorder?.appendMeasureTick(
                offsetMs = now - s.startedAtMs,
                cpuHs = cpuHs,
                gpuHs = gpuHs,
                batteryTempC = if (batteryKnown) batteryTempC else null,
                snapshot = snapshot,
                cliffActive = cliffDuringMeasure,
            )
            val elapsed = now - s.measureStartedAtMs
            if (elapsed < PerformanceProfilingConstants.MEASURE_MS) {
                persist(s.copy(stableInRangeTicks = stable))
                return
            }
            finishCurrentTrial(elapsed, connectionLost)
        }
    }

    private fun skipTrialDueToNoHashOutput() {
        val s = state ?: return
        val trial = s.currentTrial ?: return
        PerformanceProfilingLog.trialSkippedNoHashOutput(trial)
        val result = PerformanceProfilingTrialResult(
            trialId = trial.id,
            valid = false,
            fastButInvalid = false,
            measureMs = 0L,
            cpuSustainedHs = 0.0,
            gpuSustainedHs = 0.0,
            cpuPeakHs = 0.0,
            gpuPeakHs = 0.0,
            invalidReason = "no_hash_output",
        )
        recorder?.appendTrialResult(result, trial)
        PerformanceProfilingLog.trialFinished(result, trial)
        var updated = applyResult(s, trial, result)
        updated = advanceAfterTrial(updated, trial, result)
        resetMeasureSession()
        resetTrialHashGate()
        pendingEngineStart = null
        if (updated.status == PerformanceProfilingRunStatus.COMPLETE) {
            return
        }
        updated = updated.copy(
            currentTrial = null,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            warmupStartedAtMs = 0L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 0,
            thermalAbortCountForCurrentTrial = 0,
        )
        persist(updated)
        queueNextTrial()
    }

    private fun skipTrialDueToThermalRetryExhausted(abortCount: Int) {
        val s = state ?: return
        val trial = s.currentTrial ?: return
        PerformanceProfilingLog.trialSkippedThermalRetries(
            trial,
            abortCount,
            PerformanceProfilingConstants.THERMAL_ABORT_MAX_RETRIES_PER_TRIAL,
        )
        val result = PerformanceProfilingTrialResult(
            trialId = trial.id,
            valid = false,
            fastButInvalid = false,
            measureMs = 0L,
            cpuSustainedHs = 0.0,
            gpuSustainedHs = 0.0,
            cpuPeakHs = 0.0,
            gpuPeakHs = 0.0,
            invalidReason = "thermal_retry_exhausted",
        )
        recorder?.appendTrialResult(result, trial)
        PerformanceProfilingLog.trialFinished(result, trial)
        var updated = applyResult(s, trial, result)
        updated = advanceAfterTrial(updated, trial, result)
        resetMeasureSession()
        pendingEngineStart = null
        if (updated.status == PerformanceProfilingRunStatus.COMPLETE) {
            return
        }
        updated = updated.copy(
            currentTrial = null,
            status = PerformanceProfilingRunStatus.PREFLIGHT,
            warmupStartedAtMs = 0L,
            measureStartedAtMs = 0L,
            stableInRangeTicks = 0,
            thermalAbortCountForCurrentTrial = 0,
        )
        persist(updated)
        queueNextTrial()
    }

    private fun finishCurrentTrial(measureMs: Long, connectionLost: Boolean) {
        val s = state ?: return
        val trial = s.currentTrial ?: return
        val aggregate = PerformanceProfilingAnalyzer.aggregateSamples(measureSamples)
            ?: PerformanceProfilingAnalyzer.MeasureAggregate(
                measureMs = measureMs,
                cpuSustainedHs = measureSamples.lastOrNull()?.second?.first ?: 0.0,
                gpuSustainedHs = measureSamples.lastOrNull()?.second?.second ?: 0.0,
                cpuPeakHs = measureSamples.maxOfOrNull { it.second.first } ?: 0.0,
                gpuPeakHs = measureSamples.maxOfOrNull { it.second.second } ?: 0.0,
            )
        val nonceProgress = measureMaxNonces > measureNonceBaseline
        val hashOutput = PerformanceProfilingAnalyzer.hashOutputObservedForPhase(
            trial.phase,
            aggregate,
            nonceProgress,
        )
        val result = PerformanceProfilingAnalyzer.buildTrialResult(
            trialId = trial.id,
            phase = trial.phase,
            aggregate = aggregate,
            measureMs = measureMs,
            cliffDuringMeasure = cliffDuringMeasure,
            connectionStable = !connectionLost,
            hashOutputObserved = hashOutput,
        )
        recorder?.appendTrialResult(result, trial)
        PerformanceProfilingLog.trialFinished(result, trial)
        var updated = applyResult(s, trial, result)
        updated = advanceAfterTrial(updated, trial, result)
        if (updated.status != PerformanceProfilingRunStatus.COMPLETE) {
            updated = updated.copy(
                currentTrial = null,
                status = PerformanceProfilingRunStatus.PREFLIGHT,
                warmupStartedAtMs = 0L,
                measureStartedAtMs = 0L,
                stableInRangeTicks = 0,
                thermalAbortCountForCurrentTrial = 0,
            )
            persist(updated)
            queueNextTrial()
        }
    }

    private fun applyResult(
        s: PerformanceProfilingRunState,
        trial: PerformanceProfilingTrial,
        result: PerformanceProfilingTrialResult,
    ): PerformanceProfilingRunState {
        var runBestCpu = s.runBestCpuHs
        var runBestGpu = s.runBestGpuHs
        var refCpu = s.referenceCpuHs
        var refGpu = s.referenceGpuHs
        var bestCpuR = s.bestValidCpuResult
        var bestGpuR = s.bestValidGpuResult
        var bestCpuT = s.bestValidCpuTrial
        var bestGpuT = s.bestValidGpuTrial
        var fastCpu = s.fastInvalidCpu
        var fastGpu = s.fastInvalidGpu
        val hs = PerformanceProfilingAnalyzer.domainHs(result, trial.phase)
        if (trial.phase == PerformanceProfilingPhase.CPU && refCpu <= 0 && result.valid && hs > 0) {
            refCpu = hs
        }
        if (trial.phase == PerformanceProfilingPhase.GPU && refGpu <= 0 && result.valid && hs > 0) {
            refGpu = hs
        }
        when (trial.phase) {
            PerformanceProfilingPhase.CPU -> {
                if (result.valid && hs > runBestCpu) runBestCpu = hs
                if (result.valid && PerformanceProfilingAnalyzer.isMeaningfullyBetter(hs, s.referenceCpuHs)) {
                    if (bestCpuR == null || hs > PerformanceProfilingAnalyzer.domainHs(bestCpuR, trial.phase)) {
                        bestCpuR = result
                        bestCpuT = trial
                    }
                }
                if (result.fastButInvalid) fastCpu = fastCpu + result
            }
            PerformanceProfilingPhase.GPU -> {
                if (result.valid && hs > runBestGpu) runBestGpu = hs
                if (result.valid && PerformanceProfilingAnalyzer.isMeaningfullyBetter(hs, s.referenceGpuHs)) {
                    if (bestGpuR == null || hs > PerformanceProfilingAnalyzer.domainHs(bestGpuR, trial.phase)) {
                        bestGpuR = result
                        bestGpuT = trial
                    }
                }
                if (result.fastButInvalid) fastGpu = fastGpu + result
            }
        }
        if (trial.kind == PerformanceProfilingTrialKind.GPU_LOCAL_SIZE_PROBE) {
            val mode = trial.gpuSha256Mode ?: return s.copy(
                results = s.results + result,
                referenceCpuHs = refCpu,
                referenceGpuHs = refGpu,
                runBestCpuHs = runBestCpu,
                runBestGpuHs = runBestGpu,
                bestValidCpuResult = bestCpuR,
                bestValidGpuResult = bestGpuR,
                bestValidCpuTrial = bestCpuT,
                bestValidGpuTrial = bestGpuT,
                fastInvalidCpu = fastCpu,
                fastInvalidGpu = fastGpu,
            )
            val idx = s.gpuModeIndex
            if (idx < s.gpuModeStates.size) {
                val gm = s.gpuModeStates[idx]
                val ls = trial.gpuLocalSizeX ?: gm.bestLocalSize
                val newHs = gm.localSizeHs + (ls to hs)
                val tested = (gm.testedLocalSizes + ls).distinct()
                val updatedGm = gm.copy(
                    testedLocalSizes = tested,
                    localSizeHs = newHs,
                    bestLocalSize = newHs.maxByOrNull { it.value }?.key ?: ls,
                )
                val modes = s.gpuModeStates.toMutableList()
                modes[idx] = updatedGm
                return s.copy(
                    gpuModeStates = modes,
                    results = s.results + result,
                    referenceCpuHs = refCpu,
                    referenceGpuHs = refGpu,
                    runBestCpuHs = runBestCpu,
                    runBestGpuHs = runBestGpu,
                    bestValidCpuResult = bestCpuR,
                    bestValidGpuResult = bestGpuR,
                    bestValidCpuTrial = bestCpuT,
                    bestValidGpuTrial = bestGpuT,
                    fastInvalidCpu = fastCpu,
                    fastInvalidGpu = fastGpu,
                )
            }
        }
        return s.copy(
            results = s.results + result,
            referenceCpuHs = refCpu,
            referenceGpuHs = refGpu,
            runBestCpuHs = runBestCpu,
            runBestGpuHs = runBestGpu,
            bestValidCpuResult = bestCpuR,
            bestValidGpuResult = bestGpuR,
            bestValidCpuTrial = bestCpuT,
            bestValidGpuTrial = bestGpuT,
            fastInvalidCpu = fastCpu,
            fastInvalidGpu = fastGpu,
        )
    }

    private fun advanceAfterTrial(
        s: PerformanceProfilingRunState,
        trial: PerformanceProfilingTrial,
        result: PerformanceProfilingTrialResult,
    ): PerformanceProfilingRunState {
        var updated = s
        when (trial.phase) {
            PerformanceProfilingPhase.CPU -> {
                updated = updated.copy(
                    cpuTrialIndex = updated.cpuTrialIndex + 1,
                    completedCpuSteps = updated.completedCpuSteps + 1,
                )
            }
            PerformanceProfilingPhase.GPU -> {
                updated = updated.copy(completedGpuSteps = updated.completedGpuSteps + 1)
            }
        }
        if (trial.kind == PerformanceProfilingTrialKind.GPU_LOCAL_SIZE_PROBE) {
            updated = updated.copy(pendingGpuTrials = updated.pendingGpuTrials.drop(1))
            updated = maybeQueueMoreGpuProbes(updated)
        }
        if (trial.kind == PerformanceProfilingTrialKind.GPU_HASHES_PER_THREAD) {
            val idx = updated.gpuModeIndex
            if (idx < updated.gpuModeStates.size) {
                val modes = updated.gpuModeStates.toMutableList()
                val pending = updated.pendingGpuTrials.drop(1)
                if (pending.isEmpty()) {
                    modes[idx] = modes[idx].copy(hashTrialsDone = true)
                    updated = updated.copy(gpuModeStates = modes, pendingGpuTrials = emptyList())
                    updated = advanceGpuMode(updated)
                } else {
                    updated = updated.copy(pendingGpuTrials = pending)
                }
            }
        }
        return updated
    }

    private fun maybeQueueMoreGpuProbes(s: PerformanceProfilingRunState): PerformanceProfilingRunState {
        val idx = s.gpuModeIndex
        if (idx >= s.gpuModeStates.size) return s
        val gm = s.gpuModeStates[idx]
        if (s.pendingGpuTrials.isNotEmpty()) return s
        val nextLs = PerformanceProfilingPlanner.nextRefinementProbe(
            tested = gm.testedLocalSizes,
            resultsHs = gm.localSizeHs,
            minLs = s.gpuLocalSizeMin,
            maxLs = s.gpuLocalSizeMax,
            maxProbes = PerformanceProfilingConstants.MAX_GPU_LOCAL_SIZE_PROBES_PER_MODE,
        )
        return if (nextLs != null) {
            val t = PerformanceProfilingPlanner.gpuLocalSizeTrial(gm.mode, nextLs, s.completedGpuSteps)
            s.copy(pendingGpuTrials = listOf(t))
        } else if (!gm.hashTrialsQueued) {
            val hashTrials = PerformanceProfilingPlanner.gpuHashesTrials(
                gm.mode,
                gm.bestLocalSize,
                s.completedGpuSteps,
            )
            val modes = s.gpuModeStates.toMutableList()
            modes[idx] = gm.copy(probesComplete = true, hashTrialsQueued = true)
            s.copy(gpuModeStates = modes, pendingGpuTrials = hashTrials)
        } else {
            val modes = s.gpuModeStates.toMutableList()
            modes[idx] = gm.copy(probesComplete = true)
            s.copy(gpuModeStates = modes)
        }
    }

    private fun advanceGpuMode(s: PerformanceProfilingRunState): PerformanceProfilingRunState {
        val nextIdx = s.gpuModeIndex + 1
        return if (nextIdx >= s.gpuModes.size) {
            completeRun(s)
        } else {
            val modes = s.gpuModeStates
            val pending = buildInitialPendingForMode(s, nextIdx)
            s.copy(gpuModeIndex = nextIdx, pendingGpuTrials = pending)
        }
    }

    private fun buildInitialPendingForMode(s: PerformanceProfilingRunState, modeIndex: Int): List<PerformanceProfilingTrial> {
        val mode = s.gpuModes.getOrNull(modeIndex) ?: return emptyList()
        val probes = PerformanceProfilingPlanner.initialGpuLocalSizeProbes(s.gpuLocalSizeMin, s.gpuLocalSizeMax)
        return probes.mapIndexed { i, ls ->
            PerformanceProfilingPlanner.gpuLocalSizeTrial(mode, ls, s.completedGpuSteps + i)
        }
    }

    private fun queueNextTrial() {
        val s = state ?: return
        if (s.status == PerformanceProfilingRunStatus.COMPLETE) return
        val trial = when {
            s.cpuTrialIndex < s.planCpuTrials.size -> s.planCpuTrials[s.cpuTrialIndex]
            s.gpuModeIndex < s.gpuModes.size -> {
                if (s.pendingGpuTrials.isNotEmpty()) {
                    s.pendingGpuTrials.first()
                } else {
                    val pending = buildInitialPendingForMode(s, s.gpuModeIndex)
                    if (pending.isEmpty()) null else {
                        persist(s.copy(pendingGpuTrials = pending))
                        pending.first()
                    }
                }
            }
            else -> null
        }
        if (trial == null) {
            completeRun(s)
            return
        }
        resetTrialHashGate()
        persist(
            s.copy(
                currentTrial = trial,
                status = PerformanceProfilingRunStatus.PREFLIGHT,
                thermalAbortCountForCurrentTrial = 0,
            ),
        )
        scheduleEngineForCurrentTrial()
    }

    private fun scheduleEngineForCurrentTrial() {
        val s = state ?: return
        val frozen = s.frozenConfig() ?: return
        val trial = s.currentTrial ?: return
        pendingEngineStart = PerformanceProfilingConfigPolicy.engineConfigForTrial(frozen, trial)
    }

    fun clearPendingEngineStart() {
        pendingEngineStart = null
    }

    private fun completeRun(s: PerformanceProfilingRunState): PerformanceProfilingRunState {
        val done = s.copy(status = PerformanceProfilingRunStatus.COMPLETE, currentTrial = null)
        persist(done)
        PerformanceProfilingLog.runLifecycle("complete", done.bundleId)
        val summary = PerformanceProfilingAnalyzer.buildCompletedSummary(done)
        fileStore.writeCompletedSummary(summary)
        val fp = s.frozenConfig()?.perfFingerprint() ?: ""
        done.bestValidCpuResult?.let {
            baselineStore.tryPromote(
                PerformanceProfilingPhase.CPU,
                it.cpuSustainedHs,
                fp,
                PerformanceProfilingBaselineSource.PROFILER_TRIAL,
            )
        }
        done.bestValidGpuResult?.let {
            baselineStore.tryPromote(
                PerformanceProfilingPhase.GPU,
                it.gpuSustainedHs,
                fp,
                PerformanceProfilingBaselineSource.PROFILER_TRIAL,
            )
        }
        clear()
        return done
    }

    fun abortBattery() {
        val s = state ?: return
        PerformanceProfilingLog.runLifecycle("abort_battery", s.bundleId)
        persist(s.copy(status = PerformanceProfilingRunStatus.ABORTED_BATTERY))
        fileStore.setActiveBundleId(null)
        clear()
    }

    private fun persist(s: PerformanceProfilingRunState) {
        val previous = state
        state = s
        fileStore.saveState(s)
        PerformanceProfilingLog.afterPersist(previous, s)
    }

    private fun bind(s: PerformanceProfilingRunState) {
        state = s
        recorder = PerformanceProfilingRecorder(appContext, s.bundleId)
    }

    private fun clear() {
        state = null
        recorder = null
        measureSamples.clear()
        pendingEngineStart = null
    }

    private fun resetMeasureSession() {
        measureSamples.clear()
        cliffDuringMeasure = false
        measureNonceBaseline = 0L
        measureMaxNonces = 0L
    }

    private fun resetTrialHashGate() {
        trialHashGateNonceBaseline = null
        trialHashGateStartedAtMs = 0L
    }

    private fun trialEngineNonceBaseline(status: MiningStatus): Long? {
        if (status.state != State.Mining) return null
        if (trialHashGateNonceBaseline == null) {
            trialHashGateNonceBaseline = status.noncesScanned
            trialHashGateStartedAtMs = nowMs()
        }
        return trialHashGateNonceBaseline
    }

    private fun nonceProgressSinceTrialGate(status: MiningStatus): Boolean {
        val base = trialHashGateNonceBaseline ?: return false
        return status.noncesScanned > base
    }

    private fun nowMs(): Long = System.currentTimeMillis()
}