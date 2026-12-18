#include "gpu_lab.h"
#include <jni.h>
#include <string.h>

#define GPU_LAB_KT "com/btcminer/gpulab/GpuLabNative"

JNIEXPORT jstring JNICALL
Java_com_btcminer_gpulab_GpuLabNative_getGpuInfo(JNIEnv *env, jclass clazz) {
    (void)clazz;
    char buf[512];
    gpu_lab_get_gpu_info(buf, sizeof(buf));
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT jlongArray JNICALL
Java_com_btcminer_gpulab_GpuLabNative_runQueueStress(JNIEnv *env, jclass clazz, jint mode, jint iterations) {
    (void)clazz;
    GpuLabStressResult result;
    jlong out[4] = {0, 0, 0, 0};
    if (gpu_lab_queue_stress((int)mode, (int)iterations, &result)) {
        out[0] = result.ok;
        out[1] = result.device_lost_count;
        out[2] = result.submit_failures;
        out[3] = result.elapsed_ms;
    }
    jlongArray arr = (*env)->NewLongArray(env, 4);
    if (arr)
        (*env)->SetLongArrayRegion(env, arr, 0, 4, out);
    return arr;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_btcminer_gpulab_GpuLabNative_runChunkBench(
    JNIEnv *env,
    jclass clazz,
    jlong chunkNonces,
    jint gpuSha256Mode,
    jint localSizeX,
    jint hashesPerThread,
    jint iterations,
    jint warmup) {
    (void)clazz;
    GpuLabBenchResult result;
    jdouble out[6] = {0, 0, 0, 0, 0, 0};
    if (gpu_lab_chunk_bench(
            (uint32_t)chunkNonces,
            (int)gpuSha256Mode,
            (int)localSizeX,
            (int)hashesPerThread,
            (int)iterations,
            (int)warmup,
            &result)) {
        out[0] = result.ok;
        out[1] = result.unavailable;
        out[2] = (jdouble)result.total_ns;
        out[3] = result.p50_work_ms;
        out[4] = result.nonces_per_sec;
        out[5] = result.iterations;
    }
    jdoubleArray arr = (*env)->NewDoubleArray(env, 6);
    if (arr)
        (*env)->SetDoubleArrayRegion(env, arr, 0, 6, out);
    return arr;
}