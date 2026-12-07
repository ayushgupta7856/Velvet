// JNI bridge between Kotlin (com.velvet.app.core.llm.LlamaNative) and the Velvet engine core.
// One Engine per loaded model. All calls for one engine come from a single thread (Kotlin uses a
// single-threaded dispatcher); only nativeStop() may be called from another thread.

#include <jni.h>

#include <string>
#include <vector>

#include "engine_core.h"

namespace {

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Strings travel as UTF-8 byte arrays (avoids JNI "modified UTF-8" problems with emoji).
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

velvet::Engine *E(jlong h) { return reinterpret_cast<velvet::Engine *>(h); }

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeInit(JNIEnv *env, jobject, jstring lib_dir) {
    velvet::init_backend(jstr(env, lib_dir));
}

JNIEXPORT jstring JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeSystemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(velvet::system_info());
}

JNIEXPORT jlong JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeLoad(JNIEnv *env, jobject, jstring path, jint n_ctx, jint n_threads,
                                                     jboolean embedding, jint n_threads_batch) {
    auto *e = new velvet::Engine();
    if (!e->load(jstr(env, path), n_ctx, n_threads, embedding, n_threads_batch)) { delete e; return 0; }
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeFree(JNIEnv *, jobject, jlong h) { delete E(h); }

JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeContextSize(JNIEnv *, jobject, jlong h) {
    return E(h) ? E(h)->context_size() : 0;
}

JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeTokenCount(JNIEnv *env, jobject, jlong h, jbyteArray text) {
    return E(h) ? E(h)->token_count(jbytes(env, text)) : 0;
}

JNIEXPORT jbyteArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeApplyTemplate(JNIEnv *env, jobject, jlong h, jobjectArray roles,
                                                              jobjectArray contents, jboolean add_assistant) {
    if (!E(h)) return nullptr;
    jsize n = env->GetArrayLength(roles);
    std::vector<std::pair<std::string, std::string>> msgs;
    for (jsize i = 0; i < n; ++i) {
        auto rb = (jbyteArray) env->GetObjectArrayElement(roles, i);
        auto cb = (jbyteArray) env->GetObjectArrayElement(contents, i);
        msgs.emplace_back(jbytes(env, rb), jbytes(env, cb));
        env->DeleteLocalRef(rb);
        env->DeleteLocalRef(cb);
    }
    std::string out = E(h)->apply_template(msgs, add_assistant);
    return out.empty() ? nullptr : to_jbytes(env, out);
}

JNIEXPORT jbyteArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeAssistantPrefix(JNIEnv *env, jobject, jlong h) {
    return to_jbytes(env, E(h) ? E(h)->assistant_prefix() : std::string());
}

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeStop(JNIEnv *, jobject, jlong h) { if (E(h)) E(h)->stop(); }

JNIEXPORT void JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeClearCache(JNIEnv *, jobject, jlong h) { if (E(h)) E(h)->clear_cache(); }

JNIEXPORT jint JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeGenerate(JNIEnv *env, jobject, jlong h, jbyteArray jstable, jbyteArray jprompt,
                                                         jfloat temperature, jfloat top_p, jfloat min_p,
                                                         jfloat repeat_penalty, jint repeat_last_n, jint max_tokens,
                                                         jobject callback) {
    if (!E(h)) return -1;
    jclass cls = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cls, "onToken", "([B)Z");
    velvet::SamplingParams sp;
    sp.temperature = temperature; sp.top_p = top_p; sp.min_p = min_p;
    sp.repeat_penalty = repeat_penalty; sp.repeat_last_n = repeat_last_n; sp.max_tokens = max_tokens;
    return E(h)->generate(jbytes(env, jstable), jbytes(env, jprompt), sp, [&](const std::string &text) {
        jbyteArray arr = to_jbytes(env, text);
        jboolean keep = env->CallBooleanMethod(callback, on_token, arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
        return (bool) keep;
    });
}

JNIEXPORT jboolean JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeSaveCheckpoint(JNIEnv *env, jobject, jlong h, jstring path) {
    return E(h) ? (jboolean) E(h)->save_checkpoint(jstr(env, path)) : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeLoadCheckpoint(JNIEnv *env, jobject, jlong h, jstring path) {
    return E(h) ? (jboolean) E(h)->load_checkpoint(jstr(env, path)) : JNI_FALSE;
}

// [prompt_ms, tokens_per_second, prompt_tokens, reused_tokens, n_ctx, first_token_ms, generated, from_checkpoint]
JNIEXPORT jfloatArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeStats(JNIEnv *env, jobject, jlong h) {
    jfloatArray out = env->NewFloatArray(8);
    if (!E(h)) return out;
    const auto &s = E(h)->stats();
    float v[8] = {(float) s.prompt_ms, (float) s.gen_tps, (float) s.prompt_tokens, (float) s.reused_tokens,
                  (float) E(h)->context_size(), (float) s.first_token_ms, (float) s.generated, s.from_checkpoint ? 1.f : 0.f};
    env->SetFloatArrayRegion(out, 0, 8, v);
    return out;
}

JNIEXPORT jfloatArray JNICALL
Java_com_velvet_app_core_llm_LlamaNative_nativeEmbed(JNIEnv *env, jobject, jlong h, jbyteArray jtext) {
    std::vector<float> v = E(h) ? E(h)->embed(jbytes(env, jtext)) : std::vector<float>();
    jfloatArray out = env->NewFloatArray((jsize) v.size());
    if (!v.empty()) env->SetFloatArrayRegion(out, 0, (jsize) v.size(), v.data());
    return out;
}

}  // extern "C"
