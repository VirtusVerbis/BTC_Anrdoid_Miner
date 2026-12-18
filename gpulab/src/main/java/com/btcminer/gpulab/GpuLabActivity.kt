package com.btcminer.gpulab

import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import com.btcminer.gpulab.databinding.ActivityGpuLabBinding
import java.util.Locale
import java.util.concurrent.Executors

class GpuLabActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGpuLabBinding
    private val bg = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGpuLabBinding.inflate(layoutInflater)
        setContentView(binding.root)

        GpuLabNative.getGpuInfo().let { info ->
            binding.gpulabGpuInfo.text = getString(R.string.gpulab_gpu_info, info)
        }

        binding.gpulabChunkSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            GpuLabChunkPresets.CHUNK_LABELS,
        )
        binding.gpulabFlavorSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            GpuLabChunkPresets.GPU_SHA256_LABELS,
        )

        binding.gpulabBtnStress.setOnClickListener { runStress() }
        binding.gpulabBtnBench.setOnClickListener { runBench() }
    }

    override fun onDestroy() {
        bg.shutdownNow()
        super.onDestroy()
    }

    private fun appendLog(line: String) {
        runOnUiThread {
            val prev = binding.gpulabLog.text?.toString().orEmpty()
            binding.gpulabLog.text = if (prev.isEmpty()) line else "$prev\n$line"
        }
    }

    private fun setBusy(busy: Boolean) {
        runOnUiThread {
            binding.gpulabBtnStress.isEnabled = !busy
            binding.gpulabBtnBench.isEnabled = !busy
        }
    }

    private fun stressMode(): Int = when (binding.gpulabStressMode.checkedRadioButtonId) {
        R.id.gpulab_stress_overlap -> GpuLabNative.STRESS_OVERLAP
        R.id.gpulab_stress_concurrent -> GpuLabNative.STRESS_CONCURRENT
        R.id.gpulab_stress_concurrent_locked -> GpuLabNative.STRESS_CONCURRENT_LOCKED
        else -> GpuLabNative.STRESS_SERIAL
    }

    private fun runStress() {
        setBusy(true)
        val mode = stressMode()
        val iterations = 80
        appendLog("stress start mode=$mode iters=$iterations")
        bg.execute {
            try {
                val r = GpuLabNative.runQueueStress(mode, iterations)
                appendLog(
                    String.format(
                        Locale.US,
                        "stress ok=%d deviceLost=%d submitFail=%d elapsedMs=%d",
                        r.getOrNull(0) ?: -1,
                        r.getOrNull(1) ?: -1,
                        r.getOrNull(2) ?: -1,
                        r.getOrNull(3) ?: -1,
                    ),
                )
            } catch (e: Throwable) {
                appendLog("stress error: ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }

    private fun runBench() {
        setBusy(true)
        val chunkIdx = binding.gpulabChunkSpinner.selectedItemPosition.coerceIn(
            0,
            GpuLabChunkPresets.CHUNK_NONCES.lastIndex,
        )
        val flavorIdx = binding.gpulabFlavorSpinner.selectedItemPosition.coerceIn(
            0,
            GpuLabChunkPresets.GPU_SHA256_ORDINALS.lastIndex,
        )
        val chunk = GpuLabChunkPresets.CHUNK_NONCES[chunkIdx]
        val mode = GpuLabChunkPresets.GPU_SHA256_ORDINALS[flavorIdx]
        appendLog("bench chunk=$chunk mode=$mode")
        bg.execute {
            try {
                val r = GpuLabNative.runChunkBench(
                    chunkNonces = chunk,
                    gpuSha256Mode = mode,
                    localSizeX = 128,
                    hashesPerThread = 1,
                    iterations = 12,
                    warmup = 2,
                )
                appendLog(
                    String.format(
                        Locale.US,
                        "bench ok=%.0f unavail=%.0f p50ms=%.0f nps=%.0f iters=%.0f",
                        r.getOrNull(0) ?: -1.0,
                        r.getOrNull(1) ?: -1.0,
                        r.getOrNull(3) ?: -1.0,
                        r.getOrNull(4) ?: -1.0,
                        r.getOrNull(5) ?: -1.0,
                    ),
                )
            } catch (e: Throwable) {
                appendLog("bench error: ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }
}