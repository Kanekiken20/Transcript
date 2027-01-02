#define _GNU_SOURCE
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"
#include "tinylid.h"

#define TAG "LiveBilingualTinyASR"
#define MAX_LID_SAMPLES (30U * 16000U)
#define MAX_AUX_FILE_BYTES (64L * 1024L * 1024L)

static double monotonic_seconds(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static void throw_illegal_state(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, (message != NULL && message[0] != '\0') ? message : "TinyASR native error");
        (*env)->DeleteLocalRef(env, cls);
    }
}

static char *dup_utf(JNIEnv *env, jstring value) {
    if (value == NULL) return NULL;
    const char *raw = (*env)->GetStringUTFChars(env, value, NULL);
    if (raw == NULL) return NULL;
    char *copy = strdup(raw);
    (*env)->ReleaseStringUTFChars(env, value, raw);
    return copy;
}

static uint8_t *read_file(const char *path, size_t *length) {
    *length = 0;
    if (path == NULL || path[0] == '\0') return NULL;
    FILE *file = fopen(path, "rb");
    if (file == NULL) return NULL;
    if (fseek(file, 0, SEEK_END) != 0) {
        fclose(file);
        return NULL;
    }
    long size = ftell(file);
    if (size <= 0 || size > MAX_AUX_FILE_BYTES || fseek(file, 0, SEEK_SET) != 0) {
        fclose(file);
        return NULL;
    }
    uint8_t *bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        fclose(file);
        return NULL;
    }
    size_t read = fread(bytes, 1, (size_t)size, file);
    fclose(file);
    if (read != (size_t)size) {
        free(bytes);
        return NULL;
    }
    *length = read;
    return bytes;
}

static int read_cpu_int_metric(const char *pattern, int cpu_index) {
    char path[128];
    snprintf(path, sizeof(path), pattern, cpu_index);
    FILE *f = fopen(path, "r");
    if (f == NULL) return -1;
    int value = 0;
    int ok = (fscanf(f, "%d", &value) == 1);
    fclose(f);
    return ok ? value : 0;
}

static int pin_current_thread_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;

    for (; n < CPU_SETSIZE; n++) {
        int v = read_cpu_int_metric("/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        if (v < 0) break;
        cap[n] = v;
        if (v > max) max = v;
    }

    if (max <= 0) {
        n = 0;
        for (; n < CPU_SETSIZE; n++) {
            int v = read_cpu_int_metric("/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", n);
            if (v < 0) break;
            cap[n] = v;
            if (v > max) max = v;
        }
    }

    if (n <= 0 || max <= 0) {
        return 0;
    }

    cpu_set_t set;
    CPU_ZERO(&set);
    int big = 0;
    for (int i = 0; i < n; i++) {
        if ((int64_t)cap[i] * 10 >= (int64_t)max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        if (sched_setaffinity(0, sizeof(set), &set) != 0) {
            return 0;
        }
    }
    return big;
}

JNIEXPORT jint JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_version(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_pinBigCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)pin_current_thread_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_load(
        JNIEnv *env, jclass clazz, jstring model_path, jstring vad_path, jint threads) {
    (void)clazz;
    char *model_name = dup_utf(env, model_path);
    char *vad_name = dup_utf(env, vad_path);
    if (model_name == NULL || vad_name == NULL) {
        free(model_name);
        free(vad_name);
        throw_illegal_state(env, "TinyASR model or VAD path is null.");
        return 0L;
    }

    char error[512] = {0};
    tinyasr_models *loaded = tinyasr_load_file(model_name, vad_name, error, sizeof(error));
    free(model_name);
    free(vad_name);

    if (loaded == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "tinyasr_load_file failed: %s", error);
        throw_illegal_state(env, error[0] != '\0' ? error : "Failed to load TinyASR model file.");
        return 0L;
    }

    uint32_t requested = threads > 0 ? (uint32_t)threads : 1U;
    if (requested > 4U) requested = 4U;
    tinyasr_set_threads(loaded, requested);
    return (jlong)(intptr_t)loaded;
}

JNIEXPORT jstring JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_modelLanguages(
        JNIEnv *env, jclass clazz, jlong model_handle) {
    (void)clazz;
    const tinyasr_models *m = (const tinyasr_models *)(intptr_t)model_handle;
    if (m == NULL) return (*env)->NewStringUTF(env, "");
    uint32_t count = tinyasr_lang_count(m);
    char buf[1024];
    size_t pos = 0;
    buf[0] = '\0';
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(m, i);
        if (code == NULL) continue;
        size_t len = strlen(code);
        if (pos + len + 2 >= sizeof(buf)) break;
        if (pos > 0) buf[pos++] = ',';
        memcpy(buf + pos, code, len);
        pos += len;
        buf[pos] = '\0';
    }
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT void JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_freeModel(JNIEnv *env, jclass clazz, jlong model) {
    (void)env;
    (void)clazz;
    tinyasr_free((tinyasr_models *)(intptr_t)model);
}

JNIEXPORT jlong JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_sessionNew(
        JNIEnv *env, jclass clazz, jlong model, jstring language, jint beam, jboolean low_cpu) {
    (void)clazz;
    const tinyasr_models *m = (const tinyasr_models *)(intptr_t)model;
    if (m == NULL) {
        throw_illegal_state(env, "TinyASR model handle is null.");
        return 0L;
    }
    char *language_name = dup_utf(env, language);
    char error[512] = {0};
    uint32_t safe_beam = beam >= 0 ? (uint32_t)beam : 0U;
    tinyasr_session *session = tinyasr_session_new(
            m,
            language_name,
            monotonic_seconds,
            safe_beam,
            low_cpu ? 1 : 0,
            error,
            sizeof(error));
    free(language_name);

    if (session == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "tinyasr_session_new failed: %s", error);
        throw_illegal_state(env, error[0] != '\0' ? error : "Failed to create TinyASR session.");
        return 0L;
    }
    return (jlong)(intptr_t)session;
}

JNIEXPORT jstring JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_sessionPush(
        JNIEnv *env, jclass clazz, jlong session_handle, jfloatArray pcm, jint count) {
    (void)clazz;
    if (session_handle == 0 || pcm == NULL || count <= 0) return NULL;
    jsize array_len = (*env)->GetArrayLength(env, pcm);
    if (count > array_len) count = array_len;
    if (count <= 0) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (samples == NULL) return NULL;
    const char *json = tinyasr_session_push(
            (tinyasr_session *)(intptr_t)session_handle,
            samples,
            (size_t)count);
    jstring result = json == NULL ? NULL : (*env)->NewStringUTF(env, json);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_sessionFinish(
        JNIEnv *env, jclass clazz, jlong session_handle) {
    (void)clazz;
    if (session_handle == 0) return NULL;
    const char *json = tinyasr_session_finish((tinyasr_session *)(intptr_t)session_handle);
    return json == NULL ? NULL : (*env)->NewStringUTF(env, json);
}

JNIEXPORT void JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_sessionFree(
        JNIEnv *env, jclass clazz, jlong session_handle) {
    (void)env;
    (void)clazz;
    tinyasr_session_free((tinyasr_session *)(intptr_t)session_handle);
}

JNIEXPORT jlong JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_lidLoad(
        JNIEnv *env, jclass clazz, jstring lid_path, jstring vad_path, jint threads) {
    (void)clazz;
    char *lid_name = dup_utf(env, lid_path);
    char *vad_name = dup_utf(env, vad_path);
    size_t lid_len = 0;
    size_t vad_len = 0;
    uint8_t *lid_bytes = read_file(lid_name, &lid_len);
    uint8_t *vad_bytes = read_file(vad_name, &vad_len);
    free(lid_name);
    free(vad_name);

    if (lid_bytes == NULL) {
        free(vad_bytes);
        throw_illegal_state(env, "Could not read tinylid.bin model file.");
        return 0L;
    }

    TinylidModel *lid = tinylid_load(lid_bytes, lid_len);
    free(lid_bytes);
    if (lid == NULL) {
        free(vad_bytes);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "tinylid_load failed");
        throw_illegal_state(env, "Failed to load TinyLID model.");
        return 0L;
    }

    if (vad_bytes != NULL) {
        if (tinylid_set_vad(lid, vad_bytes, vad_len) != 0) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "tinylid_set_vad failed; continuing without LID VAD");
        }
        free(vad_bytes);
    }

    uint32_t requested = threads > 0 ? (uint32_t)threads : 1U;
    if (requested > 4U) requested = 4U;
    tinylid_set_threads(lid, requested);
    return (jlong)(intptr_t)lid;
}

JNIEXPORT jstring JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_lidDetect(
        JNIEnv *env, jclass clazz, jlong lid_handle, jfloatArray pcm, jint count, jstring candidates) {
    (void)clazz;
    const TinylidModel *lid = (const TinylidModel *)(intptr_t)lid_handle;
    if (lid == NULL || pcm == NULL || count <= 0) return NULL;
    jsize array_len = (*env)->GetArrayLength(env, pcm);
    if (count > array_len) count = array_len;
    if (count <= 0) return NULL;
    size_t n = (size_t)count;
    if (n > MAX_LID_SAMPLES) n = MAX_LID_SAMPLES;

    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (samples == NULL) return NULL;

    int64_t speech_samples = -1;
    float *speech_buf = (float *)malloc(n * sizeof(float));
    if (speech_buf != NULL) {
        speech_samples = tinylid_speech(lid, samples, n, speech_buf);
        free(speech_buf);
    }

    char out[256];
    if (speech_samples == 0) {
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
        snprintf(out, sizeof(out), "{\"speechSamples\":0,\"detected\":false}");
        return (*env)->NewStringUTF(env, out);
    }

    char *cand = dup_utf(env, candidates);
    char lang[64] = {0};
    float prob = 0.0f;
    int32_t rc = tinylid_detect(lid, samples, n, cand, lang, sizeof(lang), &prob);
    free(cand);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);

    if (rc != 1) {
        snprintf(
                out,
                sizeof(out),
                "{\"speechSamples\":%lld,\"detected\":false}",
                (long long)(speech_samples >= 0 ? speech_samples : (int64_t)n));
        return (*env)->NewStringUTF(env, out);
    }

    // Sanitize language code for JSON safety
    char safe_lang[64];
    size_t j = 0;
    for (size_t i = 0; lang[i] != '\0' && j + 1 < sizeof(safe_lang); i++) {
        char c = lang[i];
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
            (c >= '0' && c <= '9') || c == '-' || c == '_') {
            safe_lang[j++] = c;
        }
    }
    safe_lang[j] = '\0';

    float clamped = isfinite(prob) ? prob : 0.0f;
    if (clamped < 0.0f) clamped = 0.0f;
    if (clamped > 1.0f) clamped = 1.0f;
    int prob_bp = (int)(clamped * 10000.0f + 0.5f);
    if (prob_bp > 10000) prob_bp = 10000;

    snprintf(
            out,
            sizeof(out),
            "{\"speechSamples\":%lld,\"detected\":true,\"lang\":\"%s\",\"p\":%d.%04d}",
            (long long)(speech_samples >= 0 ? speech_samples : (int64_t)n),
            safe_lang,
            prob_bp / 10000,
            prob_bp % 10000);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT void JNICALL
Java_com_livebilingual_app_tinyasr_TinyAsrNative_lidFree(JNIEnv *env, jclass clazz, jlong lid_handle) {
    (void)env;
    (void)clazz;
    tinylid_free((TinylidModel *)(intptr_t)lid_handle);
}
