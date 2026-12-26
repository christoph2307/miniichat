// The part of the JNI bridge that needs no Java: model + decoding state + voice detection.
// Kept separate so it can be compiled and tested on a PC.
#pragma once

#include <algorithm>
#include <cmath>
#include <string>
#include <vector>
#include "whisper.h"

/** Encoder frames of a full 30-second window. */
constexpr int kFullAudioCtx = 1500;

/**
 * Encoder window for a short clip: 50 frames per second of audio + ~2.5 s margin, rounded up to 64.
 * Only used when it saves a lot (<= 1024 of 1500 frames, i.e. up to ~18 s); 0 = full window.
 */
inline int audioCtxFor(size_t samples) {
    const double seconds = samples / (double) WHISPER_SAMPLE_RATE;
    if (seconds > 30.0) return 0;
    const int ctx = (int) std::ceil((seconds * 50 + 128) / 64.0) * 64;
    return ctx <= 1024 ? ctx : 0;
}

struct WhisperEngine {
    whisper_context *ctx = nullptr;
    whisper_state *state = nullptr;
    int stateAudioCtx = kFullAudioCtx;   // encoder window of the previous run on this state
    whisper_vad_context *vad = nullptr;
    std::string vadPath;
    bool benchWarm = false;
    int langId = -1;                     // language of the last run, -1 = no speech

    static WhisperEngine *load(const char *path, whisper_context_params params) {
        whisper_context *c = whisper_init_from_file_with_params_no_state(path, params);
        if (!c) return nullptr;
        auto *e = new WhisperEngine();
        e->ctx = c;
        if (!e->freshState()) { delete e; return nullptr; }
        return e;
    }

    ~WhisperEngine() {
        if (vad) whisper_vad_free(vad);
        if (state) whisper_free_state(state);
        if (ctx) whisper_free(ctx);
    }

    bool freshState() {
        if (state) whisper_free_state(state);
        state = whisper_init_state(ctx);
        stateAudioCtx = kFullAudioCtx;
        benchWarm = false;
        return state != nullptr;
    }

    /**
     * Keep only the speech of [in] (same gluing as whisper.cpp's own VAD step: 0.1 s overlap and
     * 0.1 s silence between segments). false = VAD not usable; true with empty [out] = no speech.
     */
    bool keepSpeech(const char *path, const float *in, int n, std::vector<float> &out) {
        if (!vad || vadPath != path) {
            if (vad) whisper_vad_free(vad);
            vad = whisper_vad_init_from_file_with_params(path, whisper_vad_default_context_params());
            vadPath = vad ? path : "";
            if (!vad) return false;
        }
        const whisper_vad_params vp = whisper_vad_default_params();
        whisper_vad_segments *segs = whisper_vad_segments_from_samples(vad, vp, in, n);
        if (!segs) return false;
        const int count = whisper_vad_segments_n_segments(segs);
        const int overlap = (int) (vp.samples_overlap * WHISPER_SAMPLE_RATE);
        const int silence = WHISPER_SAMPLE_RATE / 10;
        out.clear();
        for (int i = 0; i < count; ++i) {
            // segment times are in 1/100 s
            const int from = std::clamp((int) (whisper_vad_segments_get_segment_t0(segs, i) * WHISPER_SAMPLE_RATE / 100), 0, n);
            int to = (int) (whisper_vad_segments_get_segment_t1(segs, i) * WHISPER_SAMPLE_RATE / 100);
            if (i < count - 1) to += overlap;
            to = std::clamp(to, 0, n);
            if (to <= from) continue;
            if (!out.empty()) out.insert(out.end(), silence, 0.0f);
            out.insert(out.end(), in + from, in + to);
        }
        whisper_vad_free_segments(segs);
        return true;
    }

    /**
     * Transcribe [n] samples into [text]; 0 = ok. The encoder window is chosen from what is left
     * after voice detection, so a long recording with little speech is fast as well.
     * [vadModel] may be null; if it can't be used the whole audio is transcribed.
     */
    int run(whisper_full_params params, const float *samples, int n, const char *vadModel, bool fastShort, std::string &text) {
        text.clear();
        langId = -1;
        std::vector<float> speech;
        if (vadModel && *vadModel && keepSpeech(vadModel, samples, n, speech)) {
            if (speech.empty()) return 0;
            samples = speech.data();
            n = (int) speech.size();
        }
        params.vad = false;
        params.audio_ctx = fastShort ? audioCtxFor((size_t) n) : 0;
        const int window = params.audio_ctx > 0 ? params.audio_ctx : kFullAudioCtx;
        // whisper.cpp v1.9.5 reuses the encoder state of the previous run: going from a larger to a
        // smaller window produces garbage (full -> 448 gave ","). A new state costs ~10 ms.
        if ((!state || window < stateAudioCtx) && !freshState()) return -100;
        stateAudioCtx = window;
        const int rc = whisper_full_with_state(ctx, state, params, samples, n);
        if (rc != 0) {
            // failed or aborted half-way: don't carry anything over to the next run
            whisper_free_state(state);
            state = nullptr;
            return rc;
        }
        const int segs = whisper_full_n_segments_from_state(state);
        for (int i = 0; i < segs; ++i) {
            if (const char *t = whisper_full_get_segment_text_from_state(state, i)) text += t;
        }
        langId = whisper_full_lang_id_from_state(state);
        return 0;
    }

    /** ms to encode one 30-s window, -1 on error. The first call after loading includes a warm-up run. */
    double bench(int threads) {
        if ((!state || stateAudioCtx != kFullAudioCtx) && !freshState()) return -1;
        if (whisper_set_mel_with_state(ctx, state, nullptr, 0, whisper_model_n_mels(ctx)) != 0) return -1;
        if (!benchWarm) {
            if (whisper_encode_with_state(ctx, state, 0, threads) != 0) return -1;
            benchWarm = true;
        }
        const int64_t t0 = ggml_time_us();
        if (whisper_encode_with_state(ctx, state, 0, threads) != 0) return -1;
        return (ggml_time_us() - t0) / 1000.0;
    }
};
