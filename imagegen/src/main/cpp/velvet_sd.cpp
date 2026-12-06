// JNI bridge for on-device image generation (stable-diffusion.cpp).
// Kotlin side: com.velvet.imagegen.StableDiffusion. One generation at a time per context.

#include <jni.h>

#include <atomic>
#include <cstring>
#include <string>
#include <vector>

#include "stable-diffusion.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "VelvetSD", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

std::string g_last_error;

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

bool ok(sd_status_t st, const char *what) {
    if (st == SD_STATUS_OK) return true;
    const char *e = sd_get_last_error();
    g_last_error = std::string(what) + ": " + (e ? e : "error " + std::to_string((int) st));
    LOGI("%s", g_last_error.c_str());
    return false;
}

struct ProgressCtx {
    JNIEnv *env;
    jobject cb;
    jmethodID method;
};

void on_progress(const sd_generation_progress_t *p, void *data) {
    auto *pc = static_cast<ProgressCtx *>(data);
    if (!pc || !pc->cb || !p || !p->stage) return;
    if (std::strcmp(p->stage, "sampling") != 0) return;
    pc->env->CallVoidMethod(pc->cb, pc->method, (jint) p->completed, (jint) p->total);
    if (pc->env->ExceptionCheck()) pc->env->ExceptionClear();
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_velvet_imagegen_StableDiffusion_nativeLastError(JNIEnv *env, jobject) {
    return env->NewStringUTF(g_last_error.c_str());
}

// Creates a context. vae/lora may be empty. Returns 0 on failure (see nativeLastError).
JNIEXPORT jlong JNICALL
Java_com_velvet_imagegen_StableDiffusion_nativeCreate(JNIEnv *env, jobject, jstring jmodel, jstring jvae,
                                                      jint threads, jstring jwtype) {
    std::string model = jstr(env, jmodel), vae = jstr(env, jvae), wtype = jstr(env, jwtype);
    sd_ctx_opt_t *opt = sd_ctx_opt_create();
    bool good = ok(sd_opt_set_string(opt, "model_path", model.c_str()), "model_path") &&
                ok(sd_opt_set_int(opt, "n_threads", threads), "n_threads") &&
                ok(sd_opt_set_bool(opt, "enable_mmap", true), "enable_mmap") &&
                ok(sd_opt_set_bool(opt, "vae_conv_direct", false), "vae_conv_direct");
    if (good && !vae.empty()) good = ok(sd_opt_set_string(opt, "vae_path", vae.c_str()), "vae_path");
    if (good && !wtype.empty()) good = ok(sd_opt_set_string(opt, "wtype", wtype.c_str()), "wtype");
    sd_ctx_t *ctx = nullptr;
    if (good) good = ok(sd_ctx_create(opt, &ctx), "load");
    sd_opt_free(opt);
    if (!good || !ctx) return 0;
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_velvet_imagegen_StableDiffusion_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto *ctx = reinterpret_cast<sd_ctx_t *>(handle);
    if (ctx) sd_ctx_free(ctx);
}

JNIEXPORT void JNICALL
Java_com_velvet_imagegen_StableDiffusion_nativeCancel(JNIEnv *, jobject, jlong handle) {
    auto *ctx = reinterpret_cast<sd_ctx_t *>(handle);
    if (ctx) sd_cancel_generation(ctx, SD_CANCEL_ALL);
}

// Returns RGB bytes (width*height*3) or null. progress.onStep(done, total) is called per step.
JNIEXPORT jbyteArray JNICALL
Java_com_velvet_imagegen_StableDiffusion_nativeGenerate(JNIEnv *env, jobject, jlong handle, jstring jprompt,
                                                        jstring jneg, jint width, jint height, jint steps,
                                                        jfloat cfg, jlong seed, jstring jsampler,
                                                        jstring jscheduler, jstring jlora, jfloat lora_mult,
                                                        jobject progress) {
    auto *ctx = reinterpret_cast<sd_ctx_t *>(handle);
    if (!ctx) return nullptr;
    std::string prompt = jstr(env, jprompt), neg = jstr(env, jneg), sampler = jstr(env, jsampler),
                scheduler = jstr(env, jscheduler), lora = jstr(env, jlora);

    ProgressCtx pc{env, progress, nullptr};
    if (progress) {
        jclass cls = env->GetObjectClass(progress);
        pc.method = env->GetMethodID(cls, "onStep", "(II)V");
        sd_progress_options_t po{};
        po.console_progress = false;
        sd_ctx_set_progress_callback(ctx, on_progress, &pc, &po);
    }

    sd_cancel_generation(ctx, SD_CANCEL_RESET);
    sd_img_gen_opt_t *opt = sd_img_gen_opt_create();
    bool good = ok(sd_opt_set_string(opt, "prompt", prompt.c_str()), "prompt") &&
                ok(sd_opt_set_string(opt, "negative_prompt", neg.c_str()), "negative_prompt") &&
                ok(sd_opt_set_int(opt, "width", width), "width") &&
                ok(sd_opt_set_int(opt, "height", height), "height") &&
                ok(sd_opt_set_int(opt, "seed", seed), "seed") &&
                ok(sd_opt_set_int(opt, "sample.steps", steps), "steps") &&
                ok(sd_opt_set_float(opt, "sample.guidance.txt_cfg", cfg), "cfg");
    if (good && !sampler.empty()) good = ok(sd_opt_set_string(opt, "sample.method", sampler.c_str()), "sampler");
    if (good && !scheduler.empty()) good = ok(sd_opt_set_string(opt, "sample.scheduler", scheduler.c_str()), "scheduler");
    if (good && !lora.empty()) {
        sd_lora_t l{false, lora_mult, lora.c_str()};
        good = ok(sd_opt_set_loras(opt, "loras", &l, 1), "loras");
    }

    jbyteArray out = nullptr;
    sd_result_t *res = nullptr;
    if (good && ok(sd_generate_image(ctx, opt, &res), "generate") && res && sd_result_get_image_count(res) > 0) {
        const sd_tensor_t *img = sd_result_get_image(res, 0);
        // U8 [C,W,H], contiguous channel first in memory order => interleaved RGB rows
        int64_t c = sd_tensor_dim(img, 0), w = sd_tensor_dim(img, 1), h = sd_tensor_dim(img, 2);
        const auto *data = static_cast<const uint8_t *>(sd_tensor_data(img));
        if (data && c >= 3 && w == width && h == height) {
            std::vector<uint8_t> rgb((size_t) (w * h * 3));
            for (int64_t i = 0; i < w * h; ++i) {
                rgb[i * 3 + 0] = data[i * c + 0];
                rgb[i * 3 + 1] = data[i * c + 1];
                rgb[i * 3 + 2] = data[i * c + 2];
            }
            out = env->NewByteArray((jsize) rgb.size());
            env->SetByteArrayRegion(out, 0, (jsize) rgb.size(), reinterpret_cast<const jbyte *>(rgb.data()));
        } else {
            g_last_error = "unexpected image shape";
        }
    }
    if (res) sd_result_free(res);
    sd_opt_free(opt);
    if (progress) sd_ctx_set_progress_callback(ctx, nullptr, nullptr, nullptr);
    return out;
}

}  // extern "C"
