#include <jni.h>

#include <vector>

#include "smartscan.h"

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_smartscan_print_Native_##name

static jbyteArray toJava(JNIEnv* env, uint8_t* buf, int len) {
    if (!buf) return nullptr;
    jbyteArray arr = env->NewByteArray(len);
    if (arr) env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(buf));
    ss_free(buf);
    return arr;
}

// info[0]=recommended mode, info[1]=applied mode, info[2]=width, info[3]=height
JNI(jlong, process)(JNIEnv* env, jclass, jbyteArray data, jint mode, jint crop, jint rot,
                    jfloatArray quad, jintArray info) {
    if (!data) return 0;
    jsize len = env->GetArrayLength(data);
    jbyte* bytes = env->GetByteArrayElements(data, nullptr);
    if (!bytes) return 0;
    int rec = 0;
    float q[8];
    bool haveQuad = quad && env->GetArrayLength(quad) >= 8;
    if (haveQuad) env->GetFloatArrayRegion(quad, 0, 8, q);
    SSPage* p = ss_process_q(reinterpret_cast<const uint8_t*>(bytes), len, mode, crop, rot,
                             haveQuad ? q : nullptr, &rec);
    env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    if (!p) return 0;
    if (info && env->GetArrayLength(info) >= 4) {
        jint v[4] = {rec, ss_page_mode(p), ss_page_width(p), ss_page_height(p)};
        env->SetIntArrayRegion(info, 0, 4, v);
    }
    return reinterpret_cast<jlong>(p);
}

JNI(jbyteArray, encode)(JNIEnv* env, jclass, jlong handle, jint fmt, jint quality, jint maxSide) {
    int len = 0;
    uint8_t* buf = ss_page_encode(reinterpret_cast<SSPage*>(handle), fmt, quality, maxSide, &len);
    return toJava(env, buf, len);
}

JNI(void, free)(JNIEnv*, jclass, jlong handle) { ss_page_free(reinterpret_cast<SSPage*>(handle)); }

JNI(jbyteArray, buildPdf)(JNIEnv* env, jclass, jlongArray handles, jdouble paperW, jdouble paperH,
                          jdouble margin, jint quality) {
    jsize n = env->GetArrayLength(handles);
    std::vector<jlong> h(n);
    env->GetLongArrayRegion(handles, 0, n, h.data());
    std::vector<SSPage*> pages(n);
    for (jsize i = 0; i < n; ++i) pages[i] = reinterpret_cast<SSPage*>(h[i]);
    int len = 0;
    uint8_t* buf = ss_build_pdf(pages.data(), n, paperW, paperH, margin, quality, &len);
    return toJava(env, buf, len);
}

// y: Y plane bytes. out[0..7] = corners, out[8] = sharpness, out[9] = brightness, out[10] = aspect.
JNI(jboolean, detectGray)(JNIEnv* env, jclass, jbyteArray y, jint w, jint h, jint stride, jint rot,
                          jfloatArray out) {
    if (!y || !out || env->GetArrayLength(out) < 11) return JNI_FALSE;
    jsize len = env->GetArrayLength(y);
    if (static_cast<long long>(stride) * (h - 1) + w > len) return JNI_FALSE;
    jbyte* bytes = env->GetByteArrayElements(y, nullptr);
    if (!bytes) return JNI_FALSE;
    float q[8] = {0}, st[3] = {0, 0, 0};
    int ok = ss_detect_gray(reinterpret_cast<const uint8_t*>(bytes), w, h, stride, rot, q, st);
    env->ReleaseByteArrayElements(y, bytes, JNI_ABORT);
    float res[11] = {q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], st[0], st[1], st[2]};
    env->SetFloatArrayRegion(out, 0, 11, res);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNI(jboolean, detectImage)(JNIEnv* env, jclass, jbyteArray data, jint rot, jfloatArray out) {
    if (!data || !out || env->GetArrayLength(out) < 8) return JNI_FALSE;
    jsize len = env->GetArrayLength(data);
    jbyte* bytes = env->GetByteArrayElements(data, nullptr);
    if (!bytes) return JNI_FALSE;
    float q[8] = {0};
    int ok = ss_detect_image(reinterpret_cast<const uint8_t*>(bytes), len, rot, q);
    env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    if (ok) env->SetFloatArrayRegion(out, 0, 8, q);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNI(jlong, fromImage)(JNIEnv* env, jclass, jbyteArray data, jint maxSide) {
    if (!data) return 0;
    jsize len = env->GetArrayLength(data);
    jbyte* bytes = env->GetByteArrayElements(data, nullptr);
    if (!bytes) return 0;
    SSPage* p = ss_page_from_image(reinterpret_cast<const uint8_t*>(bytes), len, maxSide);
    env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    return reinterpret_cast<jlong>(p);
}

JNI(void, adjust)(JNIEnv*, jclass, jlong handle, jint brightness, jint contrast) {
    ss_page_adjust(reinterpret_cast<SSPage*>(handle), brightness, contrast);
}
