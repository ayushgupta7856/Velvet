#include "engine_core.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>
#ifdef __linux__
#include <sched.h>
#endif

#include "ggml-backend.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "VelvetLlama", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace velvet {

namespace {
constexpr int kBatchSize = 512;
constexpr const char *kNoThink = "<think>\n\n</think>\n\n";
bool g_backend_ready = false;

size_t valid_utf8_prefix(const std::string &s) {
    size_t i = 0, last_ok = 0;
    while (i < s.size()) {
        unsigned char c = s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
        if (i + len > s.size()) break;
        i += len;
        last_ok = i;
    }
    return last_ok;
}

double ms_since(std::chrono::steady_clock::time_point t) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count();
}
}  // namespace

void init_backend(const std::string &lib_dir) {
    if (g_backend_ready) return;
    llama_log_set([](enum ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_WARN) LOGI("%s", text);
    }, nullptr);
    if (!lib_dir.empty()) ggml_backend_load_all_from_path(lib_dir.c_str());
    else ggml_backend_load_all();
    llama_backend_init();
    g_backend_ready = true;
}

const char *system_info() { return llama_print_system_info(); }

Engine::~Engine() { unload(); }

bool Engine::load(const std::string &path, int n_ctx, int n_threads, bool embedding, int n_threads_batch) {
    unload();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    model_ = llama_model_load_from_file(path.c_str(), mp);
    if (!model_) return false;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = kBatchSize;
    cp.n_ubatch = kBatchSize;
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads_batch > 0 ? n_threads_batch : n_threads;
    cp.embeddings = embedding;
    ctx_ = llama_init_from_model(model_, cp);
    if (!ctx_) { llama_model_free(model_); model_ = nullptr; return false; }
    vocab_ = llama_model_get_vocab(model_);
    want_threads_ = n_threads;
    want_threads_batch_ = (int) cp.n_threads_batch;
    batch_ = llama_batch_ext_init(ctx_);
    embedding_ = embedding;
    const char *tmpl = llama_model_chat_template(model_, nullptr);
    think_template_ = tmpl && std::strstr(tmpl, "<think>") != nullptr;
    LOGI("model loaded: ctx=%d threads=%d/%d think=%d", n_ctx, n_threads, (int) cp.n_threads_batch, (int) think_template_);
    return true;
}

void Engine::unload() {
    if (batch_) llama_batch_ext_free(batch_);
    if (ctx_) llama_free(ctx_);
    if (model_) llama_model_free(model_);
    batch_ = nullptr; ctx_ = nullptr; model_ = nullptr; vocab_ = nullptr;
    cached_.clear();
    drop_checkpoint();
}

int Engine::context_size() const { return ctx_ ? (int) llama_n_ctx(ctx_) : 0; }

std::vector<llama_token> Engine::tokenize(const std::string &text, bool add_special) const {
    int n = -llama_tokenize(vocab_, text.c_str(), (int32_t) text.size(), nullptr, 0, add_special, true);
    if (n <= 0) return {};
    std::vector<llama_token> toks(n);
    int got = llama_tokenize(vocab_, text.c_str(), (int32_t) text.size(), toks.data(), n, add_special, true);
    if (got < 0) return {};
    toks.resize(got);
    return toks;
}

int Engine::token_count(const std::string &text) const { return vocab_ ? (int) tokenize(text, false).size() : 0; }

std::string Engine::piece(llama_token t) const {
    char buf[256];
    int n = llama_token_to_piece(vocab_, t, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(vocab_, t, &big[0], -n, 0, false);
        return n > 0 ? big.substr(0, n) : std::string();
    }
    return std::string(buf, n);
}

std::string Engine::assistant_prefix() const { return think_template_ ? kNoThink : ""; }

std::string Engine::apply_template(const std::vector<std::pair<std::string, std::string>> &msgs, bool add_assistant) const {
    if (!model_) return {};
    std::vector<llama_chat_message> chat;
    size_t total = 0;
    for (auto &m : msgs) { chat.push_back({m.first.c_str(), m.second.c_str()}); total += m.first.size() + m.second.size(); }
    std::vector<char> buf(total * 2 + 1024);
    auto run = [&](const char *tmpl) {
        int len = llama_chat_apply_template(tmpl, chat.data(), chat.size(), add_assistant, buf.data(), (int32_t) buf.size());
        if (len > (int) buf.size()) {
            buf.resize(len + 1);
            len = llama_chat_apply_template(tmpl, chat.data(), chat.size(), add_assistant, buf.data(), (int32_t) buf.size());
        }
        return len;
    };
    const char *tmpl = llama_model_chat_template(model_, nullptr);
    int len = tmpl ? run(tmpl) : -1;
    if (len < 0) len = run("chatml");
    if (len < 0) return {};
    std::string out(buf.data(), len);
    if (add_assistant) out += assistant_prefix();
    return out;
}

int Engine::decode_range(const std::vector<llama_token> &tokens, size_t from, size_t to, bool want_last_logits) {
    for (size_t start = from; start < to; start += kBatchSize) {
        size_t end = std::min(to, start + kBatchSize);
        llama_batch_ext_clear(batch_);
        for (size_t i = start; i < end; ++i) {
            int idx = llama_batch_ext_add_token(batch_, 0, tokens[i]);
            if (idx < 0) return -100 + idx;
            llama_pos pos = (llama_pos) i;
            llama_batch_ext_set_pos(batch_, idx, &pos);
            if (want_last_logits && i == to - 1) llama_batch_ext_set_output_logits(batch_, idx, true);
        }
        int rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_);
        if (rc != 0) return rc;
        if (stop_.load()) return 2;
    }
    return 0;
}

void Engine::clear_cache() {
    if (!ctx_) return;
    llama_memory_clear(llama_get_memory(ctx_), true);
    cached_.clear();
    drop_checkpoint();
}

void Engine::snapshot(const std::vector<llama_token> &tokens, size_t n) {
    const size_t size = llama_state_seq_get_size(ctx_, 0);
    if (size == 0) return;
    ckpt_data_.resize(size);
    if (llama_state_seq_get_data(ctx_, ckpt_data_.data(), size, 0) == 0) { drop_checkpoint(); return; }
    ckpt_tokens_.assign(tokens.begin(), tokens.begin() + (long) n);
}

bool Engine::save_checkpoint(const std::string &path) const {
    if (ckpt_tokens_.empty() || ckpt_data_.empty()) return false;
    FILE *f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    const uint32_t magic = 0x56434b31;  // "VCK1"
    const uint64_t nt = ckpt_tokens_.size(), nd = ckpt_data_.size();
    bool ok = std::fwrite(&magic, 4, 1, f) == 1 && std::fwrite(&nt, 8, 1, f) == 1 &&
              std::fwrite(ckpt_tokens_.data(), sizeof(llama_token), nt, f) == nt &&
              std::fwrite(&nd, 8, 1, f) == 1 && std::fwrite(ckpt_data_.data(), 1, nd, f) == nd;
    std::fclose(f);
    if (!ok) std::remove(path.c_str());
    return ok;
}

bool Engine::load_checkpoint(const std::string &path) {
    drop_checkpoint();
    FILE *f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    uint32_t magic = 0; uint64_t nt = 0, nd = 0;
    bool ok = std::fread(&magic, 4, 1, f) == 1 && magic == 0x56434b31 && std::fread(&nt, 8, 1, f) == 1 && nt < (1u << 20);
    if (ok) { ckpt_tokens_.resize(nt); ok = std::fread(ckpt_tokens_.data(), sizeof(llama_token), nt, f) == nt; }
    if (ok) ok = std::fread(&nd, 8, 1, f) == 1 && nd < (4ull << 30);
    if (ok) { ckpt_data_.resize(nd); ok = std::fread(ckpt_data_.data(), 1, nd, f) == nd; }
    std::fclose(f);
    if (!ok) drop_checkpoint();
    return ok;
}

// Android moves apps between CPU sets (e.g. fewer/slower cores in the background). More threads
// than usable cores makes llama.cpp's spinning threads wait on each other: measured ~100x slower.
// So before each request the thread counts are capped to the cores this process may use now.
void Engine::fit_threads() {
    int avail = 0;
#ifdef __linux__
    cpu_set_t set;
    CPU_ZERO(&set);
    if (sched_getaffinity(0, sizeof(set), &set) == 0) avail = CPU_COUNT(&set);
#endif
    if (avail <= 0) return;
    int t = std::max(1, std::min(want_threads_, avail));
    int tb = std::max(1, std::min(want_threads_batch_, avail));
    if (t != llama_n_threads(ctx_) || tb != llama_n_threads_batch(ctx_)) {
        llama_set_n_threads(ctx_, t, tb);
        LOGI("threads now %d/%d (usable cores %d)", t, tb, avail);
    }
}

int Engine::generate(const std::string &stable, const std::string &tail, const SamplingParams &sp,
                     const std::function<bool(const std::string &)> &on_text) {
    if (!ctx_ || embedding_) return -1;
    fit_threads();
    stop_.store(false);
    stats_ = Stats();
    std::vector<llama_token> tokens;
    size_t n_stable = 0;
    if (stable.empty()) {
        tokens = tokenize(tail, true);
    } else {
        tokens = tokenize(stable, true);
        n_stable = tokens.size();
        std::vector<llama_token> t2 = tokenize(tail, false);
        tokens.insert(tokens.end(), t2.begin(), t2.end());
    }
    if (tokens.empty()) return -2;
    const int n_ctx = (int) llama_n_ctx(ctx_);
    if ((int) tokens.size() + sp.max_tokens > n_ctx) return -3;

    // ---- cache reuse: keep the longest common prefix ----
    size_t n_common = 0;
    while (n_common < cached_.size() && n_common < tokens.size() && cached_[n_common] == tokens[n_common]) ++n_common;
    if (n_common == tokens.size()) --n_common;  // re-evaluate the last token to get logits
    llama_memory_t mem = llama_get_memory(ctx_);
    if (n_common < cached_.size()) {
        // Transformers can drop the tail; recurrent/hybrid models (e.g. Qwen3.5) cannot.
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) n_common, -1)) {
            llama_memory_clear(mem, true);
            n_common = 0;
        }
    }
    // ---- a checkpoint that covers more of this prompt beats re-reading ----
    const size_t nk = ckpt_tokens_.size();
    if (nk > n_common && nk < tokens.size() && std::equal(ckpt_tokens_.begin(), ckpt_tokens_.end(), tokens.begin())) {
        llama_memory_clear(mem, true);
        if (llama_state_seq_set_data(ctx_, ckpt_data_.data(), ckpt_data_.size(), 0) > 0) {
            n_common = nk;
            stats_.from_checkpoint = true;
        } else {
            llama_memory_clear(mem, true);
            drop_checkpoint();
            n_common = 0;
        }
    }
    cached_.assign(tokens.begin(), tokens.begin() + (long) n_common);
    stats_.reused_tokens = (int) n_common;
    stats_.prompt_tokens = (int) tokens.size();

    auto t0 = std::chrono::steady_clock::now();
    int rc = 0;
    if (n_stable > n_common) {
        rc = decode_range(tokens, n_common, n_stable, false);
        if (rc == 0) { n_common = n_stable; snapshot(tokens, n_stable); }
    } else if (n_stable > 0 && n_stable == n_common &&
               !(nk == n_stable && std::equal(ckpt_tokens_.begin(), ckpt_tokens_.end(), tokens.begin()))) {
        snapshot(tokens, n_stable);
    }
    if (rc == 0) rc = decode_range(tokens, n_common, tokens.size(), true);
    if (rc != 0) {
        llama_memory_clear(mem, true);
        cached_.clear();
        return rc == 2 ? 0 : -4;
    }
    cached_ = tokens;
    stats_.prompt_ms = ms_since(t0);

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab_), sp.repeat_last_n, sp.repeat_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(sp.top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_min_p(sp.min_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(sp.temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist((uint32_t) std::random_device{}()));
    size_t prime_from = tokens.size() > (size_t) sp.repeat_last_n ? tokens.size() - sp.repeat_last_n : 0;
    for (size_t i = prime_from; i < tokens.size(); ++i) llama_sampler_accept(smpl, tokens[i]);

    std::string pending;
    auto g0 = std::chrono::steady_clock::now();
    while (stats_.generated < sp.max_tokens && !stop_.load()) {
        llama_token tok = llama_sampler_sample(smpl, ctx_, -1);
        if (stats_.generated == 0) stats_.first_token_ms = ms_since(t0);
        if (llama_vocab_is_eog(vocab_, tok)) break;
        ++stats_.generated;
        pending += piece(tok);
        size_t ok = valid_utf8_prefix(pending);
        if (ok > 0) {
            if (!on_text(pending.substr(0, ok))) stop_.store(true);
            pending.erase(0, ok);
        }
        if ((int) cached_.size() + 1 >= n_ctx) break;
        llama_batch_ext_clear(batch_);
        int idx = llama_batch_ext_add_token(batch_, 0, tok);
        llama_pos pos = (llama_pos) cached_.size();
        llama_batch_ext_set_pos(batch_, idx, &pos);
        llama_batch_ext_set_output_logits(batch_, idx, true);
        if (llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_) != 0) {
            llama_sampler_free(smpl);
            llama_memory_clear(mem, true);
            cached_.clear();
            return -4;
        }
        cached_.push_back(tok);
    }
    double gen_s = ms_since(g0) / 1000.0;
    stats_.gen_tps = gen_s > 0 ? stats_.generated / gen_s : 0;
    llama_sampler_free(smpl);
    return stats_.generated;
}

std::vector<float> Engine::embed(const std::string &text) {
    std::vector<float> v;
    if (!ctx_ || !embedding_) return v;
    std::vector<llama_token> tokens = tokenize(text, true);
    if (tokens.empty()) return v;
    if ((int) tokens.size() > kBatchSize) tokens.resize(kBatchSize);
    llama_memory_t mem = llama_get_memory(ctx_);
    if (mem) llama_memory_clear(mem, true);
    llama_batch_ext_clear(batch_);
    for (size_t i = 0; i < tokens.size(); ++i) {
        int idx = llama_batch_ext_add_token(batch_, 0, tokens[i]);
        llama_pos pos = (llama_pos) i;
        llama_batch_ext_set_pos(batch_, idx, &pos);
        llama_batch_ext_set_output_embd(batch_, idx, true);
    }
    if (llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_) < 0) return v;
    const int n_embd = llama_model_n_embd(model_);
    v.assign(n_embd, 0.0f);
    const float *seq = llama_get_embeddings_seq(ctx_, 0);
    if (seq) {
        std::copy(seq, seq + n_embd, v.begin());
    } else {
        int count = 0;
        for (size_t i = 0; i < tokens.size(); ++i) {
            const float *t = llama_get_embeddings_ith(ctx_, (int32_t) i);
            if (!t) continue;
            for (int j = 0; j < n_embd; ++j) v[j] += t[j];
            ++count;
        }
        if (count == 0) return {};
        for (auto &x : v) x /= (float) count;
    }
    double norm = 0;
    for (float x : v) norm += (double) x * x;
    norm = std::sqrt(norm);
    if (norm > 0) for (auto &x : v) x = (float) (x / norm);
    return v;
}

}  // namespace velvet
