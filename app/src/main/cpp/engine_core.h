// Velvet chat engine core (llama.cpp). Shared by the Android JNI bridge (velvet_llama.cpp)
// and the desktop/CI benchmark (tools/bench/bench.cpp), so speed tests run the exact app code.
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <utility>
#include <vector>

#include "llama.h"

namespace velvet {

struct SamplingParams {
    float temperature = 0.85f;
    float top_p = 0.92f;
    float min_p = 0.05f;
    float repeat_penalty = 1.1f;
    int repeat_last_n = 256;
    int max_tokens = 220;
};

struct Stats {
    double prompt_ms = 0;      // time to process the (new part of the) prompt
    double first_token_ms = 0; // prompt processing + first sampled token
    double gen_tps = 0;        // generated tokens per second
    int prompt_tokens = 0;
    int reused_tokens = 0;     // prompt tokens served from the KV/recurrent cache or a checkpoint
    bool from_checkpoint = false;
    int generated = 0;
};

class Engine {
public:
    ~Engine();
    // n_threads: writing (fast cores); n_threads_batch: reading prompts (can use every core). 0 = same.
    bool load(const std::string &path, int n_ctx, int n_threads, bool embedding, int n_threads_batch = 0);
    void unload();

    int context_size() const;
    int token_count(const std::string &text) const;

    // Formats messages with the model's chat template (ChatML fallback). When the template uses
    // <think> (Qwen3-family) the assistant turn is pre-filled with an empty think block so the
    // model answers directly instead of reasoning silently first.
    std::string apply_template(const std::vector<std::pair<std::string, std::string>> &msgs, bool add_assistant) const;
    // The text that apply_template() pre-fills for the assistant ("" if none). Stored with each
    // reply so the next prompt starts with exactly the same tokens (cache reuse).
    std::string assistant_prefix() const;

    // Streams UTF-8 chunks to on_text (return false to stop). Returns tokens generated or <0 on error:
    // -1 not loaded, -2 empty prompt, -3 prompt too long, -4 decode failure.
    // The prompt is [stable][tail]. `stable` is the part the NEXT prompt will start with too
    // (system prompt + older history); after reading it the engine keeps a checkpoint of the
    // model state, so the next turn only reads what came after it even if the tail changed or
    // the model (hybrid/recurrent, e.g. Qwen3.5) cannot drop tokens from its cache.
    // Pass stable = "" for one-off prompts: they never replace the chat checkpoint.
    int generate(const std::string &stable, const std::string &tail, const SamplingParams &sp,
                 const std::function<bool(const std::string &)> &on_text);
    int generate(const std::string &prompt, const SamplingParams &sp, const std::function<bool(const std::string &)> &on_text) {
        return generate(std::string(), prompt, sp, on_text);
    }

    // Checkpoint persistence (one file per chat), so switching chats or restarting the app
    // does not mean re-reading a whole conversation.
    bool save_checkpoint(const std::string &path) const;
    bool load_checkpoint(const std::string &path);
    void drop_checkpoint() { ckpt_tokens_.clear(); ckpt_data_.clear(); }

    std::vector<float> embed(const std::string &text);
    void stop() { stop_.store(true); }
    void clear_cache();
    const Stats &stats() const { return stats_; }
    bool is_embedding() const { return embedding_; }

private:
    std::vector<llama_token> tokenize(const std::string &text, bool add_special) const;
    std::string piece(llama_token t) const;
    int decode_range(const std::vector<llama_token> &tokens, size_t from, size_t to, bool want_last_logits);
    void snapshot(const std::vector<llama_token> &tokens, size_t n);
    void fit_threads();
    int want_threads_ = 4, want_threads_batch_ = 4;

    llama_model *model_ = nullptr;
    llama_context *ctx_ = nullptr;
    const llama_vocab *vocab_ = nullptr;
    llama_batch_ext *batch_ = nullptr;
    bool embedding_ = false;
    bool think_template_ = false;
    std::vector<llama_token> cached_;
    std::vector<llama_token> ckpt_tokens_;
    std::vector<uint8_t> ckpt_data_;
    std::atomic<bool> stop_{false};
    Stats stats_;
};

void init_backend(const std::string &lib_dir);
const char *system_info();

}  // namespace velvet
