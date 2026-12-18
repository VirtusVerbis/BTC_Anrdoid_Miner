#ifndef GPU_LAB_H
#define GPU_LAB_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** 0=serial, 1=overlap, 2=concurrent, 3=concurrent_locked */
#define GPU_LAB_STRESS_SERIAL 0
#define GPU_LAB_STRESS_OVERLAP 1
#define GPU_LAB_STRESS_CONCURRENT 2
#define GPU_LAB_STRESS_CONCURRENT_LOCKED 3

typedef struct GpuLabStressResult {
    int ok;
    int device_lost_count;
    int submit_failures;
    long long elapsed_ms;
} GpuLabStressResult;

typedef struct GpuLabBenchResult {
    int ok;
    int unavailable;
    long long total_ns;
    int p50_work_ms;
    double nonces_per_sec;
    int iterations;
} GpuLabBenchResult;

void gpu_lab_get_gpu_info(char *buf, size_t buf_len);

int gpu_lab_queue_stress(int mode, int iterations, GpuLabStressResult *out);

int gpu_lab_chunk_bench(
    uint32_t chunk_nonces,
    int gpu_sha256_mode,
    int local_size_x,
    int hashes_per_thread,
    int iterations,
    int warmup,
    GpuLabBenchResult *out);

#ifdef __cplusplus
}
#endif

#endif