package com.btcminer.android.config

import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.content.ServiceConnection
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.btcminer.android.AppLog
import com.btcminer.android.R
import com.btcminer.android.databinding.ActivityConfigBinding
import com.btcminer.android.mining.AlarmScheduleHelper
import com.btcminer.android.mining.DeviceTelemetryReader
import com.btcminer.android.mining.MiningForegroundService
import com.btcminer.android.mining.NativeMiner
import com.btcminer.android.mining.PerformanceProfilingBaselineStore
import com.btcminer.android.mining.PerformanceProfilingApplyPrompt
import com.btcminer.android.mining.PerformanceProfilingFileStore
import com.btcminer.android.mining.PerformanceProfilingSheetContent
import com.btcminer.android.mining.PerformanceProfilingUiState
import com.btcminer.android.mining.PerformanceProfilingConfigPolicy
import com.btcminer.android.mining.PerformanceProfilingFocus
import com.btcminer.android.mining.PerformanceProfilingStatusLabels
import com.btcminer.android.mining.PerformanceProfilingRunStatus
import com.btcminer.android.util.BitcoinAddressValidator
import com.btcminer.android.util.NumberFormatUtils
import com.btcminer.android.network.StratumPinCapture
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.slider.Slider
import java.lang.Runtime
import java.util.Locale

class ConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigBinding
    private lateinit var repository: MiningConfigRepository
    private var loadedConfig: MiningConfig? = null
    private var profilingConfigDetailsVisible = false
    private var profilingAdvancedSectionVisible = false

    private enum class ProfilingPrimaryAction {
        START,
        RESUME,
        STOP,
    }
    private var miningService: MiningForegroundService? = null
    private val profilingUiRefreshRunnable = object : Runnable {
        override fun run() {
            refreshPerformanceProfilingUi()
            val incomplete = PerformanceProfilingFileStore(applicationContext).hasIncompleteActiveRun()
            val inProgress = miningService?.isProfilingSessionInProgress() == true ||
                PerformanceProfilingFileStore(applicationContext).isProfilingSessionInProgress()
            if (incomplete || inProgress) {
                binding.root.postDelayed(this, 1_000L)
            }
        }
    }
    private val miningServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            miningService = (service as MiningForegroundService.LocalBinder).getService()
            refreshPerformanceProfilingUi()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            miningService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = MiningConfigRepository(applicationContext)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.config_title)

        DeviceTelemetryReader.discoverZones()
        loadConfig()
        binding.configAutoTuningCpuTemp.setOnCheckedChangeListener { _, checked ->
            if (!checked) binding.configPrecisionTuningCpuTemp.isChecked = false
            applyComputeThermalControlsEnabled()
        }
        binding.configAutoTuningGpuTemp.setOnCheckedChangeListener { _, checked ->
            if (!checked) binding.configPrecisionTuningGpuTemp.isChecked = false
            applyComputeThermalControlsEnabled()
        }
        binding.configUseVulkanGlobalQueuePriority.setOnCheckedChangeListener { _, _ ->
            NativeMiner.setVulkanGlobalPriorityRequested(binding.configUseVulkanGlobalQueuePriority.isChecked)
            updateExperimentalPerformanceUi()
        }
        binding.configSliderCores.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configCoresValue.text = "${value.toInt()}"
            applyComputeThermalControlsEnabled()
        })
        binding.configSliderIntensity.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configMaxIntensityValue.text = formatIntensityLabel(value.toInt())
        })
        binding.configSliderStatusInterval.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configStatusIntervalValue.text = "${value.toInt()} ms"
        })
        binding.configSliderThrottleChunkCap.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configThrottleChunkCapValue.text = formatThrottleChunkCapLabel(value.toInt())
        })
        binding.configSliderBatteryTemp.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configBatteryTempValue.text = "${value.toInt()} °C"
        })
        binding.configSliderCpuTemp.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configCpuTempValue.text = "${value.toInt()} °C"
        })
        binding.configSliderGpuTemp.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configGpuTempValue.text = "${value.toInt()} °C"
        })
        binding.configSliderGpuLocalSizeX.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configGpuLocalSizeXValue.text = formatGpuLocalSizeLabel(value.toInt())
        })
        binding.configSliderGpuHashesPerThread.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configGpuHashesPerThreadValue.text = formatGpuHashesPerThreadLabel(value.toInt())
        })
        binding.configSliderGpuHashesPerThread.setLabelFormatter { value ->
            formatGpuHashesPerThreadLabel(value.toInt())
        }
        binding.configSliderGpuChunkNonces.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configGpuChunkNoncesValue.text = formatGpuChunkNoncesLabel(value.toInt())
        })
        binding.configGpuEnabled.setOnCheckedChangeListener { _, _ ->
            updateGpuControls()
            applyComputeThermalControlsEnabled()
        }
        binding.configUnifiedThermalV2.setOnCheckedChangeListener { _, _ ->
            applyComputeThermalControlsEnabled()
        }
        binding.configSliderGpuUtilization.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configGpuUtilizationValue.text = formatIntensityLabel(value.toInt())
        })
        binding.configSliderThreadPriority.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configThreadPriorityValue.text = "${value.toInt()}"
            applyThreadPrioritySliderAppearance(value)
        })
        binding.configSliderAlarmWakeInterval.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            binding.configAlarmWakeIntervalValue.text = formatAlarmWakeIntervalLabel(value.toInt())
        })
        binding.configSliderAlarmWakeInterval.setLabelFormatter { value ->
            formatAlarmWakeIntervalLabel(value.toInt())
        }
        binding.configPartialWakeLock.setOnCheckedChangeListener { _, _ ->
            updateAlarmSliderEnabled()
            updateExactAlarmUi()
        }
        binding.configUseLegacyAlarm.setOnCheckedChangeListener { _, _ ->
            updateExactAlarmUi()
        }
        binding.configSliderAlarmWakeInterval.addOnChangeListener(Slider.OnChangeListener { _, _, _ ->
            updateExactAlarmUi()
        })
        binding.configRequestExactAlarm.setOnClickListener { requestExactAlarmPermission() }
        binding.configSave.setOnClickListener { saveConfig() }
        binding.configSaveFloating.setOnClickListener { saveConfig() }
        binding.configResetCounters.setOnClickListener { showResetCountersDialog() }
        binding.configRequestBatteryExemption.setOnClickListener { requestBatteryExemption() }
        binding.configOpenBatteryOptimizationSettings.setOnClickListener { openBatteryOptimizationSettings() }
        binding.configOpenDeveloperOptionsStayAwake.setOnClickListener { openDeveloperOptionsForStayAwake() }
        binding.configRunThermalCalibration.setOnClickListener { confirmAndRunThermalCalibration() }
        binding.configRunPerformanceProfiling.setOnClickListener { onProfilingPrimaryButtonClick() }
        binding.configDiscardPerformanceProfiling.setOnClickListener { confirmDiscardProfiling() }
        binding.configApplyPerformanceProfiling.setOnClickListener { showProfilingApplyDialog() }
        binding.configSummaryPerformanceProfiling.setOnClickListener { showProfilingSummaryDialog() }
        binding.configResetProfilingBaseline.setOnClickListener { confirmResetProfilingBaseline() }
        binding.configProfilingPhaseToggle.setOnClickListener {
            profilingConfigDetailsVisible = !profilingConfigDetailsVisible
            refreshPerformanceProfilingUi()
        }
        binding.configProfilingAdvancedToggle.setOnClickListener {
            profilingAdvancedSectionVisible = !profilingAdvancedSectionVisible
            refreshPerformanceProfilingUi()
        }
        updateFloatingButtonVisibility()
        binding.configScroll.viewTreeObserver.addOnGlobalLayoutListener {
            updateFloatingButtonVisibility()
        }
        binding.configScroll.setOnScrollChangeListener { _, _, _, _, _ ->
            updateFloatingButtonVisibility()
        }
    }

    private fun updateFloatingButtonVisibility() {
        val rect = Rect()
        val inFlowVisible = binding.configSave.getLocalVisibleRect(rect)
        binding.configSaveFloating.visibility = if (inFlowVisible) View.GONE else View.VISIBLE
    }

    private fun updateAlarmSliderEnabled() {
        val enabled = binding.configPartialWakeLock.isChecked
        binding.configSliderAlarmWakeInterval.isEnabled = enabled
        binding.configAlarmWakeIntervalValue.isEnabled = enabled
        binding.configAlarmWakeIntervalLabel.isEnabled = enabled
        binding.configUseLegacyAlarm.isEnabled = enabled
    }

    override fun onResume() {
        super.onResume()
        updateExactAlarmUi()
        bindService(
            Intent(this, MiningForegroundService::class.java),
            miningServiceConnection,
            Context.BIND_AUTO_CREATE,
        )
        refreshPerformanceProfilingUi()
        binding.root.removeCallbacks(profilingUiRefreshRunnable)
        binding.root.post(profilingUiRefreshRunnable)
    }

    override fun onPause() {
        binding.root.removeCallbacks(profilingUiRefreshRunnable)
        try {
            unbindService(miningServiceConnection)
        } catch (_: IllegalArgumentException) {
        }
        miningService = null
        super.onPause()
    }

    private fun needsExactAlarmForWakeConfig(): Boolean {
        if (!binding.configPartialWakeLock.isChecked) return false
        if (binding.configUseLegacyAlarm.isChecked) return false
        return binding.configSliderAlarmWakeInterval.value.toInt() > 0
    }

    private fun updateExactAlarmUi() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !needsExactAlarmForWakeConfig()) {
            binding.configExactAlarmHint.visibility = View.GONE
            binding.configRequestExactAlarm.visibility = View.GONE
            return
        }
        binding.configExactAlarmHint.visibility = View.VISIBLE
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val allowed = AlarmScheduleHelper.canScheduleExactAlarms(alarmManager)
        binding.configRequestExactAlarm.visibility = if (allowed) View.GONE else View.VISIBLE
    }

    private fun requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (AlarmScheduleHelper.canScheduleExactAlarms(alarmManager)) {
            Toast.makeText(this, R.string.config_exact_alarm_already_allowed, Toast.LENGTH_SHORT).show()
            updateExactAlarmUi()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).setData(Uri.parse("package:$packageName")),
            )
        } catch (e: Exception) {
            AppLog.e("Config") { "requestExactAlarm: ${e.message}" }
            Toast.makeText(this, R.string.config_request_exact_alarm, Toast.LENGTH_LONG).show()
        }
    }

    private fun formatGpuLocalSizeLabel(localSizeX: Int): String =
        getString(R.string.config_gpu_local_size_x_value, localSizeX)

    private fun formatGpuHashesPerThreadLabel(sliderIndex: Int): String =
        getString(
            R.string.config_gpu_hashes_per_thread_value,
            MiningConfig.gpuHashesPerThreadFromSliderIndex(sliderIndex),
        )

    private fun deviceMaxGpuLocalSizeX(): Int = GpuCapabilities.maxLocalSizeX()

    private fun applyComputeThermalControlsEnabled() {
        val cpuOk = DeviceTelemetryReader.hasCpuThermalControl()
        val gpuOk = DeviceTelemetryReader.hasGpuThermalControl()
        fun setBlockEnabled(
            enabled: Boolean,
            vararg views: View,
        ) {
            val alpha = if (enabled) 1f else 0.45f
            for (v in views) {
                v.isEnabled = enabled
                v.alpha = alpha
            }
        }

        val cpuAuto = binding.configAutoTuningCpuTemp.isChecked
        val gpuAuto = binding.configAutoTuningGpuTemp.isChecked
        setBlockEnabled(
            cpuOk,
            binding.configCpuTempSectionLabel,
            binding.configSliderCpuTemp,
            binding.configCpuTempValue,
            binding.configAutoTuningCpuTemp,
        )
        setBlockEnabled(
            cpuOk && cpuAuto,
            binding.configPrecisionTuningCpuTemp,
        )
        setBlockEnabled(
            gpuOk,
            binding.configGpuTempSectionLabel,
            binding.configSliderGpuTemp,
            binding.configGpuTempValue,
            binding.configAutoTuningGpuTemp,
        )
        setBlockEnabled(
            gpuOk && gpuAuto,
            binding.configPrecisionTuningGpuTemp,
        )
        setBlockEnabled(
            cpuOk || gpuOk,
            binding.configUnifiedThermalV2,
            binding.configUnifiedThermalV2Summary,
        )
        applyUnifiedThermalV2Gate(cpuOk, gpuOk, cpuAuto, gpuAuto)
        applyPrecisionPackageBiasGate()
        binding.configComputeTempUnavailable.visibility =
            if (cpuOk || gpuOk) View.GONE else View.VISIBLE
        setBlockEnabled(
            cpuOk || gpuOk,
            binding.configThermalCalibrationDescription,
            binding.configRunThermalCalibration,
        )
    }

    private fun isDualMiningUi(): Boolean {
        val cores = binding.configSliderCores.value.toInt()
        return cores > 0 && binding.configGpuEnabled.isChecked
    }

    private fun unifiedThermalV2PrerequisitesMetUi(cpuOk: Boolean, gpuOk: Boolean, cpuAuto: Boolean, gpuAuto: Boolean): Boolean {
        if (!cpuOk && !gpuOk) return false
        val cores = binding.configSliderCores.value.toInt()
        val gpuOn = binding.configGpuEnabled.isChecked
        return if (cores > 0 && gpuOn) {
            cpuAuto && gpuAuto
        } else {
            when {
                cores > 0 -> cpuOk && cpuAuto
                gpuOn -> gpuOk && gpuAuto
                else -> true
            }
        }
    }

    private fun applyPrecisionPackageBiasGate() {
        val vulkanAvailable = GpuCapabilities.isVulkanAvailable()
        val gpuOn = binding.configGpuEnabled.isChecked
        val dualMining = isDualMiningUi()
        val v2On = binding.configUnifiedThermalV2.isChecked
        val canUse = vulkanAvailable && gpuOn && dualMining && !v2On
        val switch = binding.configPrecisionPackageBias
        if (!canUse && switch.isChecked) {
            switch.isChecked = false
        }
        val alpha = if (canUse) 1f else 0.45f
        switch.isEnabled = canUse
        switch.alpha = alpha
        binding.configPrecisionPackageBiasSummary.alpha = 1f
        val hint = binding.configPrecisionPackageBiasGateHint
        when {
            canUse -> hint.visibility = View.GONE
            v2On -> {
                hint.visibility = View.VISIBLE
                hint.text = getString(R.string.config_precision_package_bias_gate_v2)
            }
            !vulkanAvailable || !gpuOn || !dualMining -> {
                hint.visibility = View.VISIBLE
                hint.text = getString(R.string.config_precision_package_bias_gate_no_gpu)
            }
            else -> hint.visibility = View.GONE
        }
    }

    private fun applyUnifiedThermalV2Gate(cpuOk: Boolean, gpuOk: Boolean, cpuAuto: Boolean, gpuAuto: Boolean) {
        val sysfsOk = cpuOk || gpuOk
        val prereqMet = unifiedThermalV2PrerequisitesMetUi(cpuOk, gpuOk, cpuAuto, gpuAuto)
        val switch = binding.configUnifiedThermalV2
        if (!prereqMet && switch.isChecked) {
            switch.isChecked = false
        }
        val enabled = sysfsOk && prereqMet
        val alpha = if (enabled) 1f else 0.45f
        switch.isEnabled = enabled
        switch.alpha = alpha
        binding.configUnifiedThermalV2Summary.isEnabled = sysfsOk
        binding.configUnifiedThermalV2Summary.alpha = if (sysfsOk) 1f else 0.45f
        val hint = binding.configUnifiedThermalV2GateHint
        if (sysfsOk && !prereqMet) {
            hint.visibility = View.VISIBLE
            hint.text = if (isDualMiningUi()) {
                getString(R.string.config_unified_thermal_v2_gate_dual)
            } else {
                getString(R.string.config_unified_thermal_v2_gate_single)
            }
        } else {
            hint.visibility = View.GONE
        }
    }

    private fun confirmAndRunThermalCalibration() {
        AlertDialog.Builder(this)
            .setTitle(R.string.thermal_calibration_confirm_title)
            .setMessage(R.string.thermal_calibration_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                MiningForegroundService.startThermalCalibration(applicationContext)
                startActivity(Intent(this, com.btcminer.android.MainActivity::class.java))
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateExperimentalPerformanceUi() {
        val adpfAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        binding.configUseAdpfPerformanceHints.isEnabled = adpfAvailable
        binding.configUseAdpfUnavailableHint.visibility =
            if (adpfAvailable) View.GONE else View.VISIBLE
        val vulkanAvailable = GpuCapabilities.isVulkanAvailable()
        binding.configUseVulkanGlobalQueuePriority.isEnabled = vulkanAvailable
        binding.configVulkanGlobalPriorityUnavailableHint.visibility =
            if (vulkanAvailable) View.GONE else View.VISIBLE
        val requested = binding.configUseVulkanGlobalQueuePriority.isChecked
        val probe = GpuCapabilities.probeGlobalPriority()
        binding.configVulkanGlobalPriorityStatus.text =
            GpuCapabilities.formatGlobalPriorityStatusLine(probe, requested)
    }

    private fun updateGpuControls() {
        val vulkanAvailable = GpuCapabilities.isVulkanAvailable()
        val gpuOn = binding.configGpuEnabled.isChecked
        binding.configSliderGpuLocalSizeX.isEnabled = vulkanAvailable && gpuOn
        binding.configGpuLocalSizeXValue.isEnabled = vulkanAvailable && gpuOn
        binding.configSliderGpuHashesPerThread.isEnabled = vulkanAvailable && gpuOn
        binding.configGpuHashesPerThreadValue.isEnabled = vulkanAvailable && gpuOn
        binding.configSliderGpuChunkNonces.isEnabled = vulkanAvailable && gpuOn
        binding.configGpuChunkNoncesValue.isEnabled = vulkanAvailable && gpuOn
        binding.configGpuVulkanUnavailable.visibility = if (vulkanAvailable) View.GONE else View.VISIBLE

        val maxLs = deviceMaxGpuLocalSizeX()
        binding.configSliderGpuLocalSizeX.valueFrom = MiningConfig.GPU_LOCAL_SIZE_X_MIN.toFloat()
        binding.configSliderGpuLocalSizeX.valueTo = maxLs.toFloat()
        binding.configSliderGpuLocalSizeX.stepSize = MiningConfig.GPU_LOCAL_SIZE_X_STEP.toFloat()
        val current = binding.configSliderGpuLocalSizeX.value.toInt()
        val clamped = MiningConfig.clampGpuLocalSizeX(current, maxLs)
        if (current != clamped) {
            binding.configSliderGpuLocalSizeX.value = clamped.toFloat()
        }
        binding.configGpuLocalSizeXValue.text = formatGpuLocalSizeLabel(clamped)

        binding.configSliderGpuHashesPerThread.valueFrom = 0f
        binding.configSliderGpuHashesPerThread.valueTo = (MiningConfig.GPU_HASHES_PER_THREAD_OPTIONS.size - 1).toFloat()
        binding.configSliderGpuHashesPerThread.stepSize = 1f
        val hashesIndex = binding.configSliderGpuHashesPerThread.value.toInt()
            .coerceIn(0, MiningConfig.GPU_HASHES_PER_THREAD_OPTIONS.lastIndex)
        binding.configSliderGpuHashesPerThread.value = hashesIndex.toFloat()
        binding.configGpuHashesPerThreadValue.text = formatGpuHashesPerThreadLabel(hashesIndex)

        applyPrecisionPackageBiasGate()

        val (deviceName, driverName) = GpuLocalSizeHints.parseVulkanGpuInfo(GpuCapabilities.vulkanGpuInfo())
        val hint = GpuLocalSizeHints.vendorHint(deviceName, driverName)
        val maxLine = getString(R.string.config_gpu_local_size_max, maxLs)
        val hintText = listOf(maxLine, hint).filter { it.isNotBlank() }.joinToString("\n")
        binding.configGpuLocalSizeHint.text = hintText
        binding.configGpuLocalSizeHint.visibility =
            if (hintText.isNotBlank() && vulkanAvailable) View.VISIBLE else View.GONE
    }

    private fun formatIntensityLabel(percent: Int): String =
        "${percent}% (${NumberFormatUtils.formatDurationMmSs(MiningConfig.intensityDelayMs(percent))})"

    private fun formatThrottleChunkCapLabel(choiceIndex: Int): String {
        val idx = choiceIndex.coerceIn(0, MiningConfig.THROTTLE_CHUNK_CAP_SEC_CHOICES.size - 1)
        val sec = MiningConfig.THROTTLE_CHUNK_CAP_SEC_CHOICES[idx]
        return getString(R.string.config_throttle_chunk_cap_value, sec)
    }

    private fun formatGpuChunkNoncesLabel(choiceIndex: Int): String {
        val idx = choiceIndex.coerceIn(0, MiningConfig.GPU_CHUNK_NONCES_CHOICES.size - 1)
        val nonces = MiningConfig.GPU_CHUNK_NONCES_CHOICES[idx]
        val label = when (nonces) {
            MiningConfig.GPU_CHUNK_NONCES_DEFAULT -> getString(R.string.config_gpu_chunk_tick_2m)
            1L * 1024 * 1024 -> getString(R.string.config_gpu_chunk_tick_1m)
            512L * 1024 -> getString(R.string.config_gpu_chunk_tick_512k)
            256L * 1024 -> getString(R.string.config_gpu_chunk_tick_256k)
            else -> nonces.toString()
        }
        return getString(R.string.config_gpu_chunk_nonces_value, label)
    }

    private fun formatAlarmWakeIntervalLabel(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        if (s == 0) return "0 s (off)"
        val minutesExact = s / 60.0
        val minutesText = if (s % 60 == 0) {
            (s / 60).toString()
        } else {
            String.format(Locale.US, "%.1f", minutesExact)
        }
        return "$s s ($minutesText min)"
    }

    private fun requestBatteryExemption() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, getString(R.string.config_battery_already_exempt), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))
            )
        } catch (e: SecurityException) {
            openBatteryOptimizationSettings()
        }
    }

    private fun openBatteryOptimizationSettings() {
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /** Opens system Developer options; user enables Stay awake while charging manually. */
    private fun openDeveloperOptionsForStayAwake() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            Toast.makeText(this, R.string.config_stay_awake_toast, Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
            Toast.makeText(this, R.string.config_developer_options_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun applyThreadPrioritySliderAppearance(value: Float) {
        val v = value.coerceIn(MiningConfig.MINING_THREAD_PRIORITY_MIN.toFloat(), MiningConfig.MINING_THREAD_PRIORITY_MAX.toFloat())
        val ratio = (v / MiningConfig.MINING_THREAD_PRIORITY_MIN.toFloat()).coerceIn(0f, 1f)
        val dimColor = ContextCompat.getColor(this, R.color.slider_priority_track_low)
        val brightColor = ContextCompat.getColor(this, R.color.slider_priority_track_high)
        val blendedColor = ColorUtils.blendARGB(dimColor, brightColor, ratio)
        binding.configSliderThreadPriority.setTrackActiveTintList(ColorStateList.valueOf(blendedColor))
        val heightDp = 4f + ratio * 8f
        val heightPx = (heightDp * resources.displayMetrics.density).toInt().coerceAtLeast(0)
        binding.configSliderThreadPriority.setTrackHeight(heightPx)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun showResetCountersDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.reset_counters_dialog_title)
            .setMessage(R.string.reset_counters_dialog_message)
            .setPositiveButton(R.string.reset_counters_yes) { _, _ ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        (binder as? MiningForegroundService.LocalBinder)?.getService()?.resetAllCounters()
                        try { unbindService(this) } catch (_: Exception) { }
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {}
                }
                bindService(
                    Intent(this, MiningForegroundService::class.java),
                    conn,
                    Context.BIND_AUTO_CREATE
                )
            }
            .setNegativeButton(R.string.reset_counters_no) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun loadConfig() {
        val c = repository.getConfig()
        NativeMiner.setVulkanGlobalPriorityRequested(c.useVulkanGlobalQueuePriority)
        binding.configStratumUrl.editText?.setText(c.stratumUrl)
        binding.configStratumPort.editText?.setText(if (c.stratumPort > 0) c.stratumPort.toString() else "")
        binding.configStratumUser.editText?.setText(c.stratumUser)
        binding.configStratumPass.editText?.setText(c.stratumPass)
        binding.configBitcoinAddress.editText?.setText(c.bitcoinAddress)
        binding.configLightningAddress.editText?.setText(c.lightningAddress)
        binding.configWorkerName.editText?.setText(c.workerName)
        binding.configPartialWakeLock.isChecked = c.usePartialWakeLock
        binding.configProfilingKeepScreenOn.isChecked = c.profilingKeepScreenOn
        binding.configUseLegacyAlarm.isChecked = c.useLegacyAlarm
        val alarmSec = c.alarmWakeIntervalSec.coerceIn(MiningConfig.ALARM_WAKE_INTERVAL_SEC_MIN, MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX)
        binding.configSliderAlarmWakeInterval.valueFrom = MiningConfig.ALARM_WAKE_INTERVAL_SEC_MIN.toFloat()
        binding.configSliderAlarmWakeInterval.valueTo = MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX.toFloat()
        binding.configSliderAlarmWakeInterval.stepSize = 1f
        binding.configSliderAlarmWakeInterval.value = alarmSec.toFloat()
        binding.configAlarmWakeIntervalValue.text = formatAlarmWakeIntervalLabel(alarmSec)
        updateAlarmSliderEnabled()
        updateExactAlarmUi()
        val threadPriority = c.miningThreadPriority.coerceIn(MiningConfig.MINING_THREAD_PRIORITY_MIN, MiningConfig.MINING_THREAD_PRIORITY_MAX)
        binding.configSliderThreadPriority.value = threadPriority.toFloat()
        binding.configThreadPriorityValue.text = "$threadPriority"
        applyThreadPrioritySliderAppearance(threadPriority.toFloat())
        binding.configUseAdpfPerformanceHints.isChecked = c.useAdpfPerformanceHints
        binding.configUseVulkanGlobalQueuePriority.isChecked = c.useVulkanGlobalQueuePriority
        binding.configWifiOnly.isChecked = c.wifiOnly
        binding.configMineOnlyWhenCharging.isChecked = c.mineOnlyWhenCharging
        binding.configBatteryTempFahrenheit.isChecked = c.batteryTempFahrenheit
        val batteryTempC = c.maxBatteryTempC.coerceIn(20, MiningConfig.MAX_BATTERY_TEMP_C)
        binding.configSliderBatteryTemp.value = batteryTempC.toFloat()
        binding.configBatteryTempValue.text = "$batteryTempC °C"
        binding.configAutoTuningBatteryTemp.isChecked = c.autoTuningByBatteryTemp
        binding.configSliderCpuTemp.valueFrom = MiningConfig.COMPUTE_TEMP_SLIDER_MIN.toFloat()
        binding.configSliderCpuTemp.valueTo = MiningConfig.COMPUTE_TEMP_SLIDER_MAX.toFloat()
        binding.configSliderGpuTemp.valueFrom = MiningConfig.COMPUTE_TEMP_SLIDER_MIN.toFloat()
        binding.configSliderGpuTemp.valueTo = MiningConfig.COMPUTE_TEMP_SLIDER_MAX.toFloat()
        val cpuTempC = MiningConfig.clampComputeTempC(c.maxCpuTempC)
        binding.configSliderCpuTemp.value = cpuTempC.toFloat()
        binding.configCpuTempValue.text = "$cpuTempC °C"
        binding.configAutoTuningCpuTemp.isChecked = c.autoTuningByCpuTemp
        binding.configPrecisionTuningCpuTemp.isChecked = c.precisionTuningByCpuTemp
        val gpuTempC = MiningConfig.clampComputeTempC(c.maxGpuTempC)
        binding.configSliderGpuTemp.value = gpuTempC.toFloat()
        binding.configGpuTempValue.text = "$gpuTempC °C"
        binding.configAutoTuningGpuTemp.isChecked = c.autoTuningByGpuTemp
        binding.configPrecisionTuningGpuTemp.isChecked = c.precisionTuningByGpuTemp
        binding.configPrecisionPackageBias.isChecked = c.precisionPackageBiasEnabled
        binding.configUnifiedThermalV2.isChecked = c.unifiedThermalControlV2
        binding.configSliderThrottleChunkCap.valueFrom = 0f
        binding.configSliderThrottleChunkCap.valueTo =
            (MiningConfig.THROTTLE_CHUNK_CAP_SEC_CHOICES.size - 1).toFloat()
        binding.configSliderThrottleChunkCap.stepSize = 1f
        binding.configSliderThrottleChunkCap.value = c.throttleChunkCapChoiceIndex().toFloat()
        binding.configThrottleChunkCapValue.text = formatThrottleChunkCapLabel(c.throttleChunkCapChoiceIndex())
        applyComputeThermalControlsEnabled()
        val maxCores = Runtime.getRuntime().availableProcessors()
        binding.configSliderCores.valueFrom = 0f
        binding.configSliderCores.valueTo = maxCores.toFloat()
        val cores = c.maxWorkerThreads.coerceIn(0, maxCores)
        binding.configSliderCores.value = cores.toFloat()
        binding.configCoresValue.text = "$cores"
        binding.configSliderIntensity.value = c.maxIntensityPercent.toFloat()
        binding.configMaxIntensityValue.text = formatIntensityLabel(c.maxIntensityPercent)
        binding.configGpuEnabled.isChecked = c.gpuEnabled
        val maxLs = deviceMaxGpuLocalSizeX()
        binding.configSliderGpuLocalSizeX.valueFrom = MiningConfig.GPU_LOCAL_SIZE_X_MIN.toFloat()
        binding.configSliderGpuLocalSizeX.valueTo = maxLs.toFloat()
        binding.configSliderGpuLocalSizeX.stepSize = MiningConfig.GPU_LOCAL_SIZE_X_STEP.toFloat()
        val localSizeX = c.clampedGpuLocalSizeX(maxLs)
        binding.configSliderGpuLocalSizeX.value = localSizeX.toFloat()
        binding.configGpuLocalSizeXValue.text = formatGpuLocalSizeLabel(localSizeX)
        val hashesPerThreadIndex = MiningConfig.gpuHashesPerThreadSliderIndex(c.gpuHashesPerThread)
        binding.configSliderGpuHashesPerThread.valueFrom = 0f
        binding.configSliderGpuHashesPerThread.valueTo = (MiningConfig.GPU_HASHES_PER_THREAD_OPTIONS.size - 1).toFloat()
        binding.configSliderGpuHashesPerThread.stepSize = 1f
        binding.configSliderGpuHashesPerThread.value = hashesPerThreadIndex.toFloat()
        binding.configGpuHashesPerThreadValue.text = formatGpuHashesPerThreadLabel(hashesPerThreadIndex)
        updateGpuControls()
        updateExperimentalPerformanceUi()
        binding.configSliderGpuUtilization.value = c.gpuUtilizationPercent.coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX).toFloat()
        binding.configGpuUtilizationValue.text = formatIntensityLabel(c.gpuUtilizationPercent.coerceIn(MiningConfig.GPU_UTILIZATION_MIN, MiningConfig.GPU_UTILIZATION_MAX))
        binding.configSliderGpuChunkNonces.valueFrom = 0f
        binding.configSliderGpuChunkNonces.valueTo = (MiningConfig.GPU_CHUNK_NONCES_CHOICES.size - 1).toFloat()
        binding.configSliderGpuChunkNonces.stepSize = 1f
        binding.configSliderGpuChunkNonces.value = c.gpuChunkChoiceIndex().toFloat()
        binding.configGpuChunkNoncesValue.text = formatGpuChunkNoncesLabel(c.gpuChunkChoiceIndex())
        val statusMs = c.statusUpdateIntervalMs.coerceIn(MiningConfig.STATUS_UPDATE_INTERVAL_MIN, MiningConfig.STATUS_UPDATE_INTERVAL_MAX)
        binding.configSliderStatusInterval.value = statusMs.toFloat()
        binding.configStatusIntervalValue.text = "$statusMs ms"
        applyCpuShaFlavorRadios()
        binding.configRadioGroupCpuSha.check(radioIdForFlavor(c.cpuSha256Flavor))
        binding.configRadioGroupGpuSha.check(radioIdForGpuSha256Mode(c.gpuSha256Mode))
        loadedConfig = c
    }

    private fun radioIdForFlavor(f: CpuSha256Flavor): Int = when (f) {
        CpuSha256Flavor.HW_SHA2_MIDSTATE -> R.id.config_radio_cpu_sha_0
        CpuSha256Flavor.HW_SHA2 -> R.id.config_radio_cpu_sha_1
        CpuSha256Flavor.NEON4_MIDSTATE -> R.id.config_radio_cpu_sha_2
        CpuSha256Flavor.NEON4 -> R.id.config_radio_cpu_sha_3
        CpuSha256Flavor.SCALAR_MIDSTATE -> R.id.config_radio_cpu_sha_4
        CpuSha256Flavor.SCALAR -> R.id.config_radio_cpu_sha_5
    }

    private fun flavorForCheckedRadio(): CpuSha256Flavor = when (binding.configRadioGroupCpuSha.checkedRadioButtonId) {
        R.id.config_radio_cpu_sha_0 -> CpuSha256Flavor.HW_SHA2_MIDSTATE
        R.id.config_radio_cpu_sha_1 -> CpuSha256Flavor.HW_SHA2
        R.id.config_radio_cpu_sha_2 -> CpuSha256Flavor.NEON4_MIDSTATE
        R.id.config_radio_cpu_sha_3 -> CpuSha256Flavor.NEON4
        R.id.config_radio_cpu_sha_4 -> CpuSha256Flavor.SCALAR_MIDSTATE
        R.id.config_radio_cpu_sha_5 -> CpuSha256Flavor.SCALAR
        else -> CpuSha256Flavor.SCALAR
    }

    private fun radioIdForGpuSha256Mode(mode: GpuSha256Mode): Int = when (mode) {
        GpuSha256Mode.GPU_MIDSTATE -> R.id.config_radio_gpu_sha_mid
        GpuSha256Mode.GPU_UVEC2_MIDSTATE -> R.id.config_radio_gpu_sha_uvec2_mid
        GpuSha256Mode.GPU_UVEC4_MIDSTATE -> R.id.config_radio_gpu_sha_uvec4_mid
        GpuSha256Mode.GPU_FULL -> R.id.config_radio_gpu_sha_full
    }

    private fun gpuSha256ModeForCheckedRadio(): GpuSha256Mode = when (binding.configRadioGroupGpuSha.checkedRadioButtonId) {
        R.id.config_radio_gpu_sha_mid -> GpuSha256Mode.GPU_MIDSTATE
        R.id.config_radio_gpu_sha_uvec2_mid -> GpuSha256Mode.GPU_UVEC2_MIDSTATE
        R.id.config_radio_gpu_sha_uvec4_mid -> GpuSha256Mode.GPU_UVEC4_MIDSTATE
        R.id.config_radio_gpu_sha_full -> GpuSha256Mode.GPU_FULL
        else -> GpuSha256Mode.GPU_FULL
    }

    private fun applyCpuShaFlavorRadios() {
        val caps = CpuShaCapabilities
        val suffix = getString(R.string.config_cpu_sha_unsupported_suffix)
        fun applyRb(rb: com.google.android.material.radiobutton.MaterialRadioButton, flavor: CpuSha256Flavor, label: String) {
            val ok = caps.isSelectable(flavor)
            rb.isEnabled = ok
            rb.isClickable = ok
            rb.alpha = if (ok) 1f else 0.55f
            rb.text = if (ok) label else label + suffix
        }
        applyRb(binding.configRadioCpuSha0, CpuSha256Flavor.HW_SHA2_MIDSTATE, getString(R.string.config_cpu_sha_hw_mid))
        applyRb(binding.configRadioCpuSha1, CpuSha256Flavor.HW_SHA2, getString(R.string.config_cpu_sha_hw))
        applyRb(binding.configRadioCpuSha2, CpuSha256Flavor.NEON4_MIDSTATE, getString(R.string.config_cpu_sha_neon_mid))
        applyRb(binding.configRadioCpuSha3, CpuSha256Flavor.NEON4, getString(R.string.config_cpu_sha_neon))
        applyRb(binding.configRadioCpuSha4, CpuSha256Flavor.SCALAR_MIDSTATE, getString(R.string.config_cpu_sha_scalar_mid))
        applyRb(binding.configRadioCpuSha5, CpuSha256Flavor.SCALAR, getString(R.string.config_cpu_sha_scalar))
    }

    private fun saveConfig() {
        val profilingStore = PerformanceProfilingFileStore(applicationContext)
        if (miningService?.isProfilingSessionInProgress() == true) {
            Toast.makeText(this, R.string.performance_profiling_in_progress_save, Toast.LENGTH_LONG).show()
            return
        }
        val stratumUrlRaw = binding.configStratumUrl.editText?.text?.toString()?.trim() ?: ""
        val port = binding.configStratumPort.editText?.text?.toString()?.toIntOrNull() ?: MiningConfig.DEFAULT_STRATUM_PORT
        val portCoerced = port.coerceIn(1, 65535)
        val useTls = StratumPinCapture.indicatesTls(stratumUrlRaw, portCoerced)
        val pinThisPoolChecked = binding.configPinThisPool.isChecked

        val requestedFlavor = flavorForCheckedRadio()
        val cpuShaFlavor =
            if (CpuShaCapabilities.isSelectable(requestedFlavor)) requestedFlavor
            else CpuShaCapabilities.coerceToSupported(requestedFlavor)

        val gpuSha256Mode = gpuSha256ModeForCheckedRadio()

        val coresForSave = binding.configSliderCores.value.toInt().coerceIn(
            0,
            Runtime.getRuntime().availableProcessors(),
        )
        val gpuEnabledForSave = binding.configGpuEnabled.isChecked
        val cpuAutoForSave = binding.configAutoTuningCpuTemp.isChecked
        val gpuAutoForSave = binding.configAutoTuningGpuTemp.isChecked
        val unifiedV2ForSave = binding.configUnifiedThermalV2.isChecked
        if (unifiedV2ForSave && coresForSave > 0 && gpuEnabledForSave && !(cpuAutoForSave && gpuAutoForSave)) {
            Toast.makeText(this, R.string.config_unified_thermal_v2_save_blocked, Toast.LENGTH_LONG).show()
            return
        }

        val config = MiningConfig(
            stratumUrl = MiningConfig.sanitize(stratumUrlRaw, MiningConfig.MAX_STRATUM_URL_LEN),
            stratumPort = portCoerced,
            stratumUser = MiningConfig.sanitize(binding.configStratumUser.editText?.text?.toString()?.trim() ?: "", MiningConfig.MAX_STRATUM_USER_LEN),
            stratumPass = MiningConfig.sanitize(binding.configStratumPass.editText?.text?.toString() ?: "", MiningConfig.MAX_STRATUM_PASS_LEN),
            bitcoinAddress = MiningConfig.sanitize(binding.configBitcoinAddress.editText?.text?.toString()?.trim() ?: "", MiningConfig.MAX_BITCOIN_ADDRESS_LEN),
            lightningAddress = MiningConfig.sanitize(binding.configLightningAddress.editText?.text?.toString()?.trim() ?: "", MiningConfig.MAX_LIGHTNING_ADDRESS_LEN),
            workerName = MiningConfig.sanitize(binding.configWorkerName.editText?.text?.toString()?.trim() ?: "", MiningConfig.MAX_WORKER_NAME_LEN),
            usePartialWakeLock = binding.configPartialWakeLock.isChecked,
            profilingKeepScreenOn = binding.configProfilingKeepScreenOn.isChecked,
            useLegacyAlarm = binding.configUseLegacyAlarm.isChecked,
            miningThreadPriority = binding.configSliderThreadPriority.value.toInt().coerceIn(
                MiningConfig.MINING_THREAD_PRIORITY_MIN,
                MiningConfig.MINING_THREAD_PRIORITY_MAX
            ),
            useAdpfPerformanceHints = binding.configUseAdpfPerformanceHints.isChecked,
            useVulkanGlobalQueuePriority = binding.configUseVulkanGlobalQueuePriority.isChecked,
            alarmWakeIntervalSec = binding.configSliderAlarmWakeInterval.value.toInt().coerceIn(
                MiningConfig.ALARM_WAKE_INTERVAL_SEC_MIN,
                MiningConfig.ALARM_WAKE_INTERVAL_SEC_MAX
            ),
            wifiOnly = binding.configWifiOnly.isChecked,
            mineOnlyWhenCharging = binding.configMineOnlyWhenCharging.isChecked,
            batteryTempFahrenheit = binding.configBatteryTempFahrenheit.isChecked,
            maxBatteryTempC = binding.configSliderBatteryTemp.value.toInt().coerceIn(1, MiningConfig.MAX_BATTERY_TEMP_C),
            autoTuningByBatteryTemp = binding.configAutoTuningBatteryTemp.isChecked,
            maxCpuTempC = MiningConfig.clampComputeTempC(binding.configSliderCpuTemp.value.toInt()),
            maxGpuTempC = MiningConfig.clampComputeTempC(binding.configSliderGpuTemp.value.toInt()),
            autoTuningByCpuTemp = binding.configAutoTuningCpuTemp.isChecked,
            autoTuningByGpuTemp = binding.configAutoTuningGpuTemp.isChecked,
            precisionTuningByCpuTemp = binding.configAutoTuningCpuTemp.isChecked &&
                binding.configPrecisionTuningCpuTemp.isChecked,
            precisionTuningByGpuTemp = binding.configAutoTuningGpuTemp.isChecked &&
                binding.configPrecisionTuningGpuTemp.isChecked,
            precisionPackageBiasEnabled = binding.configPrecisionPackageBias.isEnabled &&
                binding.configPrecisionPackageBias.isChecked,
            unifiedThermalControlV2 = unifiedV2ForSave,
            throttleChunkCapSec = MiningConfig.THROTTLE_CHUNK_CAP_SEC_CHOICES[
                binding.configSliderThrottleChunkCap.value.toInt().coerceIn(
                    0,
                    MiningConfig.THROTTLE_CHUNK_CAP_SEC_CHOICES.size - 1,
                )
            ],
            maxIntensityPercent = binding.configSliderIntensity.value.toInt().coerceIn(
                MiningConfig.MAX_INTENSITY_MIN,
                MiningConfig.MAX_INTENSITY_MAX
            ),
            maxWorkerThreads = binding.configSliderCores.value.toInt().coerceIn(
                0,
                Runtime.getRuntime().availableProcessors(),
            ),
            statusUpdateIntervalMs = binding.configSliderStatusInterval.value.toInt().coerceIn(
                MiningConfig.STATUS_UPDATE_INTERVAL_MIN,
                MiningConfig.STATUS_UPDATE_INTERVAL_MAX
            ),
            gpuEnabled = binding.configGpuEnabled.isChecked,
            gpuLocalSizeX = MiningConfig.clampGpuLocalSizeX(
                binding.configSliderGpuLocalSizeX.value.toInt(),
                deviceMaxGpuLocalSizeX(),
            ),
            gpuHashesPerThread = MiningConfig.gpuHashesPerThreadFromSliderIndex(
                binding.configSliderGpuHashesPerThread.value.toInt(),
            ),
            gpuUtilizationPercent = binding.configSliderGpuUtilization.value.toInt().coerceIn(
                MiningConfig.GPU_UTILIZATION_MIN,
                MiningConfig.GPU_UTILIZATION_MAX,
            ),
            gpuChunkNonces = MiningConfig.gpuChunkNoncesFromChoiceIndex(
                binding.configSliderGpuChunkNonces.value.toInt().coerceIn(
                    0,
                    MiningConfig.GPU_CHUNK_NONCES_CHOICES.size - 1,
                ),
            ),
            cpuSha256Flavor = cpuShaFlavor,
            gpuSha256Mode = gpuSha256Mode,
        )

        if (config.bitcoinAddress.isNotBlank() && !BitcoinAddressValidator.isValidAddress(config.bitcoinAddress)) {
            Toast.makeText(this, R.string.config_invalid_bitcoin_address, Toast.LENGTH_LONG).show()
            return
        }
        val stratumPayout = BitcoinAddressValidator.stratumPayoutAddressCandidate(config.stratumUser)
        if (stratumPayout != null && !BitcoinAddressValidator.isValidAddress(stratumPayout)) {
            Toast.makeText(this, R.string.config_invalid_stratum_payout_address, Toast.LENGTH_LONG).show()
            return
        }

        if (pinThisPoolChecked && config.stratumUrl.isNotBlank() && useTls) {
            val host = StratumPinCapture.normalizeHost(config.stratumUrl)
            if (host.isBlank()) {
                Toast.makeText(this, R.string.config_could_not_pin_certificate, Toast.LENGTH_LONG).show()
                return
            }
            val progressDialog = AlertDialog.Builder(this)
                .setMessage(R.string.config_pinning_pool_certificate)
                .setCancelable(false)
                .show()
            Thread {
                try {
                    val pin = StratumPinCapture.capturePin(host, config.stratumPort)
                    runOnUiThread {
                        progressDialog.dismiss()
                        repository.saveStratumPin(host, pin)
                        binding.configPinThisPool.isChecked = false
                        repository.saveConfig(config)
                        startService(Intent(this@ConfigActivity, MiningForegroundService::class.java).apply {
                            action = MiningForegroundService.ACTION_RESTART
                        })
                        Toast.makeText(this@ConfigActivity, R.string.config_saved, Toast.LENGTH_SHORT).show()
                        finishAndReturnToMainDashboard()
                    }
                } catch (e: Exception) {
                    val errMsg = e.message
                    AppLog.e("Config") { "Pin certificate failed: $errMsg" }
                    runOnUiThread {
                        progressDialog.dismiss()
                        val toastText = getString(R.string.config_could_not_pin_certificate) + "\n" + (errMsg ?: "Unknown error")
                        Toast.makeText(this@ConfigActivity, toastText, Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
            return
        }

        if (config == loadedConfig) {
            finishAndReturnToMainDashboard()
            return
        }
        repository.saveConfig(config)
        startService(Intent(this, MiningForegroundService::class.java).apply {
            action = MiningForegroundService.ACTION_RESTART
        })
        Toast.makeText(this, R.string.config_saved, Toast.LENGTH_SHORT).show()
        finishAndReturnToMainDashboard()
    }

    private fun profilingFocusFromUi(): PerformanceProfilingFocus = when (binding.configProfilingFocusGroup.checkedRadioButtonId) {
        R.id.config_profiling_focus_gpu -> PerformanceProfilingFocus.GPU
        R.id.config_profiling_focus_both -> PerformanceProfilingFocus.BOTH
        else -> PerformanceProfilingFocus.CPU
    }

    private fun confirmAndRunPerformanceProfiling() {
        val focus = profilingFocusFromUi()
        if (!repository.getConfig().isValidForMining()) {
            Toast.makeText(this, R.string.performance_profiling_need_pool, Toast.LENGTH_LONG).show()
            return
        }
        if (!PerformanceProfilingConfigPolicy.focusIsRunnable(focus, GpuCapabilities.isVulkanAvailable())) {
            Toast.makeText(this, R.string.performance_profiling_need_gpu, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.performance_profiling_confirm_title)
            .setMessage(R.string.performance_profiling_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                MiningForegroundService.startPerformanceProfiling(applicationContext, focus)
                startActivity(Intent(this, com.btcminer.android.MainActivity::class.java))
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun resumePerformanceProfiling() {
        MiningForegroundService.resumePerformanceProfiling(applicationContext)
        startActivity(Intent(this, com.btcminer.android.MainActivity::class.java))
        finish()
    }

    private fun resolveProfilingPrimaryAction(): ProfilingPrimaryAction {
        if (miningService?.isProfilingSessionInProgress() == true) {
            return ProfilingPrimaryAction.STOP
        }
        if (PerformanceProfilingFileStore(applicationContext).hasIncompleteActiveRun()) {
            return ProfilingPrimaryAction.RESUME
        }
        return ProfilingPrimaryAction.START
    }

    private fun onProfilingPrimaryButtonClick() {
        when (resolveProfilingPrimaryAction()) {
            ProfilingPrimaryAction.START -> confirmAndRunPerformanceProfiling()
            ProfilingPrimaryAction.RESUME -> resumePerformanceProfiling()
            ProfilingPrimaryAction.STOP -> confirmStopProfiling()
        }
    }

    private fun confirmStopProfiling() {
        AlertDialog.Builder(this)
            .setTitle(R.string.config_profiling_stop_confirm_title)
            .setMessage(R.string.config_profiling_stop_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                MiningForegroundService.userStopPerformanceProfiling(applicationContext)
                refreshPerformanceProfilingUi()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDiscardProfiling() {
        AlertDialog.Builder(this)
            .setTitle(R.string.config_discard_performance_profiling)
            .setMessage(R.string.performance_profiling_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val store = PerformanceProfilingFileStore(applicationContext)
                val bundleId = store.activeBundleId()
                if (bundleId != null) {
                    store.discardActiveRun(bundleId)
                }
                MiningForegroundService.discardPerformanceProfiling(applicationContext, bundleId)
                refreshPerformanceProfilingUi()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmResetProfilingBaseline() {
        AlertDialog.Builder(this)
            .setTitle(R.string.config_reset_profiling_baseline)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                PerformanceProfilingBaselineStore(applicationContext).reset()
                Toast.makeText(this, R.string.config_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showProfilingApplyDialog() {
        PerformanceProfilingApplyPrompt.showIfReady(
            context = this,
            configRepository = repository,
            requirePendingFlag = false,
        ) ?: Toast.makeText(this, R.string.performance_profiling_apply_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun showProfilingSummaryDialog() {
        val store = PerformanceProfilingFileStore(applicationContext)
        val live = store.loadActiveState()
        val ui = miningService?.getPerformanceProfilingUiState()
        val summary = if (live != null && live.status != PerformanceProfilingRunStatus.COMPLETE) {
            store.buildLiveSummary(live)
        } else {
            store.loadLatestSummary()
        }
        if (summary == null) {
            Toast.makeText(this, R.string.performance_profiling_nothing_to_resume, Toast.LENGTH_SHORT).show()
            return
        }
        val waitDetail = ui?.waitDetail.orEmpty()
        val cooldownTicker = ui?.cooldownTicker.orEmpty()
        val phaseTelemetry = ui?.phaseTelemetry.orEmpty()
        val message = buildString {
            append(summary.notes).append("\n\n")
            summary.bestValidCpuTrial?.let { append("CPU: ").append(it.label).append("\n") }
            summary.bestValidCpu?.let { append("  ").append("%.0f".format(it.cpuSustainedHs)).append(" H/s\n") }
            summary.bestValidGpuTrial?.let { append("GPU: ").append(it.label).append("\n") }
            summary.bestValidGpu?.let { append("  ").append("%.0f".format(it.gpuSustainedHs)).append(" H/s\n") }
            if (phaseTelemetry.isNotEmpty()) {
                append("\n")
                append(getString(R.string.performance_profiling_summary_phase_telemetry)).append("\n")
                append(phaseTelemetry)
            } else if (cooldownTicker.isNotEmpty()) {
                append("\n")
                append(getString(R.string.performance_profiling_summary_cooldown_ticker)).append("\n")
                append(cooldownTicker)
            } else if (waitDetail.isNotEmpty()) {
                append("\n")
                append(getString(R.string.performance_profiling_summary_waits_header)).append("\n")
                append(waitDetail)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.performance_profiling_summary_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun refreshPerformanceProfilingUi() {
        val store = PerformanceProfilingFileStore(applicationContext)
        val incomplete = store.hasIncompleteActiveRun()
        val poolOk = repository.getConfig().isValidForMining()
        val focusRunnable = PerformanceProfilingConfigPolicy.focusIsRunnable(
            profilingFocusFromUi(),
            GpuCapabilities.isVulkanAvailable(),
        )
        val vulkan = GpuCapabilities.isVulkanAvailable()
        binding.configProfilingFocusGpu.isEnabled = vulkan && !incomplete
        binding.configProfilingFocusBoth.isEnabled = vulkan && !incomplete
        binding.configProfilingFocusCpu.isEnabled = !incomplete
        if (!vulkan) binding.configProfilingFocusCpu.isChecked = true
        val ui = miningService?.getPerformanceProfilingUiState() ?: PerformanceProfilingUiState.HIDDEN
        val active = ui.active || incomplete
        val progressVisible = if (active) View.VISIBLE else View.GONE
        binding.configProfilingCpuLabel.visibility = progressVisible
        binding.configProfilingCpuProgress.visibility = progressVisible
        binding.configProfilingGpuLabel.visibility = progressVisible
        binding.configProfilingGpuProgress.visibility = progressVisible
        binding.configProfilingPhaseToggle.visibility = progressVisible
        val state = store.loadActiveState()
        val cpuPct = ui.cpuProgressPercent ?: state?.cpuProgressPercent()
        val gpuPct = ui.gpuProgressPercent ?: state?.gpuProgressPercent()
        bindProfilingProgressRow(
            binding.configProfilingCpuLabel,
            binding.configProfilingCpuProgress,
            R.string.config_profiling_cpu_progress,
            cpuPct,
        )
        bindProfilingProgressRow(
            binding.configProfilingGpuLabel,
            binding.configProfilingGpuProgress,
            R.string.config_profiling_gpu_progress,
            gpuPct,
        )
        val status = ui.status.takeIf { ui.active } ?: state?.status
        val waitDetail = ui.waitDetail.orEmpty()
        val cooldownTicker = ui.cooldownTicker.orEmpty()
        binding.configProfilingStatus.visibility = progressVisible
        binding.configProfilingStatus.text = status?.let {
            PerformanceProfilingStatusLabels.label(this, it)
        }.orEmpty()
        val stabilizeLine = state?.let {
            PerformanceProfilingSheetContent.formatStabilizeFooter(it, cooldownTicker)
        }
        binding.configProfilingCooldownTicker.text = stabilizeLine.orEmpty()
        binding.configProfilingCooldownTicker.visibility =
            if (
                progressVisible == View.VISIBLE &&
                    !stabilizeLine.isNullOrEmpty() &&
                    !profilingConfigDetailsVisible
            ) {
                View.VISIBLE
            } else {
                View.GONE
            }
        val liveTelemetry =
            miningService != null &&
                miningService?.isProfilingSessionInProgress() == true &&
                ui.phaseTelemetry.isNotBlank()
        if (progressVisible == View.VISIBLE && state != null) {
            binding.configProfilingSheetDetails.text = PerformanceProfilingSheetContent.formatSheetBody(
                context = this,
                runState = state,
                ui = ui,
                miningStatus = if (liveTelemetry) miningService?.getStatus() else null,
                includeLiveTelemetry = liveTelemetry,
                cooldownTickerForDedup = cooldownTicker,
                includePhaseHeader = false,
            )
        } else {
            binding.configProfilingSheetDetails.text = ""
        }
        binding.configProfilingSheetDetails.visibility =
            if (progressVisible == View.VISIBLE && profilingConfigDetailsVisible && state != null) {
                View.VISIBLE
            } else {
                View.GONE
            }
        binding.configProfilingPhaseToggle.text = getString(
            if (profilingConfigDetailsVisible) R.string.config_profiling_hide_phase_detail
            else R.string.config_profiling_show_phase_detail,
        )
        when (resolveProfilingPrimaryAction()) {
            ProfilingPrimaryAction.STOP -> {
                binding.configRunPerformanceProfiling.text =
                    getString(R.string.config_profiling_primary_stop)
                binding.configRunPerformanceProfiling.isEnabled = true
            }
            ProfilingPrimaryAction.RESUME -> {
                binding.configRunPerformanceProfiling.text =
                    getString(R.string.config_resume_performance_profiling)
                binding.configRunPerformanceProfiling.isEnabled = poolOk
            }
            ProfilingPrimaryAction.START -> {
                binding.configRunPerformanceProfiling.text =
                    getString(R.string.config_start_performance_profiling)
                binding.configRunPerformanceProfiling.isEnabled = poolOk && focusRunnable
            }
        }
        val hasSummary =
            (
                state != null &&
                    state.status != PerformanceProfilingRunStatus.COMPLETE &&
                    state.status != PerformanceProfilingRunStatus.DISCARDED
                ) ||
                store.loadLatestSummary() != null
        binding.configSummaryPerformanceProfiling.isEnabled = hasSummary
        val latest = store.loadLatestSummary()
        val canApply =
            latest != null &&
                (latest.bestValidCpuTrial != null || latest.bestValidGpuTrial != null)
        binding.configApplyPerformanceProfiling.visibility = if (canApply) View.VISIBLE else View.GONE
        binding.configDiscardPerformanceProfiling.visibility =
            if (incomplete) View.VISIBLE else View.GONE
        binding.configProfilingAdvancedSection.visibility =
            if (profilingAdvancedSectionVisible) View.VISIBLE else View.GONE
        binding.configProfilingAdvancedToggle.text = getString(
            if (profilingAdvancedSectionVisible) R.string.config_profiling_advanced_collapse
            else R.string.config_profiling_advanced_expand,
        )
    }

    private fun bindProfilingProgressRow(
        label: android.widget.TextView,
        bar: android.widget.ProgressBar,
        labelRes: Int,
        percent: Int?,
    ) {
        if (percent == null) {
            bar.visibility = View.GONE
            label.text = getString(
                R.string.config_profiling_progress_with_na,
                getString(labelRes),
            )
        } else {
            bar.visibility = View.VISIBLE
            label.text = getString(labelRes)
            bar.progress = percent
        }
    }
}
