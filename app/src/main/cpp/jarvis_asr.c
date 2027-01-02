/* Thin JNI bridge to TinyASR's C API (see include/tinyasr.h). All strings cross the boundary as UTF-8 byte arrays. */
#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include "tinyasr.h"

static char g_error[512];

static jbyteArray to_bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize) strlen(s);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) s);
    return out;
}

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE], n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) if (max > 0 && cap[i] * 10 >= max * 9) { CPU_SET(i, &set); big++; }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

JNIEXPORT jint JNICALL Java_com_jarvis_app_asr_TinyAsrNative_version(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    return (jint) tinyasr_version();
}

JNIEXPORT jlong JNICALL Java_com_jarvis_app_asr_TinyAsrNative_load(JNIEnv *env, jclass cls, jstring asr, jstring vad) {
    (void) cls;
    const char *a = (*env)->GetStringUTFChars(env, asr, NULL);
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    g_error[0] = 0;
    tinyasr_models *m = tinyasr_load_file(a, v, g_error, sizeof g_error);
    (*env)->ReleaseStringUTFChars(env, asr, a);
    (*env)->ReleaseStringUTFChars(env, vad, v);
    return (jlong) (intptr_t) m;
}

JNIEXPORT jbyteArray JNICALL Java_com_jarvis_app_asr_TinyAsrNative_lastError(JNIEnv *env, jclass cls) {
    (void) cls;
    return to_bytes(env, g_error);
}

/* Call on the thread that will run recognition: pins it to the big cores and sets the thread count. */
JNIEXPORT jint JNICALL Java_com_jarvis_app_asr_TinyAsrNative_tune(JNIEnv *env, jclass cls, jlong models) {
    (void) env; (void) cls;
    int big = pin_to_big_cores();
    tinyasr_set_threads((tinyasr_models *) (intptr_t) models, big > 1 ? (uint32_t) big : 1);
    return big;
}

JNIEXPORT void JNICALL Java_com_jarvis_app_asr_TinyAsrNative_free(JNIEnv *env, jclass cls, jlong models) {
    (void) env; (void) cls;
    tinyasr_free((tinyasr_models *) (intptr_t) models);
}

JNIEXPORT jlong JNICALL Java_com_jarvis_app_asr_TinyAsrNative_sessionNew(JNIEnv *env, jclass cls, jlong models, jstring lang) {
    (void) cls;
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    g_error[0] = 0;
    /* beam 0: default for the full-context passes; low_cpu 0. */
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *) (intptr_t) models, l, NULL, 0, 0, g_error, sizeof g_error);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    return (jlong) (intptr_t) s;
}

JNIEXPORT jbyteArray JNICALL Java_com_jarvis_app_asr_TinyAsrNative_push(JNIEnv *env, jclass cls, jlong session, jfloatArray pcm, jint n) {
    (void) cls;
    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *json = tinyasr_session_push((tinyasr_session *) (intptr_t) session, buf, (size_t) n);
    jbyteArray out = to_bytes(env, json);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);
    return out;
}

JNIEXPORT jbyteArray JNICALL Java_com_jarvis_app_asr_TinyAsrNative_finish(JNIEnv *env, jclass cls, jlong session) {
    (void) cls;
    return to_bytes(env, tinyasr_session_finish((tinyasr_session *) (intptr_t) session));
}

JNIEXPORT void JNICALL Java_com_jarvis_app_asr_TinyAsrNative_sessionFree(JNIEnv *env, jclass cls, jlong session) {
    (void) env; (void) cls;
    tinyasr_session_free((tinyasr_session *) (intptr_t) session);
}
