// JNI wrapper around minivoice::MiniVoice. One instance per mic session. process/setRatio run only on
// RootEncoder's microphone thread; create/destroy on the UI thread outside the session.
#include <jni.h>
#include "minivoice_core.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_mominc_lbf_NativeTransposer_nCreate(JNIEnv *, jclass, jint sampleRate, jint block, jint interval, jint maxFrames) {
    auto *v = new minivoice::MiniVoice();
    v->configure((float) sampleRate, block, interval, maxFrames);
    return reinterpret_cast<jlong>(v);
}

JNIEXPORT void JNICALL
Java_com_mominc_lbf_NativeTransposer_nDestroy(JNIEnv *, jclass, jlong h) {
    delete reinterpret_cast<minivoice::MiniVoice *>(h);
}

JNIEXPORT jint JNICALL
Java_com_mominc_lbf_NativeTransposer_nLatency(JNIEnv *, jclass, jlong h) {
    return reinterpret_cast<minivoice::MiniVoice *>(h)->latency();
}

JNIEXPORT void JNICALL
Java_com_mominc_lbf_NativeTransposer_nSetRatio(JNIEnv *, jclass, jlong h, jfloat ratio) {
    reinterpret_cast<minivoice::MiniVoice *>(h)->setRatio(ratio);
}

JNIEXPORT jboolean JNICALL
Java_com_mominc_lbf_NativeTransposer_nProcess(JNIEnv *env, jclass, jlong h, jfloatArray jin, jfloatArray jout, jint n) {
    auto *v = reinterpret_cast<minivoice::MiniVoice *>(h);
    if (n > v->capacity()) return JNI_FALSE;
    // Critical access: no copies, no allocation on the audio thread.
    auto *in = static_cast<float *>(env->GetPrimitiveArrayCritical(jin, nullptr));
    auto *out = static_cast<float *>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (!in || !out) {
        if (out) env->ReleasePrimitiveArrayCritical(jout, out, JNI_ABORT);
        if (in) env->ReleasePrimitiveArrayCritical(jin, in, JNI_ABORT);
        return JNI_FALSE;
    }
    v->process(in, out, n);
    env->ReleasePrimitiveArrayCritical(jout, out, 0);
    env->ReleasePrimitiveArrayCritical(jin, in, JNI_ABORT);
    return JNI_TRUE;
}

}
