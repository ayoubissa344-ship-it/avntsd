// JNI entry points for com.avntsd.util.NativeSha256. Thin wrappers over the C ABI; no logic lives here.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include <jni.h>

#include <cstdlib>

#include "avntsd/hash.h"

namespace {
constexpr jint kExpectedMajor = 1;

void throw_illegal_argument(JNIEnv *env, const char *message) {
    jclass cls = env->FindClass("java/lang/IllegalArgumentException");
    if (cls) env->ThrowNew(cls, message);
}
}  // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_com_avntsd_util_NativeSha256_abiVersion(JNIEnv *, jclass) {
    return static_cast<jint>(avntsd_abi_version());
}

JNIEXPORT jstring JNICALL Java_com_avntsd_util_NativeSha256_backendName0(JNIEnv *env, jclass) {
    return env->NewStringUTF(avntsd_backend_name());
}

JNIEXPORT jint JNICALL Java_com_avntsd_util_NativeSha256_backendFlags0(JNIEnv *, jclass) {
    return static_cast<jint>(avntsd_backend_flags());
}

JNIEXPORT jint JNICALL Java_com_avntsd_util_NativeSha256_batchLanes0(JNIEnv *, jclass) {
    return static_cast<jint>(avntsd_batch_lanes());
}

JNIEXPORT jint JNICALL Java_com_avntsd_util_NativeSha256_selfTest(JNIEnv *, jclass) {
    return static_cast<jint>(avntsd_selftest());
}

// Hashes data[off, off+len) into out[0, 32). The caller (Java) has already range-checked the arguments;
// they are re-checked here because this is the trust boundary.
JNIEXPORT void JNICALL Java_com_avntsd_util_NativeSha256_sha256Array(JNIEnv *env, jclass, jbyteArray data, jint off,
                                                                    jint len, jbyteArray out) {
    if (!data || !out || off < 0 || len < 0) { throw_illegal_argument(env, "invalid arguments"); return; }
    const jsize data_len = env->GetArrayLength(data);
    if (static_cast<jlong>(off) + len > data_len || env->GetArrayLength(out) < 32) {
        throw_illegal_argument(env, "range outside array");
        return;
    }
    // Critical access avoids a copy; the Java side bounds `len` so GC is never blocked for long.
    void *in = env->GetPrimitiveArrayCritical(data, nullptr);
    if (!in) return;  // OutOfMemoryError is pending
    uint8_t digest[32];
    const int status = avntsd_sha256(static_cast<const uint8_t *>(in) + off, static_cast<size_t>(len), digest);
    env->ReleasePrimitiveArrayCritical(data, in, JNI_ABORT);
    if (status != AVNTSD_OK) { throw_illegal_argument(env, "native hashing failed"); return; }
    env->SetByteArrayRegion(out, 0, 32, reinterpret_cast<const jbyte *>(digest));
}

// Hashes `count` messages packed in a direct buffer. spans = {offset0, length0, offset1, length1, ...}.
// Digest i is written to out[32*i ...). All spans are validated against the buffer capacity.
JNIEXPORT void JNICALL Java_com_avntsd_util_NativeSha256_sha256BatchNative(JNIEnv *env, jclass, jobject packed,
                                                                    jlongArray spans, jint count, jobject out) {
    if (!packed || !spans || !out || count < 0) { throw_illegal_argument(env, "invalid arguments"); return; }
    uint8_t *base = static_cast<uint8_t *>(env->GetDirectBufferAddress(packed));
    uint8_t *dest = static_cast<uint8_t *>(env->GetDirectBufferAddress(out));
    const jlong capacity = env->GetDirectBufferCapacity(packed);
    const jlong out_capacity = env->GetDirectBufferCapacity(out);
    if (!base || !dest || capacity < 0 || out_capacity < static_cast<jlong>(count) * 32 ||
        env->GetArrayLength(spans) < count * 2) {
        throw_illegal_argument(env, "buffers must be direct and large enough");
        return;
    }
    if (count == 0) return;
    const void **msgs = static_cast<const void **>(std::malloc(sizeof(void *) * static_cast<size_t>(count)));
    size_t *lens = static_cast<size_t *>(std::malloc(sizeof(size_t) * static_cast<size_t>(count)));
    jlong *raw = static_cast<jlong *>(std::malloc(sizeof(jlong) * 2 * static_cast<size_t>(count)));
    if (!msgs || !lens || !raw) {
        std::free(msgs); std::free(lens); std::free(raw);
        jclass oom = env->FindClass("java/lang/OutOfMemoryError");
        if (oom) env->ThrowNew(oom, "native batch scratch");
        return;
    }
    env->GetLongArrayRegion(spans, 0, count * 2, raw);
    bool ok = !env->ExceptionCheck();
    for (jint i = 0; ok && i < count; ++i) {
        const jlong offset = raw[2 * i], length = raw[2 * i + 1];
        if (offset < 0 || length < 0 || offset > capacity || length > capacity - offset) ok = false;
        else { msgs[i] = base + offset; lens[i] = static_cast<size_t>(length); }
    }
    if (ok) ok = avntsd_sha256_batch(msgs, lens, static_cast<size_t>(count), dest) == AVNTSD_OK;
    std::free(msgs); std::free(lens); std::free(raw);
    if (!ok && !env->ExceptionCheck()) throw_illegal_argument(env, "span outside buffer or native failure");
}

JNIEXPORT jboolean JNICALL Java_com_avntsd_util_NativeSha256_abiCompatible(JNIEnv *, jclass) {
    return (static_cast<jint>(avntsd_abi_version()) >> 16) == kExpectedMajor ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
