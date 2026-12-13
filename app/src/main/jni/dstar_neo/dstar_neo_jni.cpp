#include <jni.h>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <new>

extern "C" {
#include "mbelib-neo/mbelib.h"
}

namespace {

/*
 * ARCH-owned JNI boundary for mbelib-neo's native D-STAR codec.
 *
 * Encoder and decoder state are intentionally separate: D-Star transmit and
 * receive can be active on different threads. The two locks keep their
 * prediction history independent and avoid sharing the old MBEVocoder state.
 */
struct DStarNeoContext {
    mbe_ambe2400_encoder* enc = nullptr;
    mbe_parms enc_cur{};
    mbe_parms enc_prev{};
    mbe_parms enc_prev_enhanced{};
    mbe_parms dec_cur{};
    mbe_parms dec_prev{};
    mbe_parms dec_prev_enhanced{};
    std::mutex enc_lock;
    std::mutex dec_lock;

    DStarNeoContext() {
        enc = mbe_ambe2400EncoderAlloc();
        if (enc) reset_locked();
    }

    ~DStarNeoContext() {
        if (enc) {
            mbe_ambe2400EncoderFree(enc);
            enc = nullptr;
        }
    }

    void reset_locked() {
        if (enc) mbe_ambe2400EncoderReset(enc);
        mbe_initMbeParms(&enc_cur, &enc_prev, &enc_prev_enhanced);
        mbe_initMbeParms(&dec_cur, &dec_prev, &dec_prev_enhanced);
    }

    void reset() {
        std::lock_guard<std::mutex> e(enc_lock);
        std::lock_guard<std::mutex> d(dec_lock);
        reset_locked();
    }

    bool encode(const short* pcm160, uint8_t out9[9]) {
        if (!enc || !pcm160 || !out9) return false;
        std::lock_guard<std::mutex> lock(enc_lock);

        char ambe_bits[49] = {};
        char ambe_frame[4][24] = {};
        const int rc = mbe_encodeAmbe2400ParmsShort(
                enc, pcm160, ambe_bits, &enc_cur, &enc_prev);
        if (rc < 0) return false;

        if (mbe_encodeAmbe3600x2400Frame(ambe_bits, ambe_frame) < 0) return false;
        if (mbe_encodeDStarDVData(ambe_frame, out9) < 0) return false;

        mbe_moveMbeParms(&enc_cur, &enc_prev);
        return true;
    }

    bool decode(const uint8_t in9[9], short* pcm160) {
        if (!in9 || !pcm160) return false;
        std::lock_guard<std::mutex> lock(dec_lock);

        char ambe_frame[4][24] = {};
        char ambe_bits[49] = {};
        if (mbe_decodeDStarDVData(in9, ambe_frame) < 0) return false;

        /* ProxDMR uses these same mbelib-neo tuning values for D-Star RX. */
        mbe_set_tuning(1, 1.05925373f, 0.84139514f);

        mbe_process_result result;
        mbe_initProcessResult(&result);
        const int rc = mbe_processAmbe3600x2400Frame(
                pcm160, &result, ambe_frame, ambe_bits,
                &dec_cur, &dec_prev, &dec_prev_enhanced);
        return rc >= 0;
    }
};

inline DStarNeoContext* get(jlong h) {
    return reinterpret_cast<DStarNeoContext*>(static_cast<intptr_t>(h));
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_cn_arch_dmr_DStarVocoder_nativeCreate(JNIEnv*, jclass) {
    DStarNeoContext* ctx = new (std::nothrow) DStarNeoContext();
    if (!ctx || !ctx->enc) {
        delete ctx;
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(ctx));
}

JNIEXPORT void JNICALL
Java_cn_arch_dmr_DStarVocoder_nativeDestroy(JNIEnv*, jclass, jlong h) {
    delete get(h);
}

JNIEXPORT jint JNICALL
Java_cn_arch_dmr_DStarVocoder_nativeReset(JNIEnv*, jclass, jlong h) {
    DStarNeoContext* ctx = get(h);
    if (!ctx) return -1;
    ctx->reset();
    return 0;
}

JNIEXPORT jint JNICALL
Java_cn_arch_dmr_DStarVocoder_nativeEncode(
        JNIEnv* env, jclass, jlong h, jshortArray pcm, jbyteArray out) {
    DStarNeoContext* ctx = get(h);
    if (!ctx || !pcm || !out) return -1;
    if (env->GetArrayLength(pcm) != 160 || env->GetArrayLength(out) != 9) return -2;

    jshort* p = env->GetShortArrayElements(pcm, nullptr);
    jbyte* o = env->GetByteArrayElements(out, nullptr);
    if (!p || !o) {
        if (p) env->ReleaseShortArrayElements(pcm, p, JNI_ABORT);
        if (o) env->ReleaseByteArrayElements(out, o, JNI_ABORT);
        return -3;
    }

    const bool ok = ctx->encode(
            reinterpret_cast<const short*>(p),
            reinterpret_cast<uint8_t*>(o));

    env->ReleaseShortArrayElements(pcm, p, JNI_ABORT);
    env->ReleaseByteArrayElements(out, o, ok ? 0 : JNI_ABORT);
    return ok ? 0 : -4;
}

JNIEXPORT jint JNICALL
Java_cn_arch_dmr_DStarVocoder_nativeDecode(
        JNIEnv* env, jclass, jlong h, jbyteArray in, jshortArray pcm) {
    DStarNeoContext* ctx = get(h);
    if (!ctx || !in || !pcm) return -1;
    if (env->GetArrayLength(in) != 9 || env->GetArrayLength(pcm) != 160) return -2;

    jbyte* i = env->GetByteArrayElements(in, nullptr);
    jshort* p = env->GetShortArrayElements(pcm, nullptr);
    if (!i || !p) {
        if (i) env->ReleaseByteArrayElements(in, i, JNI_ABORT);
        if (p) env->ReleaseShortArrayElements(pcm, p, JNI_ABORT);
        return -3;
    }

    const bool ok = ctx->decode(
            reinterpret_cast<const uint8_t*>(i),
            reinterpret_cast<short*>(p));

    env->ReleaseByteArrayElements(in, i, JNI_ABORT);
    env->ReleaseShortArrayElements(pcm, p, ok ? 0 : JNI_ABORT);
    return ok ? 0 : -4;
}

} // extern "C"