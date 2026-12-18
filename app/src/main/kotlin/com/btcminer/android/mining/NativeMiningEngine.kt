package com.btcminer.android.mining

import android.os.Process
import com.btcminer.android.AppLog
import com.btcminer.android.config.GpuCapabilities
import com.btcminer.android.config.GpuSha256Mode
import com.btcminer.android.config.MiningConfig
import com.btcminer.android.network.StratumPinCapture
import com.btcminer.android.util.NumberFormatUtils
import java.util.Locale
import java.util.Collections
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Mining engine using native hashing (Phase 2) and Kotlin Stratum client (Phase 3).
 * Implements [MiningEngine]; used when Option A1 is active.
 * Pool redirect (client.reconnect) is disabled: when the pool sends it, [onPoolRedirectRequested] is invoked for notification only; the app does not reconnect.
 */
class NativeMiningEngine(
    private val throttleStateRef: AtomicReference<ThrottleState>? = null,
    private val onPoolRedirectRequested: ((host: String, port: Int) -> Unit)? = null,
    private val getStratumPin: (String) -> String? = { null },
    private val onPinVerified: (() -> Unit)? = null,
    private val pendingSharesRepository: PendingSharesRepository? = null,
    private val isBothWifiAndDataUnavailable: (() -> Boolean)? = null,
    private val statsLogExtra: (() -> String)? = null,
    /** First GPU-unavailable event and then at most every [MiningConstants.GPU_RETRY_NOTIFY_INTERVAL_MS]. */
    private val onGpuRetry: ((attempt: Int) -> Unit)? = null,
    /** GPU pipeline became usable again after retry. */
    private val onGpuResumed: (() -> Unit)? = null,
    /** Invoked on miner thread when session best share difficulty strictly increases. */
    private val onSessionBestDifficultyRecord: ((recordedAtMs: Long, difficulty: Double) -> Unit)? = null,
) : MiningEngine {

    /** Set by [MiningForegroundService] when ADPF is enabled. */
    @Volatile
    var performanceHintBridge: PerformanceHintBridge? = null

    companion object {
        private const val LOG_TAG = "Mining"

        /** [MiningStatus.lastError] marker for SHA self-test failure (dedicated Toast in service). */
        const val SHA256_SELFTEST_LAST_ERROR = "CPU_SHA256_SELFTEST"
        /** GPU host or Vulkan digest readback self-test failure. */
        const val GPU_SHA256_SELFTEST_LAST_ERROR = "GPU_SHA256_SELFTEST"
        /** Config has CPU cores = 0 and GPU disabled (should be blocked in UI; engine guard). */
        const val BOTH_HASHERS_DISABLED_LAST_ERROR = "BOTH_HASHERS_DISABLED"
        /** CPU cores = 0 and GPU not configured (disabled or no Vulkan). */
        const val NO_HASHING_BACKEND_LAST_ERROR = "NO_HASHING_BACKEND"
        private const val CHUNK_SIZE = 2L * 1024 * 1024
        /** Minimum elapsed time (seconds) used as divisor for hashrate. Avoids a huge spike when "Start Mining" is clicked: dividing by a tiny elapsed time would show an inflated rate until the denominator grows. */
        private const val MIN_ELAPSED_SEC_FOR_HASHRATE = 1.0
        /** Rolling window (seconds) for hashrate display; configurable constant. */
        private const val ROLLING_WINDOW_SEC = 60

        /** Fixed intensity sleep (ms per chunk). 0% = 10 min, 100% = 0. */
        private fun fixedIntensitySleepMs(intensityPercent: Int): Long =
            MiningConfig.intensityDelayMs(intensityPercent)

        private const val STOP_JOIN_TIMEOUT_MS = 30_000L
    }

    private fun reportAdpfWorkNs(durationNs: Long) {
        performanceHintBridge?.reportWorkCompleted(durationNs)
    }

    private data class FoundResult(
        val jobId: String,
        /** Unsigned 32-bit nonce as [Long] in `0..0xFFFFFFFFL`. */
        val nonceU32: Long,
        val extranonce2Hex: String,
        val ntimeHex: String,
        val header76: ByteArray,
        /** "cpu" or "gpu" — for debug logcat (MiningDbg). */
        val source: String,
    )

    private val running = AtomicBoolean(false)
    private val statusRef = AtomicReference(MiningStatus(MiningStatus.State.Idle))
    private val clientRef = AtomicReference<StratumClient?>(null)
    private val minerThreadRef = AtomicReference<Thread?>(null)
    private val extranonce2Counter = AtomicLong(0)
    private val acceptedShares = AtomicLong(0)
    private val rejectedShares = AtomicLong(0)
    private val identifiedShares = AtomicLong(0)
    private val identifiedSharesCpu = AtomicLong(0)
    private val identifiedSharesGpu = AtomicLong(0)
    private val totalNoncesScanned = AtomicLong(0)
    private val bestDifficultyRef = AtomicReference(0.0)
    private val blockTemplatesCount = AtomicLong(0)
    /** Max share difficulty observed in the current mining session (panel #1); not persisted as lifetime. */
    private val sessionBestShareDifficultyRef = AtomicReference(0.0)
    private val gpuNoncesScanned = AtomicLong(0)
    private val gpuUnavailable = AtomicBoolean(false)
    private val gpuWantedRef = AtomicBoolean(false)
    private val gpuRetryNotifyLimiter = GpuRetryNotifyLimiter()
    private val gpuRetryAttempt = AtomicLong(0)
    private val gpuWorkerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "gpu-worker").apply { isDaemon = true }
    }
    /** Background thread that periodically retries GPU init while GPU is unavailable. */
    private val gpuRetryThreadRunning = AtomicBoolean(false)
    @Volatile
    private var gpuRetryThread: Thread? = null

    /** Shared: when clean_jobs, set to null so both CPU and GPU workers exit. */
    private val activeJobId = AtomicReference<String?>(null)
    /** Found shares from CPU or GPU workers; coordinator drains and submits. */
    private val foundSharesQueue: BlockingQueue<FoundResult> = LinkedBlockingQueue()
    @Volatile
    private var cpuSupervisorThread: Thread? = null
    @Volatile
    private var gpuSupervisorThread: Thread? = null

    private val lastCpuIntensityDelayMs = AtomicLong(0L)
    private val lastGpuIntensityDelayMs = AtomicLong(0L)
    /** GPU chunk workMs samples since last Stats log tick (gpu-worker writes, miner thread drains). */
    private val gpuWorkMsSum = AtomicLong(0L)
    private val gpuWorkMsCount = AtomicLong(0L)
    /** Chart-only workMs accumulators (1 Hz drain in [MiningForegroundService]). */
    private val gpuChartWorkMsSum = AtomicLong(0L)
    private val gpuChartWorkMsCount = AtomicLong(0L)

    /** Samples (timestampMs, cpuNonces, gpuNonces) for rolling-window hashrate. Cleared when mining loop starts. */
    private val hashrateSamples = Collections.synchronizedList(mutableListOf<Triple<Long, Long, Long>>())

    /**
     * Adds a sample and returns rolling (cpuHs, gpuHs) if the window has at least 2 samples and time span >= 1s; otherwise null (caller uses session average).
     */
    private fun addSampleAndGetRollingHashrate(nowMs: Long, cpuNonces: Long, gpuNonces: Long): Pair<Double, Double>? {
        synchronized(hashrateSamples) {
            hashrateSamples.add(Triple(nowMs, cpuNonces, gpuNonces))
            val cutoff = nowMs - ROLLING_WINDOW_SEC * 1000L
            hashrateSamples.removeAll { it.first < cutoff }
            if (hashrateSamples.size < 2) return null
            val old = hashrateSamples.first()
            val new = hashrateSamples.last()
            val dt = new.first - old.first
            if (dt < 1000L) return null
            val cpuHs = (new.second - old.second) * 1000.0 / dt
            val gpuHs = (new.third - old.third) * 1000.0 / dt
            return Pair(cpuHs, gpuHs)
        }
    }

    private fun shareSourceFromFoundTag(tag: String): StratumOutboundSubmitSource? = when (tag.lowercase(Locale.US)) {
        "cpu" -> StratumOutboundSubmitSource.Cpu
        "gpu" -> StratumOutboundSubmitSource.Gpu
        else -> null
    }

    override fun start(config: MiningConfig) {
        if (running.getAndSet(true)) return
        AppLog.d(LOG_TAG) { "start()" }
        totalNoncesScanned.set(0)
        lastCpuIntensityDelayMs.set(0L)
        lastGpuIntensityDelayMs.set(0L)
        // Persistent counters (acceptedShares, rejectedShares, identifiedShares, bestDifficultyRef, blockTemplatesCount) are not reset here; nonces are per-round only

        val urlTrimmed = config.stratumUrl.trim()
        val host = StratumPinCapture.normalizeHost(urlTrimmed)
        if (host.isBlank()) {
            val msg = "Invalid pool URL"
            AppLog.e(LOG_TAG) { "Error: $msg" }
            statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = msg, queuedShares = queuedSharesCount(null)))
            running.set(false)
            return
        }

        if (!config.hasActiveHashingConfig()) {
            AppLog.e(LOG_TAG) { "No hashing backend configured (CPU cores and GPU both disabled)" }
            statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = BOTH_HASHERS_DISABLED_LAST_ERROR, queuedShares = queuedSharesCount(null)))
            running.set(false)
            return
        }

        val flavor = config.cpuSha256Flavor
        if (config.maxWorkerThreads > 0) {
            if (!NativeMiner.nativeSelfTestCpuSha256Flavor(flavor.ordinal)) {
                AppLog.e(LOG_TAG) { "CPU SHA-256 self-test failed for flavor=${flavor.name}" }
                statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                running.set(false)
                return
            }
            AppLog.d(LOG_TAG) { "CPU SHA-256 flavor active: ${flavor.name}" }
        } else {
            AppLog.d(LOG_TAG) { "CPU mining disabled (0 cores); skipping CPU SHA-256 self-test" }
        }

        if (config.gpuEnabled) {
            if (!NativeMiner.gpuShaHostSelftest()) {
                AppLog.e(LOG_TAG) { "GPU SHA-256 host self-test failed" }
                statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = GPU_SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                running.set(false)
                return
            }
            if (GpuCapabilities.isVulkanAvailable()) {
                if (!NativeMiner.gpuShaVulkanSelftest(GpuSha256Mode.GPU_FULL.ordinal)) {
                    AppLog.e(LOG_TAG) { "GPU SHA-256 Vulkan self-test failed (full path)" }
                    statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = GPU_SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                    running.set(false)
                    return
                }
                if (!NativeMiner.gpuShaVulkanSelftest(GpuSha256Mode.GPU_MIDSTATE.ordinal)) {
                    AppLog.e(LOG_TAG) { "GPU SHA-256 Vulkan self-test failed (midstate path)" }
                    statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = GPU_SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                    running.set(false)
                    return
                }
                if (!NativeMiner.gpuShaVulkanSelftest(GpuSha256Mode.GPU_UVEC4_MIDSTATE.ordinal)) {
                    AppLog.e(LOG_TAG) { "GPU SHA-256 Vulkan self-test failed (uvec4 midstate path)" }
                    statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = GPU_SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                    running.set(false)
                    return
                }
                if (!NativeMiner.gpuShaVulkanSelftest(GpuSha256Mode.GPU_UVEC2_MIDSTATE.ordinal)) {
                    AppLog.e(LOG_TAG) { "GPU SHA-256 Vulkan self-test failed (uvec2 midstate path)" }
                    statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = GPU_SHA256_SELFTEST_LAST_ERROR, queuedShares = queuedSharesCount(null)))
                    running.set(false)
                    return
                }
            }
        }

        val username = config.stratumUser.trim()
        val password = config.stratumPass

        val gpuWantedAtStart = config.gpuEnabled && GpuCapabilities.isVulkanAvailable()
        gpuWantedRef.set(gpuWantedAtStart)
        statusRef.set(MiningStatus(
            MiningStatus.State.Connecting,
            gpuWanted = gpuWantedAtStart,
            gpuAvailable = true,
            queuedShares = queuedSharesCount(null),
        ))
        val port = config.stratumPort.coerceIn(1, 65535)
        val useTls = StratumPinCapture.indicatesTls(config.stratumUrl, port)
        val stratumPin = getStratumPin(host)

        // First connect on this thread so the service sees correct isRunning() when start() returns.
        // Pool redirect (client.reconnect) is disabled: we only notify via onPoolRedirectRequested, do not reconnect.
        val client = StratumClient(host, port, username, password, useTls = useTls, stratumPin = stratumPin,
            onReconnectRequest = { h, p -> onPoolRedirectRequested?.invoke(h, p) },
            onTemplateReceived = { blockTemplatesCount.incrementAndGet() },
            onConnectionLost = null,
            threadPriority = config.miningThreadPriority)
        val err = client.connect()
        if (err != null) {
            AppLog.e(LOG_TAG) { "Connect failed: $err" }
            statusRef.set(MiningStatus(MiningStatus.State.Error, lastError = err, queuedShares = queuedSharesCount(null)))
            running.set(false)
            return
        }
        if (stratumPin != null) {
            onPinVerified?.invoke()
        }
        AppLog.d(LOG_TAG) { "Connected, draining deferred submits then flushing pending shares" }
        client.drainDeferredSubmitsAfterConnect()
        flushPendingShares(client)
        clientRef.set(client)
        statusRef.set(MiningStatus(
            MiningStatus.State.Mining,
            hashrateHs = 0.0,
            gpuHashrateHs = 0.0,
            gpuWanted = gpuWantedRef.get(),
            gpuAvailable = !gpuUnavailable.get(),
            noncesScanned = totalNoncesScanned.get() + gpuNoncesScanned.get(),
            acceptedShares = acceptedShares.get(),
            rejectedShares = rejectedShares.get(),
            identifiedShares = identifiedShares.get(),
            queuedShares = queuedSharesCount(client),
            bestDifficulty = bestDifficultyRef.get(),
            blockTemplates = blockTemplatesCount.get(),
            stratumDifficulty = client.getCurrentDifficulty(),
        ))

        val minerThread = Thread {
            Process.setThreadPriority(config.miningThreadPriority)
            performanceHintBridge?.registerWorkerThread()
            try {
                runMiningLoop(client, config)
            } catch (_: InterruptedException) { }
            finally {
                client.disconnect()
                clientRef.set(null)
            }
            // Pool redirect is disabled: we do not reconnect to a new host when the pool sends client.reconnect.
            running.set(false)
            statusRef.set(MiningStatus(
                MiningStatus.State.Idle,
                gpuHashrateHs = 0.0,
                acceptedShares = acceptedShares.get(),
                rejectedShares = rejectedShares.get(),
                identifiedShares = identifiedShares.get(),
                queuedShares = queuedSharesCount(null),
                bestDifficulty = bestDifficultyRef.get(),
                blockTemplates = blockTemplatesCount.get(),
            ))
        }.apply { isDaemon = true; start() }
        minerThreadRef.set(minerThread)
    }

    override fun stop() {
        running.set(false)
        clientRef.getAndSet(null)?.disconnect()
        minerThreadRef.getAndSet(null)?.let { t ->
            t.interrupt()
            joinThreadQuietly(t, STOP_JOIN_TIMEOUT_MS)
        }
        cpuSupervisorThread?.let { t ->
            t.interrupt()
            joinThreadQuietly(t, STOP_JOIN_TIMEOUT_MS)
        }
        cpuSupervisorThread = null
        gpuSupervisorThread?.let { t ->
            t.interrupt()
            joinThreadQuietly(t, STOP_JOIN_TIMEOUT_MS)
        }
        gpuSupervisorThread = null
        // Stop GPU retry thread if running.
        gpuRetryThreadRunning.set(false)
        gpuRetryThread?.let { t ->
            t.interrupt()
            joinThreadQuietly(t, STOP_JOIN_TIMEOUT_MS)
        }
        gpuRetryThread = null
        statusRef.set(MiningStatus(
            MiningStatus.State.Idle,
            gpuHashrateHs = 0.0,
            acceptedShares = acceptedShares.get(),
            rejectedShares = rejectedShares.get(),
            identifiedShares = identifiedShares.get(),
            queuedShares = queuedSharesCount(null),
            bestDifficulty = bestDifficultyRef.get(),
            blockTemplates = blockTemplatesCount.get(),
        ))
    }

    private fun joinThreadQuietly(thread: Thread, timeoutMs: Long) {
        try {
            thread.join(timeoutMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun resetAllCounters() {
        acceptedShares.set(0)
        rejectedShares.set(0)
        identifiedShares.set(0)
        identifiedSharesCpu.set(0)
        identifiedSharesGpu.set(0)
        totalNoncesScanned.set(0)
        bestDifficultyRef.set(0.0)
        blockTemplatesCount.set(0)
        sessionBestShareDifficultyRef.set(0.0)
        syncResetCounterFieldsIntoStatusRef()
    }

    override fun getSessionBestShareDifficulty(): Double = sessionBestShareDifficultyRef.get()

    override fun resetSessionScopeDisplay() {
        sessionBestShareDifficultyRef.set(0.0)
    }

    /** Merges atomics/refs into [statusRef] so [getStatus] matches counters immediately after [resetAllCounters] (mid-session safe: preserves state, hashrates, Stratum fields). */
    private fun syncResetCounterFieldsIntoStatusRef() {
        val cur = statusRef.get()
        statusRef.set(
            cur.copy(
                acceptedShares = acceptedShares.get(),
                rejectedShares = rejectedShares.get(),
                identifiedShares = identifiedShares.get(),
                noncesScanned = totalNoncesScanned.get() + gpuNoncesScanned.get(),
                queuedShares = queuedSharesCount(clientRef.get()),
                bestDifficulty = bestDifficultyRef.get(),
                blockTemplates = blockTemplatesCount.get(),
            ),
        )
    }

    /**
     * Loads persisted counter values from disk (used by [MiningForegroundService] on first engine use).
     */
    fun loadPersistedStats(status: MiningStatus) {
        totalNoncesScanned.set(status.noncesScanned)
        acceptedShares.set(status.acceptedShares)
        rejectedShares.set(status.rejectedShares)
        identifiedShares.set(status.identifiedShares)
        bestDifficultyRef.set(status.bestDifficulty)
        blockTemplatesCount.set(status.blockTemplates)
        sessionBestShareDifficultyRef.set(0.0)
        statusRef.set(status)
    }

    override fun isRunning(): Boolean = running.get()

    override fun getStatus(): MiningStatus = statusRef.get()

    override fun drainChartAvgWorkMs(): Float {
        val count = gpuChartWorkMsCount.getAndSet(0)
        val sum = gpuChartWorkMsSum.getAndSet(0)
        return avgWorkMsOrNaN(sum, count)
    }

    override fun getCurrentStratumNbitsHex(): String? =
        clientRef.get()?.getCurrentJob()?.nbitsHex?.trim()?.takeIf { it.isNotEmpty() }

    override fun getLastStratumJsonIn(): String? = clientRef.get()?.getLastInboundLine()

    override fun getLastStratumJsonOut(): String? = clientRef.get()?.getLastOutboundLine()

    override fun getLastStratumJsonOutSubmitSource(): StratumOutboundSubmitSource? =
        clientRef.get()?.getLastOutboundSubmitSource()

    override fun getIdentifiedSharesBySource(): Pair<Long, Long> =
        identifiedSharesCpu.get() to identifiedSharesGpu.get()

    /** Disk-backed pending shares plus Stratum reconnect queue and in-flight submit RPCs. */
    private fun queuedSharesCount(stratum: StratumClient?): Long {
        val repo = pendingSharesRepository?.getAll()?.size ?: 0
        val st = stratum?.stratumInternalQueuedCount() ?: 0
        return (repo + st).toLong()
    }

    private fun flushPendingShares(client: StratumClient) {
        val repo = pendingSharesRepository ?: return
        val list = repo.getAll()
        if (list.isEmpty()) return
        AppLog.d(LOG_TAG) { "Flushing ${list.size} pending share(s)" }
        for (share in list) {
            val latch = CountDownLatch(1)
            client.sendSubmit(
                share.jobId,
                share.extranonce2Hex,
                share.ntimeHex,
                share.nonceHex,
                submitDisplaySource = share.submitDisplaySource,
            ) { accepted, _ ->
                if (accepted) acceptedShares.incrementAndGet() else rejectedShares.incrementAndGet()
                latch.countDown()
            }
            latch.await(180, TimeUnit.SECONDS)
        }
        repo.clear()
    }

    private data class RoundContext(
        val job: StratumJob,
        val header76: ByteArray,
        val target: ByteArray,
        val ntimeHex: String,
        val extranonce2Hex: String,
        val isOfflineRound: Boolean,
    )

    private fun runCpuRound(
        client: StratumClient,
        config: MiningConfig,
        ctx: RoundContext,
        threadCount: Int,
        range: NonceRange,
        statusUpdateIntervalMs: Int,
    ) {
        val job = ctx.job
        activeJobId.set(job.jobId)
        val nextChunkStart = AtomicLong(range.start)
        val roundStartTimeMs = System.currentTimeMillis()

        NativeMiner.cpuJobSessionBegin(ctx.header76, ctx.target, config.cpuSha256Flavor.ordinal)
        try {
        val cpuWorkers = (0 until threadCount).map {
            val workerJobId = job.jobId
            Thread {
                Process.setThreadPriority(config.miningThreadPriority)
                performanceHintBridge?.registerWorkerThread()
                while (running.get() && activeJobId.get() == workerJobId) {
                    if (throttleStateRef?.get()?.stopDueToOverheat == true) break
                    if (client.isConnected() && client.hasCleanJobsInvalidation()) break
                    val throttle = throttleStateRef?.get()
                    val start = nextChunkStart.getAndAdd(CHUNK_SIZE)
                    if (start > range.endInclusive) break
                    val nonceEndL = minOf(start + CHUNK_SIZE - 1, range.endInclusive)
                    val nonceEnd = nonceEndL.toInt()
                    val jniOut = LongArray(2)
                    val cpuScanStartNs = System.nanoTime()
                    NativeMiner.nativeScanNoncesInto(
                        ctx.header76,
                        start.toInt(),
                        nonceEnd,
                        ctx.target,
                        config.cpuSha256Flavor.ordinal,
                        jniOut,
                    )
                    reportAdpfWorkNs(System.nanoTime() - cpuScanStartNs)
                    val scan = CpuNonceScanResult.fromJniOut(jniOut)
                    if (scan.status == CpuNonceScanResult.INTERRUPTED) {
                        AppLog.d(LOG_TAG) { "CPU worker interrupted (stuck watchdog)" }
                        break
                    }
                    if (scan.status == CpuNonceScanResult.FLAVOR_ERROR) {
                        AppLog.e(LOG_TAG) { "CPU SHA flavor error in worker (flavor=${config.cpuSha256Flavor.name})" }
                        break
                    }
                    if (scan.status == CpuNonceScanResult.JNI_ARG_ERROR) {
                        AppLog.e(LOG_TAG) { "CPU scan JNI argument error in worker" }
                        break
                    }
                    val startU = start.toLong() and 0xFFFFFFFFL
                    val endU = nonceEndL
                    val scanned = if (scan.isHit) {
                        ((scan.nonceU32 and 0xFFFFFFFFL) - startU + 1L).coerceIn(1L, endU - startU + 1L)
                    } else {
                        endU - startU + 1L
                    }
                    totalNoncesScanned.addAndGet(scanned)
                    val intensity = throttle?.effectiveIntensityPercent ?: config.maxIntensityPercent
                    val cpuIntensityDelay = fixedIntensitySleepMs(intensity)
                    lastCpuIntensityDelayMs.set(cpuIntensityDelay)
                    if (cpuIntensityDelay > 0L) {
                        try {
                            Thread.sleep(cpuIntensityDelay)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    throttleStateRef?.let { ref ->
                        ThrottleSleep.sleepLaneThrottle(
                            ref,
                            { state -> state.cpuThrottleSleepMs },
                            chunkCapMs = config.throttleChunkCapMs(),
                        )
                    }
                    if (scan.isHit) {
                        val nu = scan.nonceU32 and 0xFFFFFFFFL
                        foundSharesQueue.offer(
                            FoundResult(job.jobId, nu, ctx.extranonce2Hex, ctx.ntimeHex, ctx.header76, "cpu"),
                        )
                        break
                    }
                }
            }.apply { isDaemon = true }
        }
        cpuWorkers.forEach { it.start() }
        while (cpuWorkers.any { it.isAlive }) {
            if (!ctx.isOfflineRound && !client.isConnected()) {
                AppLog.d(LOG_TAG) { "Connection lost during CPU mining, breaking out to try reconnect" }
                activeJobId.set(null)
                break
            }
            if (client.isConnected() && client.consumeCleanJobsInvalidation()) {
                AppLog.d(LOG_TAG) { "Job changed (clean_jobs), switching to new template" }
                activeJobId.set(null)
            }
            try {
                cpuWorkers.forEach { it.join(statusUpdateIntervalMs.toLong()) }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            val now = System.currentTimeMillis()
            val elapsed = now - roundStartTimeMs
            if (elapsed >= MiningConstants.ROUND_STUCK_TIMEOUT_MS && cpuWorkers.any { it.isAlive }) {
                AppLog.d(LOG_TAG) { "CPU round stuck (${elapsed / 1000}s), interrupting all workers" }
                NativeMiner.cpuRequestInterrupt()
                cpuWorkers.forEach { it.interrupt() }
                activeJobId.set(null)
            }
        }
        } finally {
            NativeMiner.cpuJobSessionEnd()
        }
    }

    private fun runGpuRound(
        client: StratumClient,
        config: MiningConfig,
        ctx: RoundContext,
        range: NonceRange,
        statusUpdateIntervalMs: Int,
    ) {
        val job = ctx.job
        activeJobId.set(job.jobId)
        val nextChunkStart = AtomicLong(range.start)
        val roundStartTimeMs = System.currentTimeMillis()
        val roundStartGpuNonces = gpuNoncesScanned.get()
        GpuScanDiagnostics.resetRound()
        val localSizeX = config.clampedGpuLocalSizeX(GpuCapabilities.maxLocalSizeX())
        val hashesPerThread = MiningConfig.clampGpuHashesPerThread(config.gpuHashesPerThread)
        val gpuChunkSize = MiningConfig.clampGpuChunkNonces(config.gpuChunkNonces)

        val gpuWorkerFuture: Future<*> = gpuWorkerExecutor.submit {
            Process.setThreadPriority(config.miningThreadPriority)
            performanceHintBridge?.registerWorkerThread()
            val workerJobId = job.jobId
            NativeMiner.gpuPipelineSessionBegin(
                ctx.header76,
                ctx.target,
                localSizeX,
                hashesPerThread,
                config.gpuSha256Mode.ordinal,
            )
            var pendingChunkStart: Long? = null
            var pendingChunkEnd: Long? = null
            var hitShare = false
            try {
                while (running.get() && activeJobId.get() == workerJobId && !hitShare) {
                    if (throttleStateRef?.get()?.stopDueToOverheat == true) break
                    val throttle = throttleStateRef?.get()
                    val start = nextChunkStart.getAndAdd(gpuChunkSize)
                    if (start > range.endInclusive) break
                    val nonceEndL = minOf(start + gpuChunkSize - 1, range.endInclusive)
                    val nonceEnd = nonceEndL.toInt()
                    val t0 = System.currentTimeMillis()
                    GpuScanDiagnostics.markScanBegin(t0)
                    val gpuScanStartNs = System.nanoTime()
                    val jniOut = LongArray(2)
                    val gpuMode = GpuSha256Mode.fromOrdinal(config.gpuSha256Mode.ordinal)
                    NativeMiner.gpuScanNoncesInto(
                        ctx.header76,
                        start.toInt(),
                        nonceEnd,
                        ctx.target,
                        localSizeX,
                        hashesPerThread,
                        config.gpuSha256Mode.ordinal,
                        jniOut,
                    )
                    reportAdpfWorkNs(System.nanoTime() - gpuScanStartNs)
                    val scan = GpuNonceScanResult.fromJniOut(jniOut)
                    val workMs = System.currentTimeMillis() - t0
                    gpuWorkMsSum.addAndGet(workMs)
                    gpuWorkMsCount.incrementAndGet()
                    gpuChartWorkMsSum.addAndGet(workMs)
                    gpuChartWorkMsCount.incrementAndGet()
                    val gpuUtilForLog = (throttle?.effectiveGpuUtilizationPercent ?: config.gpuUtilizationPercent)
                        .coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX)
                    val gpuThrottlePolicyMs = throttle?.gpuThrottleSleepMs ?: 0L
                    val scanIdx = GpuScanDiagnostics.nextScanIndex()
                    GpuScanDiagnostics.recordScanComplete(
                        scanIdx = scanIdx,
                        workMs = workMs,
                        status = scan.status,
                        jobId = job.jobId,
                        nonceStartHex = String.format(Locale.US, "%08x", start.toInt()),
                        nonceEndHex = String.format(Locale.US, "%08x", nonceEnd),
                        gpuUtilPercent = gpuUtilForLog,
                        gpuIntensityDelayMs = lastGpuIntensityDelayMs.get(),
                        gpuThrottlePolicyMs = gpuThrottlePolicyMs,
                    )
                    if (workMs >= GpuScanDiagnostics.SLOW_SCAN_LOG_MS || scan.status != GpuNonceScanResult.MISS) {
                        AppLog.d(LOG_TAG) {
                            "GPU scan jobId=${job.jobId} submit=${String.format(Locale.US, "%08x", start.toInt())}-${String.format(Locale.US, "%08x", nonceEnd)} result=${pendingChunkStart?.let { String.format(Locale.US, "%08x", it.toInt()) } ?: "none"} mode=${gpuMode.name} localSize=$localSizeX hashesPerThread=$hashesPerThread status=${scan.status} nonce=${String.format(Locale.US, "%08x", (scan.nonceU32 and 0xFFFFFFFFL).toInt())} workMs=$workMs"
                        }
                        AppLog.d(LOG_TAG) { DeviceTelemetryReader.formatScanLine(workMs) }
                    }
                    if (scan.status == GpuNonceScanResult.UNAVAILABLE) {
                        markGpuUnavailable(config, "GPU unavailable (gpuScanNoncesInto status=UNAVAILABLE)")
                        break
                    }
                    pendingChunkStart?.let { prevStart ->
                        val prevEnd = pendingChunkEnd ?: prevStart
                        val startU = prevStart and 0xFFFFFFFFL
                        val endU = prevEnd
                        val scanned = if (scan.isHit) {
                            ((scan.nonceU32 and 0xFFFFFFFFL) - startU + 1L).coerceIn(1L, endU - startU + 1L)
                        } else {
                            endU - startU + 1L
                        }
                        gpuNoncesScanned.addAndGet(scanned)
                        if (scan.isHit) {
                            val nu = scan.nonceU32 and 0xFFFFFFFFL
                            foundSharesQueue.offer(
                                FoundResult(job.jobId, nu, ctx.extranonce2Hex, ctx.ntimeHex, ctx.header76, "gpu"),
                            )
                            hitShare = true
                        }
                    }
                    if (hitShare) break
                    pendingChunkStart = start
                    pendingChunkEnd = nonceEndL
                    val gpuUtil = (throttle?.effectiveGpuUtilizationPercent ?: config.gpuUtilizationPercent)
                        .coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX)
                    val gpuIntensityDelay = fixedIntensitySleepMs(gpuUtil)
                    lastGpuIntensityDelayMs.set(gpuIntensityDelay)
                    if (gpuIntensityDelay > 0L) {
                        try {
                            Thread.sleep(gpuIntensityDelay)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    throttleStateRef?.let { ref ->
                        ThrottleSleep.sleepLaneThrottle(
                            ref,
                            { state -> state.gpuThrottleSleepMs },
                            chunkCapMs = config.throttleChunkCapMs(),
                        )
                    }
                }
            } finally {
                val flushOut = LongArray(2)
                NativeMiner.gpuPipelineFlush(flushOut, 1)
                if (!hitShare) {
                    val flushScan = GpuNonceScanResult.fromJniOut(flushOut)
                    if (flushScan.status == GpuNonceScanResult.UNAVAILABLE) {
                        markGpuUnavailable(config, "GPU unavailable (gpuPipelineFlush status=UNAVAILABLE)")
                    } else if (flushScan.status != GpuNonceScanResult.MISS) {
                        pendingChunkStart?.let { prevStart ->
                            val prevEnd = pendingChunkEnd ?: prevStart
                            val startU = prevStart and 0xFFFFFFFFL
                            val endU = prevEnd
                            val scanned = if (flushScan.isHit) {
                                ((flushScan.nonceU32 and 0xFFFFFFFFL) - startU + 1L).coerceIn(1L, endU - startU + 1L)
                            } else {
                                endU - startU + 1L
                            }
                            gpuNoncesScanned.addAndGet(scanned)
                            if (flushScan.isHit) {
                                val nu = flushScan.nonceU32 and 0xFFFFFFFFL
                                foundSharesQueue.offer(
                                    FoundResult(job.jobId, nu, ctx.extranonce2Hex, ctx.ntimeHex, ctx.header76, "gpu"),
                                )
                            }
                        }
                    }
                }
                NativeMiner.gpuPipelineSessionEnd()
            }
        }
        while (!gpuWorkerFuture.isDone) {
            if (!ctx.isOfflineRound && !client.isConnected()) {
                AppLog.d(LOG_TAG) { "Connection lost during GPU mining, breaking out to try reconnect" }
                activeJobId.set(null)
                NativeMiner.gpuRequestInterrupt()
                gpuWorkerFuture.cancel(true)
                break
            }
            if (client.isConnected() && client.consumeCleanJobsInvalidation()) {
                AppLog.d(LOG_TAG) { "Job changed (clean_jobs), switching to new template" }
                activeJobId.set(null)
                NativeMiner.gpuRequestInterrupt()
                gpuWorkerFuture.cancel(true)
            }
            try {
                gpuWorkerFuture.get(statusUpdateIntervalMs.toLong(), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                GpuScanDiagnostics.maybeLogRoundHeartbeat(
                    nowMs = System.currentTimeMillis(),
                    jobId = job.jobId,
                    roundElapsedMs = System.currentTimeMillis() - roundStartTimeMs,
                    roundGpuNonceProgress = gpuNoncesScanned.get() - roundStartGpuNonces,
                    throttle = throttleStateRef?.get(),
                    lastGpuIntensityDelayMs = lastGpuIntensityDelayMs.get(),
                )
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (_: Exception) {
                break
            }
            val now = System.currentTimeMillis()
            val elapsed = now - roundStartTimeMs
            val gpuProgress = gpuNoncesScanned.get() - roundStartGpuNonces
            if (elapsed >= MiningConstants.WORKER_STUCK_TIMEOUT_MS && gpuProgress == 0L) {
                AppLog.d(LOG_TAG) {
                    "GPU worker stuck (no progress for ${elapsed / 1000}s), requesting interrupt; ${GpuScanDiagnostics.formatStuckContext()}"
                }
                NativeMiner.gpuRequestInterrupt()
                activeJobId.set(null)
                gpuWorkerFuture.cancel(true)
            }
            if (elapsed >= MiningConstants.ROUND_STUCK_TIMEOUT_MS && !gpuWorkerFuture.isDone) {
                AppLog.d(LOG_TAG) {
                    "GPU round stuck (${elapsed / 1000}s), interrupting; ${GpuScanDiagnostics.formatStuckContext()}"
                }
                NativeMiner.gpuRequestInterrupt()
                gpuWorkerFuture.cancel(true)
                activeJobId.set(null)
            }
        }
    }

    private fun runMiningLoop(client: StratumClient, config: MiningConfig) {
        val statsStartTime = System.currentTimeMillis()
        gpuNoncesScanned.set(0)
        gpuWorkMsSum.set(0L)
        gpuWorkMsCount.set(0L)
        gpuChartWorkMsSum.set(0L)
        gpuChartWorkMsCount.set(0L)
        gpuUnavailable.set(false)
        synchronized(hashrateSamples) { hashrateSamples.clear() }
        DeviceTelemetryReader.resetForSession()
        DeviceTelemetryReader.discoverZones()
        AppLog.d(LOG_TAG) { DeviceTelemetryReader.formatProbeLine() }
        var lastLogTime = statsStartTime
        val statusUpdateIntervalMs = config.statusUpdateIntervalMs.coerceIn(MiningConfig.STATUS_UPDATE_INTERVAL_MIN, MiningConfig.STATUS_UPDATE_INTERVAL_MAX)
        val threadCount = config.maxWorkerThreads.coerceIn(0, Runtime.getRuntime().availableProcessors())
        val gpuLocalSizeX = config.clampedGpuLocalSizeX(GpuCapabilities.maxLocalSizeX())
        val gpuHashesPerThread = MiningConfig.clampGpuHashesPerThread(config.gpuHashesPerThread)
        val gpuWanted = config.gpuEnabled && GpuCapabilities.isVulkanAvailable()
        gpuWantedRef.set(gpuWanted)
        if (gpuWanted && !GpuCapabilities.pipelineReady(gpuLocalSizeX, gpuHashesPerThread, config.gpuSha256Mode.ordinal)) {
            markGpuUnavailable(config, "GPU init failed at startup")
        }
        if (threadCount == 0 && !gpuWanted) {
            AppLog.e(LOG_TAG) { "No CPU workers and GPU not configured; stopping mining loop" }
            statusRef.set(MiningStatus(
                MiningStatus.State.Error,
                lastError = NO_HASHING_BACKEND_LAST_ERROR,
                gpuWanted = false,
                queuedShares = queuedSharesCount(client),
                acceptedShares = acceptedShares.get(),
                rejectedShares = rejectedShares.get(),
                identifiedShares = identifiedShares.get(),
                bestDifficulty = bestDifficultyRef.get(),
                blockTemplates = blockTemplatesCount.get(),
            ))
            return
        }
        AppLog.d(LOG_TAG) { "Using $threadCount CPU worker(s), GPU wanted=$gpuWanted unavailable=${gpuUnavailable.get()}" }
        val cpuRange = NonceRangePolicy.cpuRange(threadCount, gpuWanted)
        val gpuRange = NonceRangePolicy.gpuRange(threadCount, gpuWanted)
        AppLog.d(LOG_TAG) { NonceRangePolicy.formatRangeLog(cpuRange, gpuRange) }

        var lastReconnectAttemptMs = 0L

        fun buildRoundContext(job: StratumJob, difficulty: Double, en1Hex: String, en2Size: Int, isOfflineRound: Boolean): RoundContext {
            val extranonce2Hex = String.format("%0${en2Size * 2}x", extranonce2Counter.getAndIncrement() and 0xFFFFFFFFL)
            val merkleRoot = StratumHeaderBuilder.buildMerkleRoot(
                job.coinb1Hex,
                job.coinb2Hex,
                en1Hex,
                extranonce2Hex,
                job.merkleBranchHex,
            )
            val header76 = StratumHeaderBuilder.buildHeader76(job, merkleRoot)
            val target = StratumHeaderBuilder.buildTargetFromDifficulty(difficulty)
            return RoundContext(job, header76, target, job.ntimeHex, extranonce2Hex, isOfflineRound)
        }

        fun cpuSupervisorLoop() {
            while (running.get()) {
                var j: StratumJob? = client.getCurrentJob()
                while (j == null && running.get()) {
                    Thread.sleep(200)
                    j = client.getCurrentJob()
                }
                val cpuJob = j ?: continue
                if (!running.get()) continue
                val diff = client.getCurrentDifficulty()
                if (diff <= 0.0) continue
                val en1 = client.getExtranonce1Hex() ?: continue
                val en2 = client.getExtranonce2Size().coerceAtLeast(4)
                val ctx = buildRoundContext(cpuJob, diff, en1, en2, !client.isConnected())
                runCpuRound(client, config, ctx, threadCount, cpuRange!!, statusUpdateIntervalMs)
            }
        }

        fun gpuSupervisorLoop() {
            while (running.get() && gpuWanted) {
                if (gpuUnavailable.get()) {
                    Thread.sleep(1000)
                    continue
                }
                var j: StratumJob? = client.getCurrentJob()
                while (j == null && running.get()) {
                    Thread.sleep(200)
                    j = client.getCurrentJob()
                }
                val gpuJob = j ?: continue
                if (!running.get()) continue
                val diff = client.getCurrentDifficulty()
                if (diff <= 0.0) continue
                val en1 = client.getExtranonce1Hex() ?: continue
                val en2 = client.getExtranonce2Size().coerceAtLeast(4)
                val ctx = buildRoundContext(gpuJob, diff, en1, en2, !client.isConnected())
                runGpuRound(client, config, ctx, gpuRange!!, statusUpdateIntervalMs)
            }
        }

        if (threadCount > 0) {
            cpuSupervisorThread = Thread({ cpuSupervisorLoop() }, "cpu-supervisor").apply { isDaemon = true; start() }
        }
        if (gpuWanted) {
            gpuSupervisorThread = Thread({ gpuSupervisorLoop() }, "gpu-supervisor").apply { isDaemon = true; start() }
        }

        while (running.get()) {
            val throttle = throttleStateRef?.get()
            if (throttle?.stopDueToOverheat == true) {
                AppLog.d(LOG_TAG) { "Stopping due to battery overheat" }
                statusRef.set(MiningStatus(MiningStatus.State.Idle, gpuHashrateHs = 0.0,
                    acceptedShares = acceptedShares.get(), rejectedShares = rejectedShares.get(),
                    identifiedShares = identifiedShares.get(), queuedShares = queuedSharesCount(client),
                    bestDifficulty = bestDifficultyRef.get(),
                    blockTemplates = blockTemplatesCount.get(), noncesScanned = totalNoncesScanned.get() + gpuNoncesScanned.get()))
                return
            }

            val now = System.currentTimeMillis()

            if (client.isConnected()) {
                // Connected: ensure job is available for supervisors
            } else {
                val bothUnavailable = isBothWifiAndDataUnavailable?.invoke() == true
                val delayMs = MiningConstants.STRATUM_RECONNECT_RETRY_DELAY_SEC * 1000L
                val delayPassed = now - lastReconnectAttemptMs >= delayMs
                if (!bothUnavailable && delayPassed) {
                    lastReconnectAttemptMs = now
                    AppLog.d(LOG_TAG) { "Disconnected: calling tryReconnect()" }
                    if (client.tryReconnect()) {
                        client.drainDeferredSubmitsAfterConnect()
                        flushPendingShares(client)
                        activeJobId.set(null)
                    }
                }
            }

            while (true) {
                val found = foundSharesQueue.poll() ?: break
                val header80 = StratumHeaderBuilder.header76WithNonce(found.header76, found.nonceU32)
                val diff = StratumHeaderBuilder.difficultyFromHeader80(header80)
                bestDifficultyRef.updateAndGet { maxOf(it, diff) }
                val prevSessionBest = sessionBestShareDifficultyRef.get()
                val newSessionBest = sessionBestShareDifficultyRef.updateAndGet { maxOf(it, diff) }
                if (newSessionBest > prevSessionBest) {
                    onSessionBestDifficultyRecord?.invoke(System.currentTimeMillis(), newSessionBest)
                }
                identifiedShares.incrementAndGet()
                when (shareSourceFromFoundTag(found.source)) {
                    StratumOutboundSubmitSource.Cpu -> identifiedSharesCpu.incrementAndGet()
                    StratumOutboundSubmitSource.Gpu -> identifiedSharesGpu.incrementAndGet()
                    null -> { }
                }
                val nonceHex = String.format("%08x", found.nonceU32 and 0xFFFFFFFFL)
                if (client.isConnected()) {
                    if (client.getCurrentJob()?.jobId != found.jobId) AppLog.d(LOG_TAG) { "Stale job, submitting anyway so pool sees we are alive" }
                    AppLog.d(LOG_TAG) {
                        String.format(
                            Locale.US,
                            "Share submitted (source=%s, jobId=%s, nonce 0x%s)",
                            found.source,
                            found.jobId,
                            nonceHex,
                        )
                    }
                    client.sendSubmit(
                        found.jobId,
                        found.extranonce2Hex,
                        found.ntimeHex,
                        nonceHex,
                        submitDisplaySource = shareSourceFromFoundTag(found.source),
                    ) { accepted, errorMessage ->
                        if (accepted) {
                            acceptedShares.incrementAndGet()
                            AppLog.d(LOG_TAG) { String.format(Locale.US, "Share accepted #%d", acceptedShares.get()) }
                        } else {
                            rejectedShares.incrementAndGet()
                            AppLog.e(LOG_TAG) { String.format(Locale.US, "Share rejected #%d: %s", rejectedShares.get(), errorMessage ?: "unknown") }
                        }
                    }
                } else {
                    pendingSharesRepository?.add(
                        PendingSharesRepository.QueuedShare(
                            found.jobId,
                            found.extranonce2Hex,
                            found.ntimeHex,
                            nonceHex,
                            submitDisplaySource = shareSourceFromFoundTag(found.source),
                        ),
                    )
                    AppLog.d(LOG_TAG) { "Queued share (disconnected, source=${found.source})" }
                }
            }

            val elapsedSec = (now - statsStartTime) / 1000.0
            val effectiveElapsed = maxOf(elapsedSec, MIN_ELAPSED_SEC_FOR_HASHRATE)
            val cpuN = totalNoncesScanned.get()
            val gpuN = gpuNoncesScanned.get()
            val rolling = addSampleAndGetRollingHashrate(now, cpuN, gpuN)
            val hashrateHs = rolling?.first ?: (cpuN / effectiveElapsed)
            val gpuHashrateHs = rolling?.second ?: (gpuN / effectiveElapsed)
            statusRef.set(MiningStatus(
                state = MiningStatus.State.Mining,
                hashrateHs = hashrateHs,
                gpuHashrateHs = gpuHashrateHs,
                gpuWanted = gpuWanted,
                gpuAvailable = !gpuUnavailable.get(),
                noncesScanned = cpuN + gpuN,
                acceptedShares = acceptedShares.get(),
                rejectedShares = rejectedShares.get(),
                identifiedShares = identifiedShares.get(),
                queuedShares = queuedSharesCount(client),
                bestDifficulty = bestDifficultyRef.get(),
                blockTemplates = blockTemplatesCount.get(),
                connectionLost = !client.isConnected(),
                stratumDifficulty = client.getCurrentDifficulty(),
            ))
            if (now - lastLogTime >= AppLog.STATS_LOG_INTERVAL_MS) {
                val cpuNonceN = totalNoncesScanned.get()
                val gpuNonceN = gpuNoncesScanned.get()
                val workMsCount = gpuWorkMsCount.getAndSet(0)
                val workMsSum = gpuWorkMsSum.getAndSet(0)
                val avgWorkMsSuffix = formatAvgWorkMsSuffix(workMsSum, workMsCount)
                AppLog.d(LOG_TAG) {
                    "Stats: ${statsLogExtra?.invoke() ?: ""}CPU ${NumberFormatUtils.formatHashrateWithSpaces(hashrateHs)} GPU ${NumberFormatUtils.formatHashrateWithSpaces(gpuHashrateHs)} H/s$avgWorkMsSuffix, noncesCpu=${NumberFormatUtils.formatWithSpaces(cpuNonceN)}, noncesGpu=${NumberFormatUtils.formatWithSpaces(gpuNonceN)}, noncesTotal=${NumberFormatUtils.formatWithSpaces(cpuNonceN + gpuNonceN)}, blockTemplate=${NumberFormatUtils.formatIntWithSpaces(blockTemplatesCount.get().toInt())}, CPU_Int Delay=${NumberFormatUtils.formatDurationMmSs(lastCpuIntensityDelayMs.get())}, GPU_Int Delay=${NumberFormatUtils.formatDurationMmSs(lastGpuIntensityDelayMs.get())}"
                }
                AppLog.d(LOG_TAG) { DeviceTelemetryReader.formatPeriodicLine() }
                lastLogTime = now
            }

            Thread.sleep(statusUpdateIntervalMs.toLong().coerceAtMost(200L))
        }
    }

    /**
     * Marks GPU unavailable, notifies UI (rate-limited), and starts the retry thread.
     */
    private fun markGpuUnavailable(config: MiningConfig, logMsg: String) {
        if (!gpuUnavailable.getAndSet(true)) {
            AppLog.d(LOG_TAG) { logMsg }
            gpuRetryNotifyLimiter.reset()
            gpuRetryAttempt.set(1)
            emitGpuRetryIfDue()
            startGpuRetryThreadIfNeeded(config)
        }
    }

    private fun emitGpuRetryIfDue() {
        if (gpuRetryNotifyLimiter.shouldNotify()) {
            onGpuRetry?.invoke(gpuRetryAttempt.get().toInt().coerceAtLeast(1))
        }
    }

    /**
     * Starts a dedicated background thread that periodically retries GPU init while GPU is unavailable.
     * The thread sleeps [MiningConstants.GPU_RETRY_INTERVAL_MS] between attempts and exits when mining stops, GPU becomes
     * available again, or a retry succeeds.
     */
    private fun startGpuRetryThreadIfNeeded(config: MiningConfig) {
        if (!gpuRetryThreadRunning.compareAndSet(false, true)) return
        val gpuLocalSizeX = config.clampedGpuLocalSizeX(GpuCapabilities.maxLocalSizeX())
        val gpuHashesPerThread = MiningConfig.clampGpuHashesPerThread(config.gpuHashesPerThread)
        val thread = Thread({
            try {
                while (running.get() && gpuUnavailable.get()) {
                    try {
                        Thread.sleep(MiningConstants.GPU_RETRY_INTERVAL_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (!running.get() || !gpuUnavailable.get()) break
                    val attempt = gpuRetryAttempt.incrementAndGet()
                    AppLog.d(LOG_TAG) { "GPU retry attempt #$attempt starting" }
                    val available = GpuCapabilities.isVulkanAvailable() &&
                        GpuCapabilities.pipelineReady(gpuLocalSizeX, gpuHashesPerThread, config.gpuSha256Mode.ordinal)
                    if (available) {
                        gpuUnavailable.set(false)
                        gpuRetryNotifyLimiter.reset()
                        AppLog.d(LOG_TAG) { "GPU init succeeded; resuming GPU mining" }
                        onGpuResumed?.invoke()
                        break
                    } else {
                        AppLog.d(LOG_TAG) {
                            "GPU init failed, retry attempt #$attempt, will retry in ${MiningConstants.GPU_RETRY_INTERVAL_MS / 1000}s"
                        }
                        emitGpuRetryIfDue()
                    }
                }
            } finally {
                gpuRetryThreadRunning.set(false)
            }
        }, "gpu-retry").apply {
            isDaemon = true
            start()
        }
        gpuRetryThread = thread
    }
}
