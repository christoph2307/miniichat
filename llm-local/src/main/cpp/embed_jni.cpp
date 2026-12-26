// JNI bridge for embeddings. A library of its own: it works next to a loaded chat model, with and without NPU.
// Kotlin side: app/src/main/kotlin/com/miniichat/search/EmbedLib.kt
#include <jni.h>
#include <atomic>
#include "embed_engine.h"

namespace { std::atomic<bool> g_ready{false}; }

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_miniichat_search_EmbedLib_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint n_threads) {
    if (!g_ready.exchange(true)) {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
    }
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    auto * e = new EmbedEngine();
    const bool ok = e->load(path, n_threads);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ok) { delete e; return 0; }
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_com_miniichat_search_EmbedLib_nativeFree(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<EmbedEngine *>(handle);
}

// UTF-8 in, unit vector out; null on failure
JNIEXPORT jfloatArray JNICALL
Java_com_miniichat_search_EmbedLib_nativeEmbed(JNIEnv * env, jobject, jlong handle, jbyteArray jtext) {
    auto * e = reinterpret_cast<EmbedEngine *>(handle);
    if (!e || !jtext) return nullptr;
    const jsize n = env->GetArrayLength(jtext);
    std::string text(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(jtext, 0, n, reinterpret_cast<jbyte *>(&text[0]));
    const std::vector<float> v = e->embed(text);
    if (v.empty()) return nullptr;
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(v.size()));
    if (out) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
    return out;
}

} // extern "C"
