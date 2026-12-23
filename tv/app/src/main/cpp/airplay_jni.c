/*
 * TV Home AirPlay bridge: connects the UxPlay protocol core (raop / FairPlay / mdnsd)
 * to Android. Video (H.264 Annex-B) and audio (AAC-ELD / AAC-LC / ALAC frames) are
 * handed to Kotlin, which decodes them with MediaCodec.
 */
#include <jni.h>
#include <string.h>
#include <stdlib.h>
#include <android/log.h>
#include "raop.h"
#include "dnssd.h"
#include <unistd.h>

#undef exit
void uxplay_exit_at(int code, const char *file, int line) {
    __android_log_print(ANDROID_LOG_ERROR, "UxPlay", "FATAL: protocol core called exit(%d) at %s:%d", code, file, line);
    _exit(code);
}

#define TAG "AirPlayNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static JavaVM *g_vm = NULL;
static jobject g_sink = NULL;
static jmethodID m_video, m_audio, m_audioFormat, m_connOpen, m_connClose, m_videoSize, m_volume;
static jmethodID m_vPlay, m_vScrub, m_vRate, m_vStop, m_vInfo;
static raop_t *g_raop = NULL;
static dnssd_t *g_dnssd = NULL;
static double g_volume = 0.0;
/* Bonjour TXT records built by UxPlay; published through Android's NsdManager (system mDNS) */
static unsigned char g_txt[2][1024];
static int g_txt_len[2] = {0, 0};

static JNIEnv *env_attach(int *attached) {
    JNIEnv *env = NULL;
    *attached = 0;
    if ((*g_vm)->GetEnv(g_vm, (void **) &env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) == 0) *attached = 1;
    }
    return env;
}
/* library threads are long-lived; keep them attached (detached automatically at exit by ART) */
#define CHECK_EXC() do { if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); } } while (0)
#define ENV_BEGIN int _att; JNIEnv *env = env_attach(&_att); if (!env || !g_sink) return
#define ENV_BEGIN_R(r) int _att; JNIEnv *env = env_attach(&_att); if (!env || !g_sink) return r

static void cb_log(void *cls, int level, const char *msg) {
    __android_log_print(level <= 3 ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO, "UxPlay", "%s", msg);
}

static void cb_video(void *cls, raop_ntp_t *ntp, video_decode_struct *d) {
    ENV_BEGIN;
    jbyteArray arr = (*env)->NewByteArray(env, d->data_len);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, d->data_len, (const jbyte *) d->data);
    (*env)->CallVoidMethod(env, g_sink, m_video, arr, (jlong) d->ntp_time_remote, (jboolean) d->is_h265); CHECK_EXC();
    (*env)->DeleteLocalRef(env, arr);
}

static void cb_audio(void *cls, raop_ntp_t *ntp, audio_decode_struct *d) {
    ENV_BEGIN;
    jbyteArray arr = (*env)->NewByteArray(env, d->data_len);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, d->data_len, (const jbyte *) d->data);
    (*env)->CallVoidMethod(env, g_sink, m_audio, arr, (jint) d->ct); CHECK_EXC();
    (*env)->DeleteLocalRef(env, arr);
}

static void cb_audio_format(void *cls, unsigned char *ct, unsigned short *spf, bool *usingScreen, bool *isMedia, uint64_t *fmt) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_audioFormat, (jint) *ct, (jint) *spf, (jboolean) *usingScreen); CHECK_EXC();
}

static void cb_conn_init(void *cls) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_connOpen); CHECK_EXC();
}

static void cb_conn_destroy(void *cls) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_connClose); CHECK_EXC();
}

static void cb_conn_reset(void *cls, int reason) { LOGI("conn_reset %d", reason); cb_conn_destroy(cls); }
static void cb_conn_feedback(void *cls) {}
static void cb_video_reset(void *cls, reset_type_t t) { LOGI("video_reset %d", t); }
static void cb_noop(void *cls) {}

static int cb_codec_size(void *cls, video_codec_t codec, unsigned short ws, unsigned short hs,
                         unsigned short xo, unsigned short yo, unsigned short w, unsigned short h) {
    ENV_BEGIN_R(0);
    (*env)->CallVoidMethod(env, g_sink, m_videoSize, (jint) w, (jint) h); CHECK_EXC();
    return 0;
}

static double cb_client_volume(void *cls) { return g_volume; }
static void cb_set_volume(void *cls, float v) {
    g_volume = v;
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_volume, (jfloat) v); CHECK_EXC();
}
static void cb_metadata(void *cls, const void *b, int n) {}
static void cb_progress(void *cls, uint32_t *s, uint32_t *c, uint32_t *e) {}
static void cb_admit(void *cls, char *id, char *model, char *name, bool *admit) {
    LOGI("client %s (%s)", name ? name : "?", model ? model : "?");
    *admit = true;
}
static void cb_pin(void *cls, char *pin) {}
static void cb_register(void *cls, const char *id, const char *pk, const char *name) {}
static bool cb_check_register(void *cls, const char *pk) { return true; }
static const char *cb_passwd(void *cls, int *len) { *len = 0; return NULL; }
static void cb_dacp(void *cls, const char *a, const char *b) {}
static void cb_remote_id(void *cls, const char *a, const char *b) {}
/* ---- AirPlay video (apps sending a URL or an HLS stream instead of mirroring the screen) ---- */
static void cb_video_play(void *cls, const char *loc, const float pos) {
    ENV_BEGIN;
    LOGI("video play %s at %.1f", loc ? loc : "?", pos);
    jstring js = (*env)->NewStringUTF(env, loc ? loc : "");
    (*env)->CallVoidMethod(env, g_sink, m_vPlay, js, (jfloat) pos); CHECK_EXC();
    (*env)->DeleteLocalRef(env, js);
}
static void cb_video_scrub(void *cls, const float pos) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_vScrub, (jfloat) pos); CHECK_EXC();
}
static void cb_video_rate(void *cls, const float r) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_vRate, (jfloat) r); CHECK_EXC();
}
static void cb_video_stop(void *cls) {
    ENV_BEGIN;
    (*env)->CallVoidMethod(env, g_sink, m_vStop); CHECK_EXC();
}
/* The sender polls this (about once a second) to drive its progress bar and to notice the end. */
static void cb_playback_info(void *cls, playback_info_t *p) {
    ENV_BEGIN;
    jdoubleArray a = (jdoubleArray) (*env)->CallObjectMethod(env, g_sink, m_vInfo); CHECK_EXC();
    if (!a) return;
    jdouble v[4] = {0, 0, 0, 0};
    (*env)->GetDoubleArrayRegion(env, a, 0, 4, v);
    (*env)->DeleteLocalRef(env, a);
    p->duration = v[0]; p->position = v[3] > 0.5 ? -1.0 : v[1]; p->rate = (float) v[2];
    p->seek_start = 0; p->seek_duration = v[0];
    p->ready_to_play = true; p->playback_likely_to_keep_up = true;
    p->playback_buffer_empty = false; p->playback_buffer_full = true;
}
static float cb_playlist_remove(void *cls) {
    ENV_BEGIN_R(0.0f);
    jdoubleArray a = (jdoubleArray) (*env)->CallObjectMethod(env, g_sink, m_vInfo); CHECK_EXC();
    jdouble v[4] = {0, 0, 0, 0};
    if (a) { (*env)->GetDoubleArrayRegion(env, a, 0, 4, v); (*env)->DeleteLocalRef(env, a); }
    (*env)->CallVoidMethod(env, g_sink, m_vRate, (jfloat) 0.0f); CHECK_EXC();
    return (float) v[1];
}
static void cb_profile(void *cls, const char **p) { *p = NULL; }
static void cb_mirror_running(void *cls, bool r) {}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) { g_vm = vm; return JNI_VERSION_1_6; }

JNIEXPORT jint JNICALL
Java_app_continuum_tv_AirPlayNative_start(JNIEnv *env, jclass clazz, jobject sink, jstring jname,
                                          jbyteArray jhw, jstring jkeyfile, jint width, jint height, jint fps, jint loglevel) {
    if (g_raop) return 0;
    g_sink = (*env)->NewGlobalRef(env, sink);
    jclass c = (*env)->GetObjectClass(env, sink);
    m_video       = (*env)->GetMethodID(env, c, "onVideo", "([BJZ)V");
    m_audio       = (*env)->GetMethodID(env, c, "onAudio", "([BI)V");
    m_audioFormat = (*env)->GetMethodID(env, c, "onAudioFormat", "(IIZ)V");
    m_connOpen    = (*env)->GetMethodID(env, c, "onConnectionOpen", "()V");
    m_connClose   = (*env)->GetMethodID(env, c, "onConnectionClosed", "()V");
    m_videoSize   = (*env)->GetMethodID(env, c, "onVideoSize", "(II)V");
    m_volume      = (*env)->GetMethodID(env, c, "onVolume", "(F)V");
    m_vPlay       = (*env)->GetMethodID(env, c, "onVideoPlay", "(Ljava/lang/String;F)V");
    m_vScrub      = (*env)->GetMethodID(env, c, "onVideoScrub", "(F)V");
    m_vRate       = (*env)->GetMethodID(env, c, "onVideoRate", "(F)V");
    m_vStop       = (*env)->GetMethodID(env, c, "onVideoStop", "()V");
    m_vInfo       = (*env)->GetMethodID(env, c, "playbackInfo", "()[D");

    const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
    const char *keyfile = (*env)->GetStringUTFChars(env, jkeyfile, NULL);
    jsize hwlen = (*env)->GetArrayLength(env, jhw);
    char hw[16]; if (hwlen > 16) hwlen = 16;
    (*env)->GetByteArrayRegion(env, jhw, 0, hwlen, (jbyte *) hw);
    char mac[32];
    snprintf(mac, sizeof mac, "%02X:%02X:%02X:%02X:%02X:%02X",
             (unsigned char) hw[0], (unsigned char) hw[1], (unsigned char) hw[2],
             (unsigned char) hw[3], (unsigned char) hw[4], (unsigned char) hw[5]);

    LOGI("step: dnssd_init");
    int err = 0;
    g_dnssd = dnssd_init(name, strlen(name), hw, hwlen, 0, &err);
    if (err || !g_dnssd) { LOGE("dnssd_init failed %d", err); goto fail; }
    /* UxPlay's feature set: mirroring + audio, FairPlay auth, AirPlay-2 pairing,
       plus bit 0 (video) and bit 4 (HTTP Live Streaming) so apps can send videos to play on the TV */
    int on[] = {0,1,2,4,5,6,7,9,10,11,12,13,14,15,16,17,18,19,20,21,22,25,27,28,30};
    int off[] = {3,8,23,24,26,29,31,42};
    for (unsigned i = 0; i < sizeof on / sizeof *on; i++) dnssd_set_airplay_features(g_dnssd, on[i], 1);
    for (unsigned i = 0; i < sizeof off / sizeof *off; i++) dnssd_set_airplay_features(g_dnssd, off[i], 0);

    LOGI("step: dnssd ok");
    raop_callbacks_t cb;
    memset(&cb, 0, sizeof cb);
    cb.conn_init = cb_conn_init; cb.conn_destroy = cb_conn_destroy; cb.conn_reset = cb_conn_reset;
    cb.conn_feedback = cb_conn_feedback;
    cb.audio_process = cb_audio; cb.video_process = cb_video;
    cb.audio_flush = cb_noop; cb.video_flush = cb_noop; cb.video_pause = cb_noop; cb.video_resume = cb_noop;
    cb.audio_set_client_volume = cb_client_volume; cb.audio_set_volume = cb_set_volume;
    cb.audio_get_format = cb_audio_format; cb.audio_set_metadata = cb_metadata; cb.audio_set_coverart = cb_metadata;
    cb.audio_stop_coverart_rendering = cb_noop; cb.audio_set_progress = cb_progress;
    cb.audio_remote_control_id = cb_remote_id;
    cb.report_client_request = cb_admit; cb.display_pin = cb_pin; cb.register_client = cb_register;
    cb.check_register = cb_check_register; cb.passwd = cb_passwd; cb.export_dacp = cb_dacp;
    cb.video_reset = cb_video_reset; cb.video_set_codec_and_size = cb_codec_size; cb.get_custom_profile = cb_profile;
    cb.mirror_video_running = cb_mirror_running;
    cb.on_video_play = cb_video_play; cb.on_video_scrub = cb_video_scrub; cb.on_video_rate = cb_video_rate;
    cb.on_video_stop = cb_video_stop; cb.on_video_playlist_remove = cb_playlist_remove;
    cb.on_video_acquire_playback_info = cb_playback_info;

    LOGI("step: raop_init");
    g_raop = raop_init(&cb);
    if (!g_raop) { LOGE("raop_init failed"); goto fail; }
    raop_set_log_callback(g_raop, cb_log, NULL);
    raop_set_log_level(g_raop, loglevel);
    LOGI("step: raop_init2 %s %s", mac, keyfile);
    if (raop_init2(g_raop, 1, mac, keyfile)) { LOGE("raop_init2 failed"); goto fail; }
    raop_set_plist(g_raop, "width", width);
    raop_set_plist(g_raop, "height", height);
    raop_set_plist(g_raop, "refreshRate", fps);
    raop_set_plist(g_raop, "maxFPS", fps);
    raop_set_plist(g_raop, "hls", 1);
    raop_set_lang(g_raop, "en", NULL, "en");
    unsigned short tcp[3] = {0, 0, 0}, udp[3] = {0, 0, 0};
    raop_set_tcp_ports(g_raop, tcp);
    raop_set_udp_ports(g_raop, udp);
    unsigned short port = raop_get_port(g_raop);
    LOGI("step: start_httpd");
    raop_start_httpd(g_raop, &port);
    raop_set_port(g_raop, port);
    raop_set_dnssd(g_raop, g_dnssd);
    LOGI("step: register");
    if (dnssd_register_raop(g_dnssd, port)) LOGE("register raop failed");
    if (dnssd_register_airplay(g_dnssd, port)) LOGE("register airplay failed");
    {
        int n = 0;
        const char *t = dnssd_get_raop_txt(g_dnssd, &n);
        if (t && n > 0 && n <= 1024) { memcpy(g_txt[0], t, n); g_txt_len[0] = n; }
        t = dnssd_get_airplay_txt(g_dnssd, &n);
        if (t && n > 0 && n <= 1024) { memcpy(g_txt[1], t, n); g_txt_len[1] = n; }
        LOGI("txt raop=%d airplay=%d bytes", g_txt_len[0], g_txt_len[1]);
    }
    /* Android's own mDNS (NsdManager) does the advertising; stop UxPlay's built-in responder */
    dnssd_unregister_raop(g_dnssd);
    dnssd_unregister_airplay(g_dnssd);
    LOGI("AirPlay receiver '%s' listening on port %u", name, port);

    (*env)->ReleaseStringUTFChars(env, jname, name);
    (*env)->ReleaseStringUTFChars(env, jkeyfile, keyfile);
    return port;
fail:
    (*env)->ReleaseStringUTFChars(env, jname, name);
    (*env)->ReleaseStringUTFChars(env, jkeyfile, keyfile);
    if (g_raop) { raop_destroy(g_raop); g_raop = NULL; }
    if (g_dnssd) { dnssd_destroy(g_dnssd); g_dnssd = NULL; }
    return -1;
}

JNIEXPORT void JNICALL
Java_app_continuum_tv_AirPlayNative_stop(JNIEnv *env, jclass clazz) {
    if (g_dnssd) { dnssd_unregister_raop(g_dnssd); dnssd_unregister_airplay(g_dnssd); }
    if (g_raop) { raop_destroy(g_raop); g_raop = NULL; }
    if (g_dnssd) { dnssd_destroy(g_dnssd); g_dnssd = NULL; }
    if (g_sink) { (*env)->DeleteGlobalRef(env, g_sink); g_sink = NULL; }
}

/* Returns the TXT record (0 = _raop._tcp, 1 = _airplay._tcp) as "key=value" strings. */
JNIEXPORT jobjectArray JNICALL
Java_app_continuum_tv_AirPlayNative_txt(JNIEnv *env, jclass clazz, jint which) {
    if (which < 0 || which > 1) return NULL;
    const unsigned char *b = g_txt[which];
    int len = g_txt_len[which], count = 0;
    for (int i = 0; i < len; i += 1 + b[i]) count++;
    jobjectArray arr = (*env)->NewObjectArray(env, count, (*env)->FindClass(env, "java/lang/String"), NULL);
    char item[256];
    int idx = 0;
    for (int i = 0; i < len && idx < count; i += 1 + b[i]) {
        int l = b[i]; if (l > 255) l = 255;
        memcpy(item, b + i + 1, l); item[l] = 0;
        jstring js = (*env)->NewStringUTF(env, item);
        (*env)->SetObjectArrayElement(env, arr, idx++, js);
        (*env)->DeleteLocalRef(env, js);
    }
    return arr;
}
