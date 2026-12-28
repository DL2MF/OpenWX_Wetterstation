// JNI entry points for de.phoenixsdr.dsp.NativeDsp.

#include <jni.h>

#include "pipeline.h"
#include "sdr_rtl/rtl_device.h"

using phx::Pipeline;

namespace {

Pipeline* get(jlong h) { return reinterpret_cast<Pipeline*>(h); }

// NewStringUTF wants Modified UTF-8: no NUL bytes, no 4-byte sequences (those
// become surrogate pairs) and no broken sequences. Decoded text can carry any
// byte (rtl_433 strings, bit errors); CheckJNI aborts the app
// on such input, so it is made valid here: 4-byte characters as a surrogate
// pair, anything malformed as '?'.
jstring toJ(JNIEnv* env, const std::string& in) {
    std::string o;
    o.reserve(in.size());
    const auto* p = reinterpret_cast<const unsigned char*>(in.data());
    const size_t n = in.size();
    auto cont = [&](size_t i) { return i < n && (p[i] & 0xC0) == 0x80; };
    for (size_t i = 0; i < n;) {
        const unsigned char c = p[i];
        if (c >= 0x01 && c < 0x80) { o += static_cast<char>(c); ++i; continue; }
        if (c >= 0xC2 && c < 0xE0 && cont(i + 1)) { o.append(in, i, 2); i += 2; continue; }
        if (c >= 0xE0 && c < 0xF0 && cont(i + 1) && cont(i + 2)) {
            const unsigned cp = ((c & 0x0Fu) << 12) | ((p[i + 1] & 0x3Fu) << 6) | (p[i + 2] & 0x3Fu);
            if (cp >= 0x800 && (cp < 0xD800 || cp > 0xDFFF)) { o.append(in, i, 3); i += 3; continue; }
        }
        if (c >= 0xF0 && c < 0xF5 && cont(i + 1) && cont(i + 2) && cont(i + 3)) {
            const unsigned cp = ((c & 0x07u) << 18) | ((p[i + 1] & 0x3Fu) << 12) | ((p[i + 2] & 0x3Fu) << 6) | (p[i + 3] & 0x3Fu);
            if (cp >= 0x10000 && cp <= 0x10FFFF) {
                for (unsigned u : {0xD800u + ((cp - 0x10000u) >> 10), 0xDC00u + ((cp - 0x10000u) & 0x3FFu)}) {
                    o += static_cast<char>(0xE0 | (u >> 12));
                    o += static_cast<char>(0x80 | ((u >> 6) & 0x3F));
                    o += static_cast<char>(0x80 | (u & 0x3F));
                }
                i += 4;
                continue;
            }
        }
        o += '?';
        ++i;
    }
    return env->NewStringUTF(o.c_str());
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeCreate(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new Pipeline());
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeDestroy(JNIEnv*, jclass, jlong h) {
    delete get(h);
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeConfigure(JNIEnv*, jclass, jlong h, jdouble rate, jint fftSize,
                                                 jint averages, jdouble fps, jint decimation) {
    get(h)->configure(rate, static_cast<size_t>(fftSize), static_cast<unsigned>(averages), fps,
                      static_cast<unsigned>(decimation));
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativePushAirspy(JNIEnv* env, jclass, jlong h, jobject buffer, jint bytes) {
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!data || bytes <= 0) return JNI_FALSE;
    return get(h)->pushAirspy(data, static_cast<size_t>(bytes)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativePushDemo(JNIEnv*, jclass, jlong h, jint count, jdouble centerHz) {
    return get(h)->pushDemo(static_cast<size_t>(count), centerHz) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeFrameId(JNIEnv*, jclass, jlong h) {
    return static_cast<jlong>(get(h)->frameId());
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSetIsm(JNIEnv*, jclass, jlong h, jboolean on, jdouble centerHz, jdouble freqHz) {
    return get(h)->setIsm(on == JNI_TRUE, centerHz, freqHz) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeIsmDevices(JNIEnv*, jclass, jlong h) { return static_cast<jint>(get(h)->ismDevices()); }

JNIEXPORT jstring JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeMessages(JNIEnv* env, jclass, jlong h, jlong afterId) {
    return toJ(env, get(h)->messagesJson(afterId));
}

// --- sweep ------------------------------------------------------------------

JNIEXPORT jint JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepConfigure(JNIEnv*, jclass, jlong h, jdouble startHz, jdouble stopHz,
                                                      jdouble rate, jint fftSize, jint averages, jdouble usable,
                                                      jint history) {
    get(h)->configureSweep(startHz, stopHz, rate, static_cast<size_t>(fftSize), static_cast<unsigned>(averages), usable,
                           static_cast<unsigned>(history));
    auto s = get(h)->sweep();
    return s ? static_cast<jint>(s->hopCount()) : 0;
}

JNIEXPORT jdouble JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepHopCenter(JNIEnv*, jclass, jlong h, jint hop) {
    auto s = get(h)->sweep();
    return s && hop >= 0 && static_cast<size_t>(hop) < s->hopCount() ? s->hopCenter(static_cast<size_t>(hop)) : 0.0;
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepBegin(JNIEnv*, jclass, jlong h, jint hop) {
    get(h)->sweepBegin(static_cast<size_t>(hop));
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepPushAirspy(JNIEnv* env, jclass, jlong h, jobject buffer, jint bytes,
                                                       jboolean collect) {
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!data || bytes <= 0) return JNI_FALSE;
    return get(h)->sweepPushAirspy(data, static_cast<size_t>(bytes), collect == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSetAirspyPacking(JNIEnv*, jclass, jlong h, jboolean on) {
    get(h)->setAirspyPacking(on == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepPushDemo(JNIEnv*, jclass, jlong h, jint count) {
    return get(h)->sweepPushDemo(static_cast<size_t>(count)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepRead(JNIEnv* env, jclass, jlong h, jfloatArray out, jdouble fromHz,
                                                 jdouble toHz) {
    auto s = get(h)->sweep();
    const jsize n = env->GetArrayLength(out);
    if (!s || n <= 0) return 0;
    jfloat* dst = env->GetFloatArrayElements(out, nullptr);
    if (!dst) return 0;
    const uint64_t sweeps = s->read(dst, static_cast<size_t>(n), fromHz, toHz);
    env->ReleaseFloatArrayElements(out, dst, 0);
    return static_cast<jlong>(sweeps);
}

// [sweeps, hopsDone, noiseFloorDb]
JNIEXPORT jdoubleArray JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepStats(JNIEnv* env, jclass, jlong h) {
    auto s = get(h)->sweep();
    jdouble v[3] = {0, 0, -200};
    if (s) {
        v[0] = static_cast<double>(s->sweeps());
        v[1] = static_cast<double>(s->hopsDone());
        v[2] = s->noiseFloorDb();
    }
    jdoubleArray arr = env->NewDoubleArray(3);
    env->SetDoubleArrayRegion(arr, 0, 3, v);
    return arr;
}

// 5 values per signal: startHz, stopHz, peakHz, peakDb, snrDb
JNIEXPORT jdoubleArray JNICALL
Java_de_phoenixsdr_dsp_NativeDsp_nativeSweepSignals(JNIEnv* env, jclass, jlong h, jfloat thresholdDb, jdouble mergeHz) {
    auto s = get(h)->sweep();
    std::vector<phx::SweepSignal> sig;
    if (s) sig = s->signals(thresholdDb, mergeHz);
    std::vector<jdouble> v;
    v.reserve(sig.size() * 5);
    for (const auto& x : sig) {
        v.push_back(x.startHz);
        v.push_back(x.stopHz);
        v.push_back(x.peakHz);
        v.push_back(x.peakDb);
        v.push_back(x.snrDb);
    }
    jdoubleArray arr = env->NewDoubleArray(static_cast<jsize>(v.size()));
    if (!v.empty()) env->SetDoubleArrayRegion(arr, 0, static_cast<jsize>(v.size()), v.data());
    return arr;
}


// --- RTL-SDR -------------------------------------------------------------------

static phx::RtlDevice* rtl(jlong h) { return reinterpret_cast<phx::RtlDevice*>(h); }

JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeCreate(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new phx::RtlDevice());
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeDestroy(JNIEnv*, jclass, jlong h) {
    delete rtl(h);
}

JNIEXPORT jstring JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeOpen(JNIEnv* env, jclass, jlong h, jint fd) {
    const std::string err = rtl(h)->open(fd);
    return toJ(env, err);
}

JNIEXPORT jstring JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeDescription(JNIEnv* env, jclass, jlong h) {
    return toJ(env, rtl(h)->description());
}

JNIEXPORT jintArray JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeGains(JNIEnv* env, jclass, jlong h) {
    const auto& g = rtl(h)->gains();
    jintArray arr = env->NewIntArray(static_cast<jsize>(g.size()));
    if (!g.empty()) env->SetIntArrayRegion(arr, 0, static_cast<jsize>(g.size()), reinterpret_cast<const jint*>(g.data()));
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeSetFrequency(JNIEnv*, jclass, jlong h, jlong hz) {
    return rtl(h)->setFrequency(static_cast<uint32_t>(hz)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeSetSampleRate(JNIEnv*, jclass, jlong h, jint rate) {
    return rtl(h)->setSampleRate(static_cast<uint32_t>(rate)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeSetGain(JNIEnv*, jclass, jlong h, jint tenths) {
    rtl(h)->setGain(tenths);
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeSetBiasTee(JNIEnv*, jclass, jlong h, jboolean on) {
    rtl(h)->setBiasTee(on == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeStartLive(JNIEnv*, jclass, jlong h, jlong pipeline) {
    return rtl(h)->startLive(get(pipeline)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeStartSweep(JNIEnv* env, jclass, jlong h, jlong pipeline,
                                                      jdoubleArray centers, jint rate, jdouble settleMs) {
    const jsize n = env->GetArrayLength(centers);
    std::vector<double> c(static_cast<size_t>(n));
    env->GetDoubleArrayRegion(centers, 0, n, c.data());
    return rtl(h)->startSweep(get(pipeline), std::move(c), static_cast<uint32_t>(rate), settleMs) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeStop(JNIEnv*, jclass, jlong h) {
    rtl(h)->stop();
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeClose(JNIEnv*, jclass, jlong h) {
    rtl(h)->close();
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_sdr_rtl_RtlNative_nativeFailed(JNIEnv*, jclass, jlong h) {
    return rtl(h)->failed() ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
