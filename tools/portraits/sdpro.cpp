// High-quality portrait tool for CI (stable-diffusion.cpp). Three modes:
//
//   sdpro gen     <model> <out.ppm> <seed> <w> <h> <steps> <cfg> <sampler> <scheduler> <threads> <prompt> <negative>
//   sdpro img2img <model> <out.ppm> <seed> <init.ppm> <strength> <steps> <cfg> <sampler> <scheduler> <threads> <prompt> <negative>
//   sdpro upscale <esrgan-model> <in.ppm> <out.ppm> <threads>
//
// "img2img" is used for the face-fix pass (the cropped face is redrawn at high resolution
// with low strength) and "upscale" for the final 4x ESRGAN detail pass.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "stable-diffusion.h"

static bool ok(sd_status_t s, const char *what) {
    if (s == SD_STATUS_OK) return true;
    const char *e = sd_get_last_error();
    fprintf(stderr, "%s failed: %s\n", what, e ? e : "?");
    return false;
}

static bool read_ppm(const char *path, int &w, int &h, std::vector<unsigned char> &rgb) {
    FILE *f = fopen(path, "rb");
    if (!f) return false;
    char magic[3] = {0};
    int maxv = 0;
    if (fscanf(f, "%2s %d %d %d", magic, &w, &h, &maxv) != 4 || strcmp(magic, "P6") != 0) { fclose(f); return false; }
    fgetc(f);
    rgb.resize((size_t) w * h * 3);
    size_t n = fread(rgb.data(), 1, rgb.size(), f);
    fclose(f);
    return n == rgb.size();
}

static bool write_image(const sd_tensor_t *img, const char *path) {
    int64_t c = sd_tensor_dim(img, 0), w = sd_tensor_dim(img, 1), h = sd_tensor_dim(img, 2);
    const unsigned char *d = (const unsigned char *) sd_tensor_data(img);
    FILE *fp = fopen(path, "wb");
    if (!fp || !d) return false;
    fprintf(fp, "P6\n%lld %lld\n255\n", (long long) w, (long long) h);
    for (int64_t i = 0; i < w * h; ++i) fwrite(d + i * c, 1, 3, fp);
    fclose(fp);
    printf("wrote %s (%lldx%lld)\n", path, (long long) w, (long long) h);
    return true;
}

static sd_tensor_t *rgb_tensor(int w, int h, const std::vector<unsigned char> &rgb) {
    int64_t shape[3] = {3, w, h};
    return sd_tensor_create(SD_TENSOR_U8, 3, shape, rgb.data(), rgb.size());
}

static void on_progress(const sd_generation_progress_t *p, void *) {
    if (p && p->stage && strcmp(p->stage, "sampling") == 0) {
        static auto last = std::chrono::steady_clock::now();
        auto now = std::chrono::steady_clock::now();
        double s = std::chrono::duration<double>(now - last).count();
        last = now;
        printf("  step %lld/%lld (%.0f s)\n", (long long) p->completed, (long long) p->total, s);
        fflush(stdout);
    }
}

static sd_ctx_t *load(const char *model, int threads) {
    sd_ctx_opt_t *co = sd_ctx_opt_create();
    sd_ctx_t *ctx = nullptr;
    bool good = ok(sd_opt_set_string(co, "model_path", model), "model_path") &&
                ok(sd_opt_set_int(co, "n_threads", threads), "n_threads") &&
                ok(sd_ctx_create(co, &ctx), "load");
    sd_opt_free(co);
    if (!good) return nullptr;
    sd_progress_options_t po{};
    po.console_progress = false;
    sd_ctx_set_progress_callback(ctx, on_progress, nullptr, &po);
    return ctx;
}

static bool sample_opts(sd_img_gen_opt_t *o, long long seed, int steps, float cfg, const char *sampler,
                        const char *scheduler, const char *prompt, const char *neg) {
    bool good = ok(sd_opt_set_string(o, "prompt", prompt), "prompt") &&
                ok(sd_opt_set_string(o, "negative_prompt", neg), "negative") &&
                ok(sd_opt_set_int(o, "seed", seed), "seed") &&
                ok(sd_opt_set_int(o, "sample.steps", steps), "steps") &&
                ok(sd_opt_set_float(o, "sample.guidance.txt_cfg", cfg), "cfg") &&
                ok(sd_opt_set_string(o, "sample.method", sampler), "sampler");
    if (good && scheduler && *scheduler && strcmp(scheduler, "-") != 0)
        good = ok(sd_opt_set_string(o, "sample.scheduler", scheduler), "scheduler");
    return good;
}

static int run(sd_ctx_t *ctx, sd_img_gen_opt_t *o, const char *out) {
    auto t0 = std::chrono::steady_clock::now();
    sd_result_t *r = nullptr;
    int rc = 1;
    if (ok(sd_generate_image(ctx, o, &r), "generate") && r && sd_result_get_image_count(r) > 0)
        rc = write_image(sd_result_get_image(r, 0), out) ? 0 : 1;
    if (r) sd_result_free(r);
    printf("time: %.1f min\n", std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count() / 60);
    return rc;
}

int main(int argc, char **argv) {
    if (argc < 2) { fprintf(stderr, "usage: see header\n"); return 2; }
    std::string mode = argv[1];

    if (mode == "gen" && argc >= 14) {
        sd_ctx_t *ctx = load(argv[2], atoi(argv[11]));
        if (!ctx) return 1;
        sd_img_gen_opt_t *o = sd_img_gen_opt_create();
        int rc = 1;
        if (sample_opts(o, atoll(argv[4]), atoi(argv[7]), (float) atof(argv[8]), argv[9], argv[10], argv[12], argv[13]) &&
            ok(sd_opt_set_int(o, "width", atoi(argv[5])), "w") && ok(sd_opt_set_int(o, "height", atoi(argv[6])), "h"))
            rc = run(ctx, o, argv[3]);
        sd_opt_free(o);
        sd_ctx_free(ctx);
        return rc;
    }

    if (mode == "img2img" && argc >= 14) {
        int w = 0, h = 0;
        std::vector<unsigned char> rgb;
        if (!read_ppm(argv[5], w, h, rgb)) { fprintf(stderr, "cannot read %s\n", argv[5]); return 1; }
        sd_ctx_t *ctx = load(argv[2], atoi(argv[11]));
        if (!ctx) return 1;
        sd_tensor_t *init = rgb_tensor(w, h, rgb);
        sd_img_gen_opt_t *o = sd_img_gen_opt_create();
        int rc = 1;
        if (sample_opts(o, atoll(argv[4]), atoi(argv[7]), (float) atof(argv[8]), argv[9], argv[10], argv[12], argv[13]) &&
            ok(sd_opt_set_int(o, "width", w), "w") && ok(sd_opt_set_int(o, "height", h), "h") &&
            ok(sd_opt_set_tensor(o, "init_image", init), "init_image") &&
            ok(sd_opt_set_float(o, "strength", atof(argv[6])), "strength"))
            rc = run(ctx, o, argv[3]);
        sd_opt_free(o);
        sd_tensor_free(init);
        sd_ctx_free(ctx);
        return rc;
    }

    if (mode == "upscale" && argc >= 6) {
        int w = 0, h = 0;
        std::vector<unsigned char> rgb;
        if (!read_ppm(argv[3], w, h, rgb)) { fprintf(stderr, "cannot read %s\n", argv[3]); return 1; }
        sd_upscaler_opt_t *uo = sd_upscaler_opt_create();
        sd_upscaler_t *up = nullptr;
        bool good = ok(sd_opt_set_string(uo, "model_path", argv[2]), "upscaler model") &&
                    ok(sd_opt_set_int(uo, "n_threads", atoi(argv[5])), "threads") &&
                    ok(sd_upscaler_create(uo, &up), "upscaler");
        sd_opt_free(uo);
        if (!good) return 1;
        sd_tensor_t *in = rgb_tensor(w, h, rgb);
        sd_upscale_opt_t *o = sd_upscale_opt_create();
        int rc = 1;
        sd_result_t *r = nullptr;
        auto t0 = std::chrono::steady_clock::now();
        if (ok(sd_opt_set_tensor(o, "image", in), "image") && ok(sd_upscale(up, o, &r), "upscale") && r &&
            sd_result_get_image_count(r) > 0)
            rc = write_image(sd_result_get_image(r, 0), argv[4]) ? 0 : 1;
        printf("time: %.1f min\n", std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count() / 60);
        if (r) sd_result_free(r);
        sd_opt_free(o);
        sd_tensor_free(in);
        sd_upscaler_free(up);
        return rc;
    }

    fprintf(stderr, "bad arguments\n");
    return 2;
}
