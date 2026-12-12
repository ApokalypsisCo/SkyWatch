/*
 * SkyWatch: JNI bridge between the ATAK plugin and librtlsdr.
 *
 * Copyright (C) 2026 the SkyWatch authors.
 * This file is part of SkyWatch and links with librtlsdr (GPL-2.0-or-later) and libusb
 * (LGPL-2.1-or-later); it is distributed under the GNU General Public License, version 2 or
 * (at your option) any later version. See licenses/ and NOTICE in the plugin source.
 *
 * Samples go from the dongle straight into a Java direct ByteBuffer: one memcpy per USB
 * transfer, no sockets and no second app.
 */
#include <jni.h>
#include <errno.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "rtl-sdr.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "SkyWatchRtl", __VA_ARGS__)
#else
#define LOGW(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

#define BUF_COUNT 16
#define BUF_BYTES 65536   /* a multiple of 512, about 16 ms of samples at 2 MS/s */

typedef struct {
    rtlsdr_dev_t *dev;
} handle_t;

typedef struct {
    JNIEnv *env;
    jobject sink;
    jmethodID onSamples;
    unsigned char *dst;
    jlong cap;
    rtlsdr_dev_t *dev;
    int failed;
} reader_t;

static char g_err[256] = "";

static void set_err(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_err, sizeof(g_err), fmt, ap);
    va_end(ap);
    LOGW("%s", g_err);
}

static const char *tuner_name(int t)
{
    switch (t) {
    case RTLSDR_TUNER_E4000: return "E4000";
    case RTLSDR_TUNER_FC0012: return "FC0012";
    case RTLSDR_TUNER_FC0013: return "FC0013";
    case RTLSDR_TUNER_FC2580: return "FC2580";
    case RTLSDR_TUNER_R820T: return "R820T/R820T2";
    case RTLSDR_TUNER_R828D: return "R828D";
    default: return "unknown tuner";
    }
}

/** Opens the dongle behind an Android USB file descriptor and tunes it. Returns a handle or 0. */
JNIEXPORT jlong JNICALL Java_com_skywatch_atak_usb_RtlNative_open(JNIEnv *env, jclass cls, jint fd,
        jint sampleRate, jlong freqHz, jint ppm, jint gainTenthsDb, jboolean agc)
{
    rtlsdr_dev_t *dev = NULL;
    handle_t *h;
    int r, n, i, best;
    int *gains;

    (void) env;
    (void) cls;
    g_err[0] = 0;
    if (fd < 0) {
        set_err("no USB file descriptor");
        return 0;
    }
    int own = dup(fd);              /* libusb closes its copy; Java closes the original */
    if (own < 0) {
        set_err("dup failed: %s", strerror(errno));
        return 0;
    }
    r = rtlsdr_open_fd(&dev, own);
    if (r < 0 || !dev) {
        set_err("could not open the dongle (%d)", r);
        return 0;
    }
    if (rtlsdr_set_sample_rate(dev, (uint32_t) sampleRate) < 0) {
        set_err("could not set the sample rate");
        goto fail;
    }
    if (rtlsdr_set_center_freq(dev, (uint32_t) freqHz) < 0) {
        set_err("could not tune to %u Hz", (unsigned) freqHz);
        goto fail;
    }
    if (ppm != 0)
        rtlsdr_set_freq_correction(dev, ppm);   /* -2 means unchanged, which is fine */
    rtlsdr_set_agc_mode(dev, agc ? 1 : 0);
    if (gainTenthsDb < 0) {
        rtlsdr_set_tuner_gain_mode(dev, 0);
    } else {
        rtlsdr_set_tuner_gain_mode(dev, 1);
        n = rtlsdr_get_tuner_gains(dev, NULL);
        if (n > 0 && n < 64) {
            gains = (int *) malloc(sizeof(int) * (size_t) n);
            if (gains) {
                rtlsdr_get_tuner_gains(dev, gains);
                best = 0;
                for (i = 1; i < n; i++)
                    if (abs(gains[i] - gainTenthsDb) < abs(gains[best] - gainTenthsDb))
                        best = i;
                rtlsdr_set_tuner_gain(dev, gains[best]);
                free(gains);
            }
        }
    }
    rtlsdr_reset_buffer(dev);
    h = (handle_t *) calloc(1, sizeof(handle_t));
    if (!h) {
        set_err("out of memory");
        goto fail;
    }
    h->dev = dev;
    return (jlong) (intptr_t) h;
fail:
    rtlsdr_close(dev);
    return 0;
}

JNIEXPORT jstring JNICALL Java_com_skywatch_atak_usb_RtlNative_info(JNIEnv *env, jclass cls, jlong handle)
{
    char man[256] = "", prod[256] = "", ser[256] = "", text[900];
    handle_t *h = (handle_t *) (intptr_t) handle;

    (void) cls;
    if (!h)
        return (*env)->NewStringUTF(env, "");
    rtlsdr_get_usb_strings(h->dev, man, prod, ser);
    snprintf(text, sizeof(text), "%s %s, %s tuner, %d gain steps", man, prod,
            tuner_name((int) rtlsdr_get_tuner_type(h->dev)), rtlsdr_get_tuner_gains(h->dev, NULL));
    return (*env)->NewStringUTF(env, text);
}

static void on_samples(unsigned char *buf, uint32_t len, void *ctx)
{
    reader_t *c = (reader_t *) ctx;

    if (c->failed)
        return;
    if ((jlong) len > c->cap)
        len = (uint32_t) c->cap;
    memcpy(c->dst, buf, len);
    (*c->env)->CallVoidMethod(c->env, c->sink, c->onSamples, (jint) len);
    if ((*c->env)->ExceptionCheck(c->env)) {
        (*c->env)->ExceptionClear(c->env);
        c->failed = 1;
        rtlsdr_cancel_async(c->dev);
    }
}

/**
 * Streams samples until stop() is called or the dongle goes away. Blocks the calling Java
 * thread, which is also the thread that receives the callbacks. Returns 0 after a normal stop.
 */
JNIEXPORT jint JNICALL Java_com_skywatch_atak_usb_RtlNative_readLoop(JNIEnv *env, jclass cls, jlong handle,
        jobject buffer, jobject sink)
{
    handle_t *h = (handle_t *) (intptr_t) handle;
    reader_t c;
    jclass sinkClass;
    int r;

    (void) cls;
    if (!h || !buffer || !sink)
        return -1;
    memset(&c, 0, sizeof(c));
    c.env = env;
    c.sink = sink;
    sinkClass = (*env)->GetObjectClass(env, sink);
    c.onSamples = (*env)->GetMethodID(env, sinkClass, "onSamples", "(I)V");
    c.dst = (unsigned char *) (*env)->GetDirectBufferAddress(env, buffer);
    c.cap = (*env)->GetDirectBufferCapacity(env, buffer);
    c.dev = h->dev;
    if (!c.onSamples || !c.dst || c.cap < BUF_BYTES) {
        (*env)->ExceptionClear(env);
        set_err("bad sample buffer");
        return -2;
    }
    r = rtlsdr_read_async(h->dev, on_samples, &c, BUF_COUNT, BUF_BYTES);
    if (c.failed)
        return -3;
    return r;
}

/** Thread safe: makes readLoop return. */
JNIEXPORT void JNICALL Java_com_skywatch_atak_usb_RtlNative_stop(JNIEnv *env, jclass cls, jlong handle)
{
    handle_t *h = (handle_t *) (intptr_t) handle;

    (void) env;
    (void) cls;
    if (h && h->dev)
        rtlsdr_cancel_async(h->dev);
}

/** Only after readLoop has returned. */
JNIEXPORT void JNICALL Java_com_skywatch_atak_usb_RtlNative_close(JNIEnv *env, jclass cls, jlong handle)
{
    handle_t *h = (handle_t *) (intptr_t) handle;

    (void) env;
    (void) cls;
    if (!h)
        return;
    if (h->dev)
        rtlsdr_close(h->dev);
    free(h);
}

JNIEXPORT jstring JNICALL Java_com_skywatch_atak_usb_RtlNative_lastError(JNIEnv *env, jclass cls)
{
    (void) cls;
    return (*env)->NewStringUTF(env, g_err);
}

JNIEXPORT jint JNICALL Java_com_skywatch_atak_usb_RtlNative_bufferBytes(JNIEnv *env, jclass cls)
{
    (void) env;
    (void) cls;
    return BUF_BYTES;
}
