// JNI bridge between Kotlin (com.velvet.app.core.llm.LlamaNative) and llama.cpp.
//
// One NativeEngine per loaded model. All calls for one engine must come from a
// single thread (the Kotlin side uses a single-threaded dispatcher); only
// nativeStop() may be called from another thread.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <random>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "VelvetLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

constexpr int kBatchSize = 512;

struct NativeEngine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_batch_ext *batch = nullptr;
    bool embedding = false;
    std::vector<llama_token> cached;  // tokens currently held in the KV cache (seq 0)
    std::atomic<bool> stop{false};
    // stats of the last generation
    double prompt_ms = 0;
    double gen_tps = 0;
    int prompt_tokens = 0;
    int reused_tokens = 0;
};

bool g_backend_ready = false;

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Strings coming from Kotlin as UTF-8 bytes (avoids JNI "modified UTF-8" issues with emoji).
std::string jbytes(JNIEnv *env, jbyteArray arr) {
    if (!arr) return {};
    jsize n = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jbyteArray to_jbytes(JNIEnv *env, const std::string &s) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool add_special) {
    int n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, add_special, true);
    if (n <= 0) return {};
    std::vector<llama_token> toks(n);
    int got = llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), toks.data(), n, add_special, true);
    if (got < 0) return {};
    toks.resize(got);
    return toks;
}

std::string piece(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(vocab, t, &big[0], -n, 0, false);
        return n > 0 ? big.substr(0, n) : std::string();
    }
    return std::string(buf, n);
}

// Length of the longest prefix of s that ends on a complete UTF-8 sequence.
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

// Decode tokens[from..] into the KV cache at positions starting from `from`.
// Logits are requested for the final token only. Returns llama_process result.
int decode_range(NativeEngine *e, const std::vector<llama_token> &tokens, size_t from, bool want_last_logits) {
    for (size_t start = from; start < tokens.size(); start += kBatchSize) {
        size_t end = std::min(tokens.size(), start + kBatchSize);
        llama_batch_ext_clear(e->batch);
        for (size_t i = start; i < end; ++i) {
            int idx = llama_batch_ext_add_token(e->batch, 0, tokens[i]);
            if (idx < 0) return -100 + idx;
            llama_pos pos = (llama_pos) i;
            llama_batch_ext_set_pos(e->batch, idx, &pos);
            if (want_last_logits && i == tokens.size() - 1) {
                llama_batch_ext_set_output_logits(e->batch, idx, true);
            }
        }
        int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch);
        if (rc != 0) return rc;
        if (e->stop.load()) return 2;
    }
    return 0;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeInit(JNIEnv *env, jobject, jstring lib_dir) {
    if (g_backend_ready) return;
    std::string dir = jstr(env, lib_dir);
    llama_log_set([](enum ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_WARN) LOGI("%s", text);
    }, nullptr);
    if (!dir.empty()) {
        ggml_backend_load_all_from_path(dir.c_str());
    } else {
        ggml_backend_load_all();
    }
    llama_backend_init();
    g_backend_ready = true;
    LOGI("llama backend ready (%zu devices)", ggml_backend_dev_count());
}

JNIEXPORT jstring JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeSystemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeLoad(JNIEnv *env, jobject, jstring jpath, jint n_ctx,
                                                     jint n_threads, jboolean embedding) {
    std::string path = jstr(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        LOGE("failed to load model %s", path.c_str());
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = kBatchSize;
    cp.n_ubatch = kBatchSize;
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.embeddings = embedding;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        LOGE("failed to create context");
        llama_model_free(model);
        return 0;
    }
    auto *e = new NativeEngine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    e->batch = llama_batch_ext_init(ctx);
    e->embedding = embedding;
    LOGI("model loaded: ctx=%d threads=%d embedding=%d", n_ctx, n_threads, (int) embedding);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeContextSize(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    return e ? (jint) llama_n_ctx(e->ctx) : 0;
}

JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeTokenCount(JNIEnv *env, jobject, jlong handle, jbyteArray text) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e) return 0;
    return (jint) tokenize(e->vocab, jbytes(env, text), false).size();
}

// roles/contents are parallel arrays of UTF-8 byte arrays. Returns the formatted prompt as UTF-8 bytes.
JNIEXPORT jbyteArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeApplyTemplate(JNIEnv *env, jobject, jlong handle,
                                                              jobjectArray roles, jobjectArray contents,
                                                              jboolean add_assistant) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e) return nullptr;
    jsize n = env->GetArrayLength(roles);
    std::vector<std::string> r(n), c(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (jsize i = 0; i < n; ++i) {
        auto rb = (jbyteArray) env->GetObjectArrayElement(roles, i);
        auto cb = (jbyteArray) env->GetObjectArrayElement(contents, i);
        r[i] = jbytes(env, rb);
        c[i] = jbytes(env, cb);
        env->DeleteLocalRef(rb);
        env->DeleteLocalRef(cb);
        total += r[i].size() + c[i].size();
    }
    for (jsize i = 0; i < n; ++i) msgs[i] = {r[i].c_str(), c[i].c_str()};

    const char *tmpl = llama_model_chat_template(e->model, nullptr);
    std::vector<char> buf(total * 2 + 1024);
    int len = -1;
    if (tmpl) {
        len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), add_assistant, buf.data(), (int32_t) buf.size());
        if (len > (int) buf.size()) {
            buf.resize(len + 1);
            len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), add_assistant, buf.data(), (int32_t) buf.size());
        }
    }
    if (len < 0) {
        // Unknown or missing template: fall back to ChatML (used by Qwen and most roleplay fine-tunes).
        len = llama_chat_apply_template("chatml", msgs.data(), msgs.size(), add_assistant, buf.data(), (int32_t) buf.size());
        if (len > (int) buf.size()) {
            buf.resize(len + 1);
            len = llama_chat_apply_template("chatml", msgs.data(), msgs.size(), add_assistant, buf.data(), (int32_t) buf.size());
        }
    }
    if (len < 0) return nullptr;
    return to_jbytes(env, std::string(buf.data(), len));
}

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeStop(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (e) e->stop.store(true);
}

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeClearCache(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e) return;
    llama_memory_clear(llama_get_memory(e->ctx), true);
    e->cached.clear();
}

// Streams generated text to callback.onToken(byte[]) which returns false to stop.
// Returns number of generated tokens, or a negative error code:
//  -1 bad handle, -2 empty prompt, -3 prompt too long, -4 decode failure.
JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeGenerate(JNIEnv *env, jobject, jlong handle, jbyteArray jprompt,
                                                         jfloat temperature, jfloat top_p, jfloat min_p,
                                                         jfloat repeat_penalty, jint repeat_last_n,
                                                         jint max_tokens, jobject callback) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e || e->embedding) return -1;
    e->stop.store(false);

    jclass cb_cls = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cb_cls, "onToken", "([B)Z");

    std::string prompt = jbytes(env, jprompt);
    std::vector<llama_token> tokens = tokenize(e->vocab, prompt, true);
    if (tokens.empty()) return -2;
    const int n_ctx = (int) llama_n_ctx(e->ctx);
    if ((int) tokens.size() + max_tokens > n_ctx) return -3;

    // ---- KV cache reuse: keep the longest common prefix ----
    size_t n_common = 0;
    while (n_common < e->cached.size() && n_common < tokens.size() && e->cached[n_common] == tokens[n_common]) {
        ++n_common;
    }
    if (n_common == tokens.size()) --n_common;  // need to re-evaluate the last token to get logits
    llama_memory_t mem = llama_get_memory(e->ctx);
    if (n_common < e->cached.size()) {
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) n_common, -1)) {
            // Recurrent / hybrid models cannot drop a partial sequence: start over.
            llama_memory_clear(mem, true);
            n_common = 0;
        }
    }
    e->cached.assign(tokens.begin(), tokens.begin() + (long) n_common);
    e->reused_tokens = (int) n_common;
    e->prompt_tokens = (int) tokens.size();

    auto t0 = std::chrono::steady_clock::now();
    int rc = decode_range(e, tokens, n_common, true);
    if (rc != 0) {
        llama_memory_clear(mem, true);
        e->cached.clear();
        return rc == 2 ? 0 : -4;
    }
    e->cached = tokens;
    auto t1 = std::chrono::steady_clock::now();
    e->prompt_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();

    // ---- sampler chain ----
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(e->vocab), repeat_last_n,
                                                               repeat_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_min_p(min_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist((uint32_t) std::random_device{}()));
    // Prime the repetition penalty with recent context.
    size_t prime_from = tokens.size() > (size_t) repeat_last_n ? tokens.size() - repeat_last_n : 0;
    for (size_t i = prime_from; i < tokens.size(); ++i) llama_sampler_accept(smpl, tokens[i]);

    std::string pending;
    int generated = 0;
    auto g0 = std::chrono::steady_clock::now();
    while (generated < max_tokens && !e->stop.load()) {
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        ++generated;

        pending += piece(e->vocab, tok);
        size_t ok = valid_utf8_prefix(pending);
        if (ok > 0) {
            jbyteArray arr = to_jbytes(env, pending.substr(0, ok));
            jboolean keep = env->CallBooleanMethod(callback, on_token, arr);
            env->DeleteLocalRef(arr);
            pending.erase(0, ok);
            if (env->ExceptionCheck() || !keep) {
                e->stop.store(true);
            }
        }

        if ((int) e->cached.size() + 1 >= n_ctx) break;
        std::vector<llama_token> one{tok};
        llama_batch_ext_clear(e->batch);
        int idx = llama_batch_ext_add_token(e->batch, 0, tok);
        llama_pos pos = (llama_pos) e->cached.size();
        llama_batch_ext_set_pos(e->batch, idx, &pos);
        llama_batch_ext_set_output_logits(e->batch, idx, true);
        if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch) != 0) {
            llama_sampler_free(smpl);
            llama_memory_clear(mem, true);
            e->cached.clear();
            return -4;
        }
        e->cached.push_back(tok);
    }
    auto g1 = std::chrono::steady_clock::now();
    double gen_s = std::chrono::duration<double>(g1 - g0).count();
    e->gen_tps = gen_s > 0 ? generated / gen_s : 0;
    llama_sampler_free(smpl);
    return generated;
}

// Returns [prompt_ms, tokens_per_second, prompt_tokens, reused_tokens, n_ctx]
JNIEXPORT jfloatArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeStats(JNIEnv *env, jobject, jlong handle) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    jfloatArray out = env->NewFloatArray(5);
    if (!e) return out;
    float v[5] = {(float) e->prompt_ms, (float) e->gen_tps, (float) e->prompt_tokens, (float) e->reused_tokens,
                  (float) llama_n_ctx(e->ctx)};
    env->SetFloatArrayRegion(out, 0, 5, v);
    return out;
}

// Embeds text with an embedding-mode context. Returns an L2-normalised vector (empty on failure).
JNIEXPORT jfloatArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeEmbed(JNIEnv *env, jobject, jlong handle, jbyteArray jtext) {
    auto *e = reinterpret_cast<NativeEngine *>(handle);
    if (!e || !e->embedding) return env->NewFloatArray(0);
    std::vector<llama_token> tokens = tokenize(e->vocab, jbytes(env, jtext), true);
    if (tokens.empty()) return env->NewFloatArray(0);
    if ((int) tokens.size() > kBatchSize) tokens.resize(kBatchSize);

    llama_memory_t mem = llama_get_memory(e->ctx);
    if (mem) llama_memory_clear(mem, true);
    llama_batch_ext_clear(e->batch);
    for (size_t i = 0; i < tokens.size(); ++i) {
        int idx = llama_batch_ext_add_token(e->batch, 0, tokens[i]);
        llama_pos pos = (llama_pos) i;
        llama_batch_ext_set_pos(e->batch, idx, &pos);
        llama_batch_ext_set_output_embd(e->batch, idx, true);
    }
    if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch) < 0) return env->NewFloatArray(0);

    const int n_embd = llama_model_n_embd(e->model);
    std::vector<float> v(n_embd, 0.0f);
    const float *seq = llama_get_embeddings_seq(e->ctx, 0);
    if (seq) {
        std::copy(seq, seq + n_embd, v.begin());
    } else {
        // No pooling: mean-pool token embeddings.
        int count = 0;
        for (size_t i = 0; i < tokens.size(); ++i) {
            const float *t = llama_get_embeddings_ith(e->ctx, (int32_t) i);
            if (!t) continue;
            for (int j = 0; j < n_embd; ++j) v[j] += t[j];
            ++count;
        }
        if (count == 0) return env->NewFloatArray(0);
        for (auto &x : v) x /= (float) count;
    }
    double norm = 0;
    for (float x : v) norm += (double) x * x;
    norm = std::sqrt(norm);
    if (norm > 0) for (auto &x : v) x = (float) (x / norm);
    jfloatArray out = env->NewFloatArray(n_embd);
    env->SetFloatArrayRegion(out, 0, n_embd, v.data());
    return out;
}

}  // extern "C"
