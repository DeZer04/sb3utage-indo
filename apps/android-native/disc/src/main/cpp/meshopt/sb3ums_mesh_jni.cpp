// JNI for core's Simplifier: meshoptimizer 1.3 (MIT), the simplifier the web studio runs as WebAssembly. Built without
// fused multiply-add (see CMakeLists.txt) so that both choose the same triangles.
#include <jni.h>
#include <stdlib.h>
#include "meshoptimizer.h"

extern "C" JNIEXPORT jintArray JNICALL
Java_io_github_dezer04_sb3umodstudio_core_Simplifier_simplify(JNIEnv* env, jobject, jintArray jindex, jfloatArray jpos, jfloatArray jattr, jint attrs,
                                                              jfloatArray jweights, jbyteArray jlock, jint target, jfloat error, jint options)
{
    const jsize ni = env->GetArrayLength(jindex), np = env->GetArrayLength(jpos), na = env->GetArrayLength(jattr), nw = env->GetArrayLength(jweights), nl = env->GetArrayLength(jlock);
    const jsize nv = np / 3;
    const char* bad = nullptr;
    if (ni % 3 || np % 3 || target < 0 || target > ni || target % 3 || attrs < 1 || attrs > 32 || nw != attrs || (long long)na != (long long)nv * attrs || nl != nv || !(error >= 0)) bad = "simplify: wrong sizes";
    unsigned int* index = nullptr; unsigned int* out = nullptr; float* pos = nullptr; float* attr = nullptr; unsigned char* lock = nullptr;
    float weights[32];
    jintArray result = nullptr;
    if (!bad) {
        index = (unsigned int*)malloc(sizeof(int) * (size_t)(ni + 1)); out = (unsigned int*)malloc(sizeof(int) * (size_t)(ni + 1));
        pos = (float*)malloc(sizeof(float) * (size_t)(np + 1)); attr = (float*)malloc(sizeof(float) * (size_t)(na + 1)); lock = (unsigned char*)malloc((size_t)nl + 1);
        if (!index || !out || !pos || !attr || !lock) bad = "simplify: out of memory";
    }
    if (!bad) {
        env->GetIntArrayRegion(jindex, 0, ni, (jint*)index);
        env->GetFloatArrayRegion(jpos, 0, np, pos);
        env->GetFloatArrayRegion(jattr, 0, na, attr);
        env->GetFloatArrayRegion(jweights, 0, nw, weights);
        env->GetByteArrayRegion(jlock, 0, nl, (jbyte*)lock);
        for (jsize i = 0; i < ni; i++) if (index[i] >= (unsigned int)nv) { bad = "simplify: index outside the vertices"; break; }
    }
    if (!bad) {
        float err = 0;
        const size_t n = meshopt_simplifyWithAttributes(out, index, (size_t)ni, pos, (size_t)nv, 12, attr, sizeof(float) * (size_t)attrs, weights, (size_t)attrs,
                                                        lock, (size_t)target, error, (unsigned int)options, &err);
        result = env->NewIntArray((jsize)n);
        if (result) env->SetIntArrayRegion(result, 0, (jsize)n, (const jint*)out);
    }
    free(index); free(out); free(pos); free(attr); free(lock);
    if (bad) { jclass c = env->FindClass("java/lang/IllegalArgumentException"); if (c) env->ThrowNew(c, bad); }
    return result;
}
