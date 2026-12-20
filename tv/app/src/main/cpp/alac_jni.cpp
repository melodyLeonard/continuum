/*
 * ALAC (Apple Lossless) decoding for AirPlay music. Android TVs rarely ship an ALAC
 * MediaCodec, so this uses Apple's open-source reference decoder (alac/, Apache-2.0).
 */
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <android/log.h>
#include "alac/ALACDecoder.h"
#include "alac/ALACBitUtilities.h"

struct Alac { ALACDecoder dec; uint8_t out[4096 * 2 * 4]; };

extern "C" JNIEXPORT jlong JNICALL
Java_app_continuum_tv_Alac_open(JNIEnv *env, jclass, jbyteArray jcookie) {
    jsize n = env->GetArrayLength(jcookie);
    uint8_t cookie[64]; if (n > 64) n = 64;
    env->GetByteArrayRegion(jcookie, 0, n, (jbyte *) cookie);
    Alac *a = new Alac();
    int32_t st = a->dec.Init(cookie, (uint32_t) n);
    if (st != 0) {
        __android_log_print(ANDROID_LOG_ERROR, "AirPlay", "ALAC init failed (%d)", st);
        delete a; return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, "AirPlay", "ALAC decoder ready: %u Hz, %u ch, %u bit, %u spf",
        a->dec.mConfig.sampleRate, a->dec.mConfig.numChannels, a->dec.mConfig.bitDepth, a->dec.mConfig.frameLength);
    return (jlong) a;
}

/* Decodes one ALAC packet into 16-bit interleaved PCM; returns the number of shorts written. */
extern "C" JNIEXPORT jint JNICALL
Java_app_continuum_tv_Alac_decode(JNIEnv *env, jclass, jlong h, jbyteArray jin, jint len, jshortArray jout) {
    Alac *a = (Alac *) h; if (!a) return 0;
    jbyte *in = env->GetByteArrayElements(jin, nullptr);
    BitBuffer bits; BitBufferInit(&bits, (uint8_t *) in, (uint32_t) len);
    uint32_t ch = a->dec.mConfig.numChannels, frames = 0;
    uint32_t spf = a->dec.mConfig.frameLength;
    if (spf > 4096) spf = 4096;
    int32_t st = a->dec.Decode(&bits, a->out, spf, ch, &frames);
    env->ReleaseByteArrayElements(jin, in, JNI_ABORT);
    if (st != 0) return 0;
    jint count = (jint) (frames * ch);
    if (count > env->GetArrayLength(jout)) count = env->GetArrayLength(jout);
    env->SetShortArrayRegion(jout, 0, count, (const jshort *) a->out);   /* 16-bit little-endian */
    return count;
}

extern "C" JNIEXPORT void JNICALL
Java_app_continuum_tv_Alac_close(JNIEnv *, jclass, jlong h) { delete (Alac *) h; }
