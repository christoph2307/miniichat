// Text → vector with a small GGUF embedding model (BERT family) for the search index.
#pragma once
#include <algorithm>
#include <cmath>
#include <string>
#include <vector>
#include "llama.h"

struct EmbedEngine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_batch_ext * batch = nullptr;
    int n_ctx = 0;
    int n_embd = 0;

    ~EmbedEngine() {
        if (batch) llama_batch_ext_free(batch);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }

    bool load(const char * path, int n_threads) {
        llama_model_params mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        model = llama_model_load_from_file(path, mp);
        if (!model) return false;
        vocab = llama_model_get_vocab(model);
        n_embd = llama_model_n_embd(model);
        n_ctx = std::min(512, llama_model_n_ctx_train(model));
        llama_context_params cp = llama_context_default_params();
        // the whole text must fit into one micro batch: every token looks at every other one
        cp.n_ctx = cp.n_batch = cp.n_ubatch = static_cast<uint32_t>(n_ctx);
        cp.n_threads = cp.n_threads_batch = n_threads > 0 ? n_threads : 4;
        cp.embeddings = true;
        cp.pooling_type = LLAMA_POOLING_TYPE_UNSPECIFIED;    // as the model says
        ctx = llama_init_from_model(model, cp);
        if (!ctx) return false;
        batch = llama_batch_ext_init(ctx);
        return batch != nullptr;
    }

    // Unit length, so that the dot product is the cosine similarity. Empty on failure.
    // Text beyond the 512 tokens of the model is cut off.
    std::vector<float> embed(const std::string & text) {
        const int len = static_cast<int>(text.size());
        int n = -llama_tokenize(vocab, text.c_str(), len, nullptr, 0, true, false);
        if (n <= 0) return {};
        std::vector<llama_token> tokens(static_cast<size_t>(n));
        if (llama_tokenize(vocab, text.c_str(), len, tokens.data(), n, true, false) < 0) return {};
        if (n > n_ctx) {
            const llama_token last = tokens.back();    // end marker
            tokens.resize(static_cast<size_t>(n_ctx));
            tokens.back() = last;
            n = n_ctx;
        }
        llama_batch_ext_clear(batch);
        for (int i = 0; i < n; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
            if (idx < 0) return {};
            const llama_pos pos = i;
            llama_batch_ext_set_pos(batch, idx, &pos);
            llama_batch_ext_set_output_embd(batch, idx, true);
        }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_ENCODE, batch) != 0) return {};
        const float * e = llama_get_embeddings_seq(ctx, 0);
        if (!e) return {};
        std::vector<float> out(e, e + n_embd);
        double sum = 0;
        for (float v : out) sum += static_cast<double>(v) * v;
        if (!(sum > 0) || !std::isfinite(sum)) return {};
        const float norm = static_cast<float>(1.0 / std::sqrt(sum));
        for (float & v : out) v *= norm;
        return out;
    }
};
