// Batch image generator used by CI to render the bundled character portraits with exactly
// the same engine, model, sampler and seed settings the app uses on the phone.
// Input (stdin), one job per line, tab separated: out_path \t seed \t prompt \t negative
// Usage: sdgen <model> <lora-or-empty> <width> <height> <steps> <cfg> <sampler> <threads> < jobs.tsv
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>
#include "stable-diffusion.h"

static bool ok(sd_status_t s, const char *w) {
    if (s == SD_STATUS_OK) return true;
    const char *e = sd_get_last_error();
    fprintf(stderr, "%s failed: %s\n", w, e ? e : "?");
    return false;
}

int main(int argc, char **argv) {
    if (argc < 9) { fprintf(stderr, "usage\n"); return 2; }
    std::string model = argv[1], lora = argv[2];
    int w = atoi(argv[3]), h = atoi(argv[4]), steps = atoi(argv[5]);
    float cfg = (float) atof(argv[6]);
    std::string sampler = argv[7];
    int threads = atoi(argv[8]);

    sd_ctx_opt_t *co = sd_ctx_opt_create();
    if (!ok(sd_opt_set_string(co, "model_path", model.c_str()), "model_path") ||
        !ok(sd_opt_set_int(co, "n_threads", threads), "n_threads")) return 1;
    sd_ctx_t *ctx = nullptr;
    if (!ok(sd_ctx_create(co, &ctx), "load")) return 1;
    sd_opt_free(co);

    std::string line;
    int n = 0;
    while (std::getline(std::cin, line)) {
        std::vector<std::string> f;
        std::stringstream ss(line);
        std::string part;
        while (std::getline(ss, part, '\t')) f.push_back(part);
        if (f.size() < 4) continue;
        sd_img_gen_opt_t *o = sd_img_gen_opt_create();
        bool good = ok(sd_opt_set_string(o, "prompt", f[2].c_str()), "prompt") &&
                    ok(sd_opt_set_string(o, "negative_prompt", f[3].c_str()), "neg") &&
                    ok(sd_opt_set_int(o, "width", w), "w") && ok(sd_opt_set_int(o, "height", h), "h") &&
                    ok(sd_opt_set_int(o, "seed", atoll(f[1].c_str())), "seed") &&
                    ok(sd_opt_set_int(o, "sample.steps", steps), "steps") &&
                    ok(sd_opt_set_float(o, "sample.guidance.txt_cfg", cfg), "cfg") &&
                    ok(sd_opt_set_string(o, "sample.method", sampler.c_str()), "sampler");
        if (good && !lora.empty()) {
            sd_lora_t l{false, 1.0f, lora.c_str()};
            good = ok(sd_opt_set_loras(o, "loras", &l, 1), "lora");
        }
        sd_result_t *r = nullptr;
        if (good && ok(sd_generate_image(ctx, o, &r), "generate") && r && sd_result_get_image_count(r) > 0) {
            const sd_tensor_t *img = sd_result_get_image(r, 0);
            int64_t c = sd_tensor_dim(img, 0), iw = sd_tensor_dim(img, 1), ih = sd_tensor_dim(img, 2);
            const unsigned char *d = (const unsigned char *) sd_tensor_data(img);
            FILE *fp = fopen(f[0].c_str(), "wb");
            fprintf(fp, "P6\n%lld %lld\n255\n", (long long) iw, (long long) ih);
            for (int64_t i = 0; i < iw * ih; ++i) fwrite(d + i * c, 1, 3, fp);
            fclose(fp);
            printf("wrote %s\n", f[0].c_str());
            fflush(stdout);
            ++n;
        }
        if (r) sd_result_free(r);
        sd_opt_free(o);
    }
    sd_ctx_free(ctx);
    return n > 0 ? 0 : 1;
}
