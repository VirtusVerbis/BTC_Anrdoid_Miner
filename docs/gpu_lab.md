# GpuLab standalone APK (`:gpulab`)

Separate installable app (`com.btcminer.gpulab`) for Vulkan queue stress and GPU chunk throughput benchmarks. It does **not** start mining, stratum, or thermal control.

## Build and install

```bash
./gradlew :gpulab:assembleDebug
adb install -r gpulab/build/outputs/apk/debug/gpulab-debug.apk
```

Close **BTC Miner** before running tests (one GPU owner).

## Tests

| Test | Purpose |
|------|---------|
| **Queue stress** | Serial, overlap (two pipe slots), concurrent (two threads, one pipe slot each — concurrent `vkQueueSubmit`), concurrent+mutex — detect `VK_ERROR_DEVICE_LOST` on fragile drivers |
| **Chunk benchmark** | Sweep 2M / 1M / 512k / 256k nonces per scan for each GPU SHA mode ordinal; reports p50 `workMs` and nonces/sec |

Logcat: `adb logcat -s GpuLab VulkanMiner`

## Main miner GPU chunk preset

Config → **GPU chunk size (experimental)** mirrors the same nonce presets as GpuLab. CPU chunks remain **2M** nonces. Validate with:

```bash
adb logcat -s Mining GpuDiag
```

Compare session GPU H/s at default **2M** vs **512k** / **256k**; if H/s drops more than ~5–10%, prefer a larger preset.