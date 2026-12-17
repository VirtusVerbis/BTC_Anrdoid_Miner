# Unified thermal control v2

## Overview

When **Unified thermal control (v2)** is enabled in Config and prerequisites are met, [`ThermalV2Coordinator`](../app/src/main/kotlin/com/btcminer/android/mining/ThermalV2Coordinator.kt) owns CPU/GPU throttle apply via [`ThrottleSleep`](../app/src/main/kotlin/com/btcminer/android/mining/ThrottleSleep.kt).

- **Battery-first:** V1-style hysteresis band (90–95% of max battery °C) drives apply; see [`ThermalV2BatteryHysteresis`](../app/src/main/kotlin/com/btcminer/android/mining/ThermalV2BatteryHysteresis.kt).
- **Guardrails:** CPU/GPU temp, precision/early extras, and CPU clk coupling apply only when battery ≥ 95% of cap, at cap, or rising fast (&gt;0.5 °C/min).
- **GPU clk stress** is logged on `uGpuClk` but does **not** add GPU engine sleep (OS already capped); CPU clk half-coupling to GPU applies only when guardrails are active.
- Rate limit **500 ms/tick** on `uCpu`/`uGpu`; per-chunk sleep cap from Config **Max throttle pause (per chunk)** (5 / 10 / 20 / 30 s).

Legacy `max(battery, cliff, early, …)` apply and the 240 s cliff hammer are **not** used on this path.

## Modes

| Mode | When |
|------|------|
| **HUNT** | Battery below 90% of max and batt lane sleep is 0 |
| **HOLD** | Dead band (90–95%) or moderate batt integrator |
| **RECOVER** | Battery ≥ 95% of max or at/above user max |

## Lanes (telemetry + merge when guardrails on)

| Lane | Behavior |
|------|----------|
| Battery | Integrator: +1 s/tick above 95%, hold 90–95%, −5 s/tick below 90%; at ≥ max → `chunkCap` |
| CPU/GPU temp | Proportional + precision/early extras; merged only if guardrails active |
| CPU clock | `chunkCap/2` on CPU when session max kHz drops; half on GPU if dual and guardrails |
| GPU clock | Telemetry only on apply path (no extra GPU sleep) |

`chunkCap` = [`MiningConfig.throttleChunkCapSec`](../app/src/main/kotlin/com/btcminer/android/config/MiningConfig.kt) × 1000 ms (default 10 s).

## Ignored while v2 applies

- Legacy battery ramp / cliff / early **apply** (emergency stop and cooldown still run)  
- **Precision package bias** (legacy v1 dual-mining only; Config toggle is disabled when v2 is on)

## Precision and early

- **Precision ON:** still runs for learning; sleep capped at `chunkCap` and folded into temp guardrails when active.  
- **Early:** `effectiveEarlySleepMs` folded into `cpuExtraTempMs` / `gpuExtraTempMs`.

## Prerequisites

- Dual-mining: both **CPU auto-tune** and **GPU auto-tune** must be on (Config save gate).  
- Single domain: auto-tune for that domain.

## Log tags (release when `THERMAL_TELEMETRY_LOGS`)

```text
adb logcat -s ThermalEarly ThermalV2Shadow Mining PrecisionThermal GpuDiag VulkanMiner
```

- **`ThermalV2Shadow`:** `mode`, `guard=0|1`, `domCpu` / `domGpu`, lane targets, `cpuApply`/`gpuApply`.  
- **`ThrottleUI`:** `tags` includes **V2** plus contributing lanes.

## Validation checklist (device)

1. Cold battery: `mode=HUNT`, `gpuApply`/`cpuApply` ≈ 0 even if `gpuClkRatio` low (`guard=0`).  
2. At ≥ max battery °C: `uBatt` = `chunkCap`; apply ≤ configured chunk cap (not 240 s).  
3. Hot battery + clk stress: `domGpu=batt`.  
4. Tune **Max throttle pause** (5–30 s) for duty vs cooling; compare % session GPU H/s ≥ 70% of peak.