package com.btcminer.android.mining

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.btcminer.android.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TelemetrySheetContentTest {

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun formatBody_includesSectionsAndNoneActiveWhenLanesIdle() {
    val snap = DeviceTelemetryReader.Snapshot(
      access = DeviceTelemetryReader.SysfsAccess.OK,
      cpussTempsC = listOf(40.0),
      cpuTempsC = listOf(41.0),
      gpussTempsC = listOf(42.0),
      gpuTempsC = emptyList(),
      skinC = 38.0,
      batterySysfsC = 37.0,
      cpuCurKhz = 1_800_000L,
      cpuMaxKhz = 2_400_000L,
      gpuCurHz = 500_000_000L,
      gpuMaxHz = 800_000_000L,
    )
    val lanes = ThrottleLaneUiSnapshot()
    val body = TelemetrySheetContent.formatBody(
      context,
      TelemetrySheetContent.Inputs(
        miningStatus = MiningStatus(MiningStatus.State.Idle),
        snapshot = snap,
        lanes = lanes,
        autoTune = AutoTuneUiState.HIDDEN,
        cpuRow = HashRateDisplay.RowStatus.Off,
        gpuRow = HashRateDisplay.RowStatus.Off,
        cpuRateHs = 0.0,
        gpuRateHs = 0.0,
        precision = null,
      ),
    )
    assertTrue(body.contains(context.getString(R.string.telemetry_sheet_section_device)))
    assertTrue(body.contains(context.getString(R.string.telemetry_sheet_section_cpu)))
    assertTrue(body.contains(context.getString(R.string.telemetry_sheet_section_gpu)))
    assertTrue(body.contains(context.getString(R.string.telemetry_sheet_none_active)))
  }

  @Test
  fun formatBody_includesPrecisionBlockWhenEnabled() {
    val snap = DeviceTelemetryReader.Snapshot(
      access = DeviceTelemetryReader.SysfsAccess.OK,
      cpussTempsC = listOf(40.0),
      cpuTempsC = listOf(41.0),
      gpussTempsC = listOf(42.0),
      gpuTempsC = emptyList(),
      skinC = 38.0,
      batterySysfsC = 37.0,
      cpuCurKhz = 1_800_000L,
      cpuMaxKhz = 2_400_000L,
      gpuCurHz = 500_000_000L,
      gpuMaxHz = 800_000_000L,
    )
    val telem = PrecisionThermalControl.Telemetry(
      domain = ComputeThermalControl.Domain.CPU,
      controlTempC = 78.0,
      setpointC = 90.0,
      deltaC = 2.0,
      sleepMs = 1_500L,
      baselineSleepMs = 1_200L,
      piP = 100L,
      piI = 200L,
      piD = -10L,
      escBiasMs = 0L,
      escAmplitudeMs = 800L,
      escPhaseRad = 0.5,
      domainHs = 1.4e5,
      outerMode = "PI",
      earlyBlocksOuter = false,
      atCliff = false,
      settled = false,
    )
    val body = TelemetrySheetContent.formatBody(
      context,
      TelemetrySheetContent.Inputs(
        miningStatus = MiningStatus(MiningStatus.State.Mining),
        snapshot = snap,
        lanes = ThrottleLaneUiSnapshot(),
        autoTune = AutoTuneUiState.HIDDEN,
        cpuRow = HashRateDisplay.RowStatus.Hashing,
        gpuRow = HashRateDisplay.RowStatus.Off,
        cpuRateHs = 140_000.0,
        gpuRateHs = 0.0,
        precision = PrecisionThermalUiSnapshot(
          cpuEnabled = true,
          gpuEnabled = false,
          cpu = telem,
          gpu = null,
        ),
      ),
    )
    assertTrue(body.contains("precision: T=78.0 set=90.0"))
    assertTrue(body.contains("outer=PI"))
  }
}