package com.btcminer.android.mining

import com.btcminer.android.mining.ComputeThermalControl.Domain

/** What must clear before profiling can resume hashing or advance preflight. */
data class PerformanceProfilingWaitItem(
    val code: String,
    val batteryTempC: Double? = null,
    val batteryLimitC: Double? = null,
    val domainAvgC: Double? = null,
    val domainLimitC: Double? = null,
    val stableTicks: Int? = null,
    val stableTicksNeed: Int? = null,
) {
    fun signaturePart(): String = when (code) {
        CODE_STABLE -> "$code:${stableTicks ?: 0}"
        CODE_BATTERY_MAX, CODE_BATTERY_SETTLE ->
            "$code:${"%.1f".format(batteryTempC)}"
        CODE_CPU, CODE_GPU ->
            "$code:${domainAvgC?.let { "%.0f".format(it) } ?: "?"}"
        CODE_NETWORK -> CODE_NETWORK
        else -> code
    }

    companion object {
        const val CODE_NETWORK = "network"
        const val CODE_BATTERY_MAX = "battery_max"
        const val CODE_BATTERY_SETTLE = "battery_settle"
        const val CODE_CPU = "cpu"
        const val CODE_GPU = "gpu"
        const val CODE_STABLE = "stable"
        const val CODE_ENGINE_STOPPING = "engine_stopping"
        const val CODE_ENGINE_STARTING = "engine_starting"
    }
}

object PerformanceProfilingCooldown {

    fun evaluate(
        envelope: PerformanceProfilingFrozenEnvelope,
        runStatus: PerformanceProfilingRunStatus,
        trial: PerformanceProfilingTrial?,
        stableTicks: Int,
        status: MiningStatus,
        batteryTempC: Double,
        batteryKnown: Boolean,
        snapshot: DeviceTelemetryReader.Snapshot,
        connectionLost: Boolean,
        engineRunning: Boolean,
        engineIdleForStableCount: Boolean,
    ): List<PerformanceProfilingWaitItem> {
        if (runStatus == PerformanceProfilingRunStatus.COMPLETE ||
            runStatus == PerformanceProfilingRunStatus.USER_STOPPED ||
            runStatus == PerformanceProfilingRunStatus.ABORTED_BATTERY ||
            runStatus == PerformanceProfilingRunStatus.DISCARDED
        ) {
            return emptyList()
        }

        val waits = mutableListOf<PerformanceProfilingWaitItem>()
        val needStable = PerformanceProfilingConstants.STABLE_IN_RANGE_TICKS

        if (connectionLost || runStatus == PerformanceProfilingRunStatus.WAITING_STRATUM) {
            waits.add(PerformanceProfilingWaitItem(code = PerformanceProfilingWaitItem.CODE_NETWORK))
        }

        if (batteryKnown) {
            val maxBatt = envelope.maxBatteryTempC.toDouble()
            if (batteryTempC >= maxBatt) {
                waits.add(
                    PerformanceProfilingWaitItem(
                        code = PerformanceProfilingWaitItem.CODE_BATTERY_MAX,
                        batteryTempC = batteryTempC,
                        batteryLimitC = maxBatt,
                    ),
                )
            }
            val settleLimit = maxBatt * PerformanceProfilingConstants.ENVELOPE_PRE_FLIGHT_FRACTION
            if (batteryTempC > settleLimit) {
                waits.add(
                    PerformanceProfilingWaitItem(
                        code = PerformanceProfilingWaitItem.CODE_BATTERY_SETTLE,
                        batteryTempC = batteryTempC,
                        batteryLimitC = settleLimit,
                    ),
                )
            }
        }

        val cooldownInput = PerformanceProfilingEnvelope.tickInput(
            trial = trial,
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = snapshot,
            forUpcomingEngineStart = false,
        )
        val preStartInput = PerformanceProfilingEnvelope.tickInput(
            trial = trial,
            status = status,
            batteryTempC = batteryTempC,
            batteryKnown = batteryKnown,
            snapshot = snapshot,
            forUpcomingEngineStart = true,
        )

        val showEngineStartGates = !engineRunning &&
            (runStatus == PerformanceProfilingRunStatus.PREFLIGHT ||
                runStatus == PerformanceProfilingRunStatus.THERMAL_PAUSED)

        if (showEngineStartGates || cooldownInput.cpuMiningActive) {
            addDomainWaitIfHot(
                waits = waits,
                envelope = envelope,
                snapshot = snapshot,
                domain = Domain.CPU,
                maxC = envelope.maxCpuTempC,
                code = PerformanceProfilingWaitItem.CODE_CPU,
                activeForCooldown = cooldownInput.cpuMiningActive,
                activeForPreStart = preStartInput.cpuMiningActive,
                checkPreStart = showEngineStartGates,
            )
        }
        if (showEngineStartGates || cooldownInput.gpuMiningActive) {
            addDomainWaitIfHot(
                waits = waits,
                envelope = envelope,
                snapshot = snapshot,
                domain = Domain.GPU,
                maxC = envelope.maxGpuTempC,
                code = PerformanceProfilingWaitItem.CODE_GPU,
                activeForCooldown = cooldownInput.gpuMiningActive,
                activeForPreStart = preStartInput.gpuMiningActive,
                checkPreStart = showEngineStartGates,
            )
        }

        val idlePhase =
            runStatus == PerformanceProfilingRunStatus.THERMAL_PAUSED ||
                runStatus == PerformanceProfilingRunStatus.PREFLIGHT
        if (idlePhase && !engineIdleForStableCount) {
            waits.add(PerformanceProfilingWaitItem(code = PerformanceProfilingWaitItem.CODE_ENGINE_STOPPING))
        }
        val needsStableCount = idlePhase && engineIdleForStableCount
        if (needsStableCount) {
            val inRange = PerformanceProfilingEnvelope.inOperatingRange(envelope, preStartInput) &&
                PerformanceProfilingEnvelope.batteryWithinPreFlight(envelope, batteryTempC, batteryKnown)
            if (inRange && stableTicks < needStable) {
                waits.add(
                    PerformanceProfilingWaitItem(
                        code = PerformanceProfilingWaitItem.CODE_STABLE,
                        stableTicks = stableTicks,
                        stableTicksNeed = needStable,
                    ),
                )
            }
        }

        if (runStatus == PerformanceProfilingRunStatus.PREFLIGHT &&
            !engineRunning &&
            stableTicks >= needStable &&
            engineIdleForStableCount &&
            status.state != MiningStatus.State.Mining
        ) {
            waits.add(PerformanceProfilingWaitItem(code = PerformanceProfilingWaitItem.CODE_ENGINE_STARTING))
        }

        if (runStatus == PerformanceProfilingRunStatus.PREFLIGHT &&
            !engineRunning &&
            stableTicks >= needStable
        ) {
            val engineOk = PerformanceProfilingEnvelope.inOperatingRange(envelope, preStartInput) &&
                PerformanceProfilingEnvelope.batteryWithinPreFlight(envelope, batteryTempC, batteryKnown)
            if (!engineOk) {
                // Domain waits may already be listed from preStart checks above; ensure trial-phase gates appear.
                if (preStartInput.cpuMiningActive && waits.none { it.code == PerformanceProfilingWaitItem.CODE_CPU }) {
                    addDomainWaitIfHot(
                        waits, envelope, snapshot, Domain.CPU, envelope.maxCpuTempC,
                        PerformanceProfilingWaitItem.CODE_CPU,
                        activeForCooldown = false,
                        activeForPreStart = true,
                        checkPreStart = true,
                    )
                }
                if (preStartInput.gpuMiningActive && waits.none { it.code == PerformanceProfilingWaitItem.CODE_GPU }) {
                    addDomainWaitIfHot(
                        waits, envelope, snapshot, Domain.GPU, envelope.maxGpuTempC,
                        PerformanceProfilingWaitItem.CODE_GPU,
                        activeForCooldown = false,
                        activeForPreStart = true,
                        checkPreStart = true,
                    )
                }
            }
        }

        return waits.distinctBy { it.code }
    }

    private fun addDomainWaitIfHot(
        waits: MutableList<PerformanceProfilingWaitItem>,
        envelope: PerformanceProfilingFrozenEnvelope,
        snapshot: DeviceTelemetryReader.Snapshot,
        domain: Domain,
        maxC: Int,
        code: String,
        activeForCooldown: Boolean,
        activeForPreStart: Boolean,
        checkPreStart: Boolean,
    ) {
        if (!activeForCooldown && !(checkPreStart && activeForPreStart)) return
        val stats = ComputeThermalControl.domainTempStats(snapshot, domain) ?: return
        val enterLimit = maxC * PerformanceProfilingConstants.ENVELOPE_ENTER_FRACTION
        if (stats.avgC >= enterLimit) {
            if (waits.none { it.code == code }) {
                waits.add(
                    PerformanceProfilingWaitItem(
                        code = code,
                        domainAvgC = stats.avgC,
                        domainLimitC = enterLimit,
                    ),
                )
            }
        }
    }

    fun formatLogLine(items: List<PerformanceProfilingWaitItem>): String {
        if (items.isEmpty()) return "cooldown pending: none"
        val parts = items.map { item ->
            when (item.code) {
                PerformanceProfilingWaitItem.CODE_STABLE ->
                    "stable ${item.stableTicks}/${item.stableTicksNeed}"
                PerformanceProfilingWaitItem.CODE_BATTERY_MAX ->
                    "battery_max ${"%.1f".format(item.batteryTempC)}>=${"%.1f".format(item.batteryLimitC)}"
                PerformanceProfilingWaitItem.CODE_BATTERY_SETTLE ->
                    "battery_settle ${"%.1f".format(item.batteryTempC)}>${"%.1f".format(item.batteryLimitC)}"
                PerformanceProfilingWaitItem.CODE_CPU ->
                    "cpu ${"%.0f".format(item.domainAvgC)}>=${"%.0f".format(item.domainLimitC)}"
                PerformanceProfilingWaitItem.CODE_GPU ->
                    "gpu ${"%.0f".format(item.domainAvgC)}>=${"%.0f".format(item.domainLimitC)}"
                PerformanceProfilingWaitItem.CODE_NETWORK -> "network"
                PerformanceProfilingWaitItem.CODE_ENGINE_STOPPING -> "engine_stopping"
                PerformanceProfilingWaitItem.CODE_ENGINE_STARTING -> "engine_starting"
                else -> item.code
            }
        }
        return "cooldown pending: ${parts.joinToString(", ")}"
    }

    /** Compact single-line text matching logcat `cooldown pending:` payload (for in-app ticker). */
    fun formatCompactTicker(items: List<PerformanceProfilingWaitItem>): String {
        if (items.isEmpty()) return ""
        return formatLogLine(items).removePrefix("cooldown pending: ").trim()
    }

    fun signature(items: List<PerformanceProfilingWaitItem>): String =
        items.map { it.signaturePart() }.sorted().joinToString("|")
}