// JNI bridge to llama.cpp for small on-device language models (GGUF).
// Kotlin side: app/src/main/kotlin/com/miniichat/llm/LlamaLib.kt
//
// Text crosses the boundary as UTF-8 byte arrays (not jstring): JNI's "modified UTF-8"
// would mangle emoji, and token pieces may end in the middle of a multi-byte character.

#include <jni.h>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "llama.h"

#if defined(__ANDROID__)
#include <android/log.h>
#ifdef LLAMA_JNI_NPU
#include <dlfcn.h>
#include <remote.h>
#endif
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "llama_jni", __VA_ARGS__)
#else
#include <cstdio>
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

namespace {

std::atomic<bool> g_abort{false};
std::atomic<bool> g_backend_ready{false};

struct Handle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_batch_ext * batch = nullptr;
    int n_ctx = 0;
    int n_batch = 0;
};

bool abort_cb(void *) { return g_abort.load(); }

std::string bytes_to_string(JNIEnv * env, jbyteArray arr) {
    if (!arr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string s(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

jbyteArray string_to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
    if (arr && !s.empty()) env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int n = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, add_special, true);
    if (n <= 0) return {};
    std::vector<llama_token> out(static_cast<size_t>(n));
    if (llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), out.data(), n, add_special, true) < 0) return {};
    return out;
}

// Evaluate tokens [from, from + count) at positions starting at pos_0, in n_batch-sized pieces.
// Logits are requested only for the very last token. Returns llama_process' result (0 = ok).
int eval(Handle * h, const llama_token * tokens, int count, int pos_0) {
    int done = 0;
    while (done < count) {
        if (g_abort.load()) return 2;
        const int n = std::min(h->n_batch, count - done);
        llama_batch_ext_clear(h->batch);
        for (int i = 0; i < n; ++i) {
            const int32_t idx = llama_batch_ext_add_token(h->batch, 0, tokens[done + i]);
            if (idx < 0) return -100 + idx;
            const llama_pos pos = pos_0 + done + i;
            llama_batch_ext_set_pos(h->batch, idx, &pos);
        }
        if (done + n == count) llama_batch_ext_set_output_logits(h->batch, n - 1, true);
        const int ret = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
        if (ret != 0) return ret;
        done += n;
    }
    return 0;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_miniichat_llm_LlamaLib_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint n_ctx, jint n_threads, jboolean npu) {
    if (!g_backend_ready.exchange(true)) {
        llama_log_set([](ggml_log_level level, const char * text, void *) {
#ifdef LLAMA_JNI_NPU
            // full log for the NPU test report; flushed per line so that it survives a crash
            static FILE * file = getenv("LLAMA_JNI_LOG") ? fopen(getenv("LLAMA_JNI_LOG"), "a") : nullptr;
            if (file && level != GGML_LOG_LEVEL_DEBUG) { fputs(text, file); fflush(file); }
#endif
            if (level >= GGML_LOG_LEVEL_ERROR) LOGE("%s", text);
        }, nullptr);
#if defined(LLAMA_JNI_NPU) && defined(__ANDROID__)
        // otherwise the reason of an engine crash would be lost
        ggml_set_abort_callback([](const char * text) {
            LOGE("%s", text);
            if (FILE * f = getenv("LLAMA_JNI_LOG") ? fopen(getenv("LLAMA_JNI_LOG"), "a") : nullptr) { fprintf(f, "[abort] %s\n", text); fclose(f); }
        });
#endif
        llama_backend_init();
    }
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    llama_model_params mp = llama_model_default_params();
#ifdef LLAMA_JNI_NPU
    static ggml_backend_dev_t no_devices[] = { nullptr };
    mp.n_gpu_layers = npu ? 999 : 0;    // the NPU counts as a "GPU" for llama.cpp
    if (!npu) mp.devices = no_devices;
#else
    (void) npu;
    mp.n_gpu_layers = 0;            // CPU only (Android GPU backends are not reliable, see whisper GPU notes)
#endif
    llama_model * model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(jpath, path);
    if (!model) return 0;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(n_ctx > 0 ? n_ctx : 4096);
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = n_threads > 0 ? n_threads : 4;
    cp.n_threads_batch = cp.n_threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = nullptr;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) { llama_model_free(model); return 0; }

    auto * h = new Handle();
    h->model = model;
    h->ctx = ctx;
    h->vocab = llama_model_get_vocab(model);
    h->n_ctx = static_cast<int>(llama_n_ctx(ctx));
    h->n_batch = 512;
    h->batch = llama_batch_ext_init(ctx);
    if (!h->batch) { llama_free(ctx); llama_model_free(model); delete h; return 0; }
    return reinterpret_cast<jlong>(h);
}

#if defined(LLAMA_JNI_NPU) && defined(__ANDROID__)
/** Generation of the Hexagon NPU as reported by Qualcomm's driver (FastRPC capability query); 0 = no NPU or no access. */
JNIEXPORT jint JNICALL
Java_com_miniichat_llm_LlamaLib_nativeNpuGeneration(JNIEnv *, jobject) {
    void * lib = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_LOCAL);    // stays loaded: the engine uses it, too
    if (!lib) return 0;
    auto control = reinterpret_cast<int (*)(uint32_t, void *, uint32_t)>(dlsym(lib, "remote_handle_control"));
    if (!control) return 0;
    struct { uint32_t domain, attribute, value; } q = { CDSP_DOMAIN_ID, ARCH_VER, 0 };
    if (control(DSPRPC_GET_DSP_INFO, &q, sizeof(q)) != 0) return 0;
    const uint32_t v = q.value & 0xff;                              // 0x73 = generation 73
    return static_cast<jint>((v >> 4) * 10 + (v & 0xf));
}
#endif

JNIEXPORT void JNICALL
Java_com_miniichat_llm_LlamaLib_nativeFree(JNIEnv *, jobject, jlong ptr) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return;
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

JNIEXPORT jint JNICALL
Java_com_miniichat_llm_LlamaLib_nativeContextSize(JNIEnv *, jobject, jlong ptr) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    return h ? h->n_ctx : 0;
}

/** Format messages with the model's own chat template; null if the model has none / it fails. */
JNIEXPORT jbyteArray JNICALL
Java_com_miniichat_llm_LlamaLib_nativeApplyTemplate(JNIEnv * env, jobject, jlong ptr, jobjectArray roles, jobjectArray contents) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return nullptr;
    const char * tmpl = llama_model_chat_template(h->model, nullptr);
    if (!tmpl) return nullptr;
    const jsize n = env->GetArrayLength(roles);
    std::vector<std::string> r(n), c(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (jsize i = 0; i < n; ++i) {
        r[i] = bytes_to_string(env, static_cast<jbyteArray>(env->GetObjectArrayElement(roles, i)));
        c[i] = bytes_to_string(env, static_cast<jbyteArray>(env->GetObjectArrayElement(contents, i)));
        total += r[i].size() + c[i].size();
    }
    for (jsize i = 0; i < n; ++i) msgs[i] = { r[i].c_str(), c[i].c_str() };
    std::vector<char> buf(total * 2 + 1024);
    int len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
    if (len > static_cast<int>(buf.size())) {
        buf.resize(static_cast<size_t>(len) + 1);
        len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
    }
    if (len < 0) return nullptr;
    return string_to_bytes(env, std::string(buf.data(), static_cast<size_t>(len)));
}

JNIEXPORT jint JNICALL
Java_com_miniichat_llm_LlamaLib_nativeCountTokens(JNIEnv * env, jobject, jlong ptr, jbyteArray text) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return -1;
    return static_cast<jint>(tokenize(h->vocab, bytes_to_string(env, text), true).size());
}

JNIEXPORT void JNICALL
Java_com_miniichat_llm_LlamaLib_nativeAbort(JNIEnv *, jobject) { g_abort.store(true); }

/** Called once at the start of a request. Not done in nativeGenerate: an abort just before it must count. */
JNIEXPORT void JNICALL
Java_com_miniichat_llm_LlamaLib_nativeResetAbort(JNIEnv *, jobject) { g_abort.store(false); }

/**
 * Generate a reply for an already formatted prompt. Calls listener.onToken(byte[]) for every
 * piece; generation stops when it returns false, at end-of-generation, after max_tokens or on
 * abort. Returns 0 = done, 1 = context full, 2 = aborted, < 0 = error.
 */
JNIEXPORT jint JNICALL
Java_com_miniichat_llm_LlamaLib_nativeGenerate(JNIEnv * env, jobject, jlong ptr, jbyteArray jprompt,
                                               jint max_tokens, jfloat temperature, jfloat top_p, jint seed,
                                               jobject listener) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return -1;
    if (g_abort.load()) return 2;

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_token = env->GetMethodID(cls, "onToken", "([B)Z");
    if (!on_token) return -2;

    llama_memory_clear(llama_get_memory(h->ctx), true);

    const std::string prompt = bytes_to_string(env, jprompt);
    std::vector<llama_token> tokens = tokenize(h->vocab, prompt, true);
    if (tokens.empty()) return -3;
    if (static_cast<int>(tokens.size()) + 8 >= h->n_ctx) return 1;

    int ret = eval(h, tokens.data(), static_cast<int>(tokens.size()), 0);
    if (ret == 2 || g_abort.load()) return 2;
    if (ret != 0) { LOGE("prompt eval failed: %d", ret); return -4; }

    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    // No repetition penalty: Markdown documents repeat "|", "#", "-" and headings on purpose, and
    // penalising them garbles tables and structure in small models. Low temperature + min_p keep
    // the output focused instead.
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p > 0.0f ? top_p : 0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.1f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(static_cast<uint32_t>(seed)));
    }

    int pos = static_cast<int>(tokens.size());
    int status = 0;
    for (int i = 0; i < max_tokens; ++i) {
        if (g_abort.load()) { status = 2; break; }
        llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(h->vocab, tok)) break;
        char buf[256];
        int n = llama_token_to_piece(h->vocab, tok, buf, sizeof(buf), 0, false);
        if (n < 0) { status = -5; break; }
        if (n > 0) {
            jbyteArray piece = env->NewByteArray(n);
            env->SetByteArrayRegion(piece, 0, n, reinterpret_cast<const jbyte *>(buf));
            const jboolean go_on = env->CallBooleanMethod(listener, on_token, piece);
            env->DeleteLocalRef(piece);
            if (env->ExceptionCheck() || !go_on) { status = 2; break; }
        }
        if (pos + 1 >= h->n_ctx) { status = 1; break; }
        ret = eval(h, &tok, 1, pos);
        if (ret == 2) { status = 2; break; }
        if (ret != 0) { status = -6; break; }
        ++pos;
    }
    llama_sampler_free(smpl);
    return status;
}

JNIEXPORT jstring JNICALL
Java_com_miniichat_llm_LlamaLib_nativeSystemInfo(JNIEnv * env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

} // extern "C"
