/*
 * GpuLab benchmarks (compiled only when GPU_LAB is defined). Included from vulkan_miner.c.
 */
#include "gpu_lab.h"
#include "btc_header_sha256.h"
#include <android/log.h>
#include <pthread.h>
#include <time.h>
#include <stdlib.h>
#include <string.h>

#define GPU_LAB_LOG_TAG "GpuLab"

static pthread_mutex_t g_gpu_lab_queue_mutex;
static int g_gpu_lab_mutex_inited;

static void gpu_lab_mutex_ensure(void) {
    if (!g_gpu_lab_mutex_inited) {
        pthread_mutex_init(&g_gpu_lab_queue_mutex, NULL);
        g_gpu_lab_mutex_inited = 1;
    }
}

static long long gpu_lab_now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
}

static long long gpu_lab_now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000000000LL + (long long)ts.tv_nsec;
}

static int gpu_lab_selftest_dispatch_once(void) {
    if (g_device == VK_NULL_HANDLE || g_queue == VK_NULL_HANDLE)
        return 0;
    if (!ensure_compute_resources())
        return 0;
    GpuShaderVariant variant = gpu_mode_shader_variant(GPU_MODE_FULL);
    if (!ensure_selftest_pipeline(variant))
        return 0;
    if (g_uboMapped == NULL || g_resultMapped == NULL)
        return 0;
    const uint8_t *h76 = btc_gpu_selftest_header76();
    uint8_t target[HASH_SIZE];
    memset(target, 0, sizeof(target));
    uint8_t ubo[UBO_SIZE];
    fill_ubo_mining(ubo, h76, 1u, 1u, target, 0, 1, NULL);
    memcpy(g_uboMapped, ubo, UBO_SIZE);
    host_flush_before_gpu_read(g_uboMemory);
    mining_result_buffer_reset(g_resultMapped);
    host_flush_before_gpu_read(g_resultMemory);
    if (!submit_once_and_wait(*selftest_pipeline_slot(variant), 1u, 1u, 1u)) {
        if (g_device == VK_NULL_HANDLE)
            return -1;
        return 0;
    }
    return 1;
}

static int gpu_lab_slot_selftest_submit(int slot_idx) {
    if (slot_idx < 0 || slot_idx >= GPU_PIPE_SLOT_COUNT)
        return 0;
    if (!ensure_compute_resources())
        return 0;
    GpuShaderVariant variant = gpu_mode_shader_variant(GPU_MODE_FULL);
    if (!ensure_selftest_pipeline(variant))
        return 0;
    GpuPipeSlot *slot = &g_pipeSlots[slot_idx];
    if (slot->uboMapped == NULL || slot->resultMapped == NULL)
        return 0;
    const uint8_t *h76 = btc_gpu_selftest_header76();
    uint8_t target[HASH_SIZE];
    memset(target, 0, sizeof(target));
    fill_ubo_mining((uint8_t *)slot->uboMapped, h76, 1u, 1u, target, 0, 1, NULL);
    host_flush_before_gpu_read(slot->uboMemory);
    mining_result_buffer_reset(slot->resultMapped);
    host_flush_before_gpu_read(slot->resultMemory);
    GpuScanPass pass = {.nonceStart = 1u, .nonceEnd = 1u, .groupCountX = 1u};
    if (!slot_record_multipass(slot, *selftest_pipeline_slot(variant), &pass, 1u))
        return 0;
    return slot_submit(slot);
}

/** Per-slot submit+wait; safe for concurrent threads when each uses a different slot index. */
static int gpu_lab_slot_selftest_once(int slot_idx) {
    if (!gpu_lab_slot_selftest_submit(slot_idx))
        return g_device == VK_NULL_HANDLE ? -1 : 0;
    if (!slot_wait(&g_pipeSlots[slot_idx]))
        return g_device == VK_NULL_HANDLE ? -1 : 0;
    return 1;
}

typedef struct {
    int iterations;
    int use_lock;
    /** Pipe slot (0..1) for unlocked concurrent; ignored when use_lock is set. */
    int slot_idx;
    int submit_failures;
    int device_lost_count;
} GpuLabStressThreadArg;

static void *gpu_lab_stress_thread(void *arg) {
    GpuLabStressThreadArg *ctx = (GpuLabStressThreadArg *)arg;
    if (ctx->use_lock)
        gpu_lab_mutex_ensure();
    for (int i = 0; i < ctx->iterations; i++) {
        if (ctx->use_lock)
            pthread_mutex_lock(&g_gpu_lab_queue_mutex);
        int r;
        if (ctx->use_lock)
            r = gpu_lab_selftest_dispatch_once();
        else
            r = gpu_lab_slot_selftest_once(ctx->slot_idx);
        if (ctx->use_lock)
            pthread_mutex_unlock(&g_gpu_lab_queue_mutex);
        if (r < 0)
            ctx->device_lost_count++;
        else if (r == 0)
            ctx->submit_failures++;
    }
    return NULL;
}

static int cmp_int(const void *a, const void *b) {
    int av = *(const int *)a;
    int bv = *(const int *)b;
    return (av > bv) - (av < bv);
}

void gpu_lab_get_gpu_info(char *buf, size_t buf_len) {
    if (!buf || buf_len == 0)
        return;
    if (!try_init_vulkan()) {
        snprintf(buf, buf_len, "unavailable");
        return;
    }
    snprintf(buf, buf_len, "%s|%s", g_deviceName, g_driverName);
}

int gpu_lab_queue_stress(int mode, int iterations, GpuLabStressResult *out) {
    if (!out || iterations <= 0)
        return 0;
    memset(out, 0, sizeof(*out));
    if (!try_init_vulkan())
        return 0;
    long long t0 = gpu_lab_now_ms();

    if (mode == GPU_LAB_STRESS_SERIAL) {
        for (int i = 0; i < iterations; i++) {
            int r = gpu_lab_selftest_dispatch_once();
            if (r < 0)
                out->device_lost_count++;
            else if (r == 0)
                out->submit_failures++;
        }
    } else if (mode == GPU_LAB_STRESS_OVERLAP) {
        for (int i = 0; i < iterations; i++) {
            if (!gpu_lab_slot_selftest_submit(0))
                out->submit_failures++;
            if (!gpu_lab_slot_selftest_submit(1))
                out->submit_failures++;
            if (!slot_wait(&g_pipeSlots[0]))
                out->device_lost_count++;
            if (!slot_wait(&g_pipeSlots[1]))
                out->device_lost_count++;
        }
    } else if (mode == GPU_LAB_STRESS_CONCURRENT || mode == GPU_LAB_STRESS_CONCURRENT_LOCKED) {
        int use_lock = (mode == GPU_LAB_STRESS_CONCURRENT_LOCKED) ? 1 : 0;
        if (!use_lock) {
            if (!ensure_compute_resources())
                return 0;
            GpuShaderVariant variant = gpu_mode_shader_variant(GPU_MODE_FULL);
            if (!ensure_selftest_pipeline(variant))
                return 0;
        }
        GpuLabStressThreadArg args[2] = {
            {iterations / 2, use_lock, 0, 0, 0},
            {iterations - iterations / 2, use_lock, 1, 0, 0},
        };
        pthread_t threads[2];
        pthread_create(&threads[0], NULL, gpu_lab_stress_thread, &args[0]);
        pthread_create(&threads[1], NULL, gpu_lab_stress_thread, &args[1]);
        pthread_join(threads[0], NULL);
        pthread_join(threads[1], NULL);
        out->submit_failures = args[0].submit_failures + args[1].submit_failures;
        out->device_lost_count = args[0].device_lost_count + args[1].device_lost_count;
    } else {
        return 0;
    }

    out->elapsed_ms = gpu_lab_now_ms() - t0;
    out->ok = (out->device_lost_count == 0 && out->submit_failures == 0) ? 1 : 0;
    __android_log_print(ANDROID_LOG_INFO, GPU_LAB_LOG_TAG,
        "queue_stress mode=%d iters=%d ok=%d lost=%d fail=%d ms=%lld",
        mode, iterations, out->ok, out->device_lost_count, out->submit_failures, out->elapsed_ms);
    return 1;
}

int gpu_lab_chunk_bench(
    uint32_t chunk_nonces,
    int gpu_sha256_mode,
    int local_size_x,
    int hashes_per_thread,
    int iterations,
    int warmup,
    GpuLabBenchResult *out) {
    if (!out || chunk_nonces == 0 || iterations <= 0)
        return 0;
    memset(out, 0, sizeof(*out));
    if (!try_init_vulkan()) {
        out->unavailable = 1;
        return 0;
    }
    const uint8_t *h76 = btc_gpu_selftest_header76();
    uint8_t target[HASH_SIZE];
    memset(target, 0, sizeof(target));
    if (gpu_pipeline_session_begin_inner(
            h76, target, local_size_x, hashes_per_thread, gpu_sha256_mode) != 0) {
        out->unavailable = 1;
        return 0;
    }
    int total_iters = warmup + iterations;
    int *work_ms = (int *)calloc((size_t)total_iters, sizeof(int));
    if (!work_ms) {
        gpu_pipeline_session_end_inner();
        return 0;
    }
    uint32_t end_nonce = chunk_nonces - 1u;
    long long t_start = gpu_lab_now_ns();
    for (int i = 0; i < total_iters; i++) {
        long long t0 = gpu_lab_now_ms();
        int hit = 0;
        uint32_t nonce = 0u;
        int rr = run_gpu_scan_pipelined(0u, end_nonce, &hit, &nonce);
        work_ms[i] = (int)(gpu_lab_now_ms() - t0);
        if (rr == GPU_UNAVAILABLE) {
            out->unavailable = 1;
            free(work_ms);
            gpu_pipeline_session_end_inner();
            return 0;
        }
    }
    jlong flush_out[2];
    gpu_pipeline_flush_inner(flush_out, 1);
    gpu_pipeline_session_end_inner();
    long long t_end = gpu_lab_now_ns();
    out->total_ns = t_end - t_start;
    out->iterations = iterations;
    int *measured = work_ms + warmup;
    qsort(measured, (size_t)iterations, sizeof(int), cmp_int);
    out->p50_work_ms = measured[iterations / 2];
    double total_nonces = (double)chunk_nonces * (double)iterations;
    double sec = (double)(t_end - t_start) / 1e9;
    out->nonces_per_sec = sec > 0.0 ? total_nonces / sec : 0.0;
    out->ok = 1;
    free(work_ms);
    __android_log_print(ANDROID_LOG_INFO, GPU_LAB_LOG_TAG,
        "chunk_bench chunk=%u mode=%d iters=%d p50ms=%d nps=%.0f",
        (unsigned)chunk_nonces, gpu_sha256_mode, iterations, out->p50_work_ms, out->nonces_per_sec);
    return 1;
}