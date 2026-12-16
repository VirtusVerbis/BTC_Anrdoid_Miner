package com.btcminer.android.mining

/** Latest precision thermal telemetry for dashboard sheet (1 Hz when mining + precision on). */
data class PrecisionThermalUiSnapshot(
    val cpuEnabled: Boolean,
    val gpuEnabled: Boolean,
    val cpu: PrecisionThermalControl.Telemetry?,
    val gpu: PrecisionThermalControl.Telemetry?,
)