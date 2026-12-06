# Velvet — Next steps

Read with `PROJECT_CONTEXT.md` (architecture) and `docs/PORTRAIT_PROMPTS.md` (approved portrait prompts).

---

## 1. Best-possible character portraits (planned upgrade)

Today's portraits use **Realistic Vision 6 (Stable Diffusion 1.5)**, full-quality mode:
DPM++ 2M, 28 steps, guidance 4.5, 512×768, rendered on GitHub Actions CPUs (~33 min/picture).
SD 1.5 is old and small, so faces/skin/hands are limited. The plan below gives a clear jump in realism.

### 1.1 What to change (biggest gain first)

| # | Change | Why | Cost on GitHub CPU |
|---|---|---|---|
| A | **SDXL realistic model** (RealVisXL V5, Juggernaut XL, or epiCRealism XL) at **832×1216** | Far more realistic faces, eyes, lips, skin, hands; follows long prompts | ~3–5 min/step → **1.5–2.5 h/picture** |
| B | **3–4 seeds per character**, owner picks the best | Some seeds are simply prettier | ×3–4 pictures |
| C | **Face-fix pass** (re-draw only the face region at higher resolution, img2img strength ~0.35) | Sharper eyes, lashes, lips; removes "AI face" | +20–30 min/picture |
| D | **Hi-res fix / 2× upscale** (ESRGAN 4x-UltraSharp or RealESRGAN, then light img2img) | Detail in hair, skin, fabric | +20–40 min/picture |
| E | More steps (28 → 35–40) | Small gain only; >35 rarely helps | +25% time |

Recommended combination: **A + B (3 seeds) + C**, optionally D for the final picks.

### 1.2 How to do it

1. **Pick and verify the model** (Hugging Face; the repo must be reachable from GitHub runners):
   - Prefer a ready GGUF if one exists (search "RealVisXL GGUF", "Juggernaut XL GGUF"); otherwise use the `.safetensors` checkpoint (~6.5 GB fp16) — stable-diffusion.cpp loads safetensors and can quantize on load (`wtype=q8_0`).
   - Record URL, size and sha256 (use the temporary "probe" workflow approach: a small workflow that lists `https://huggingface.co/api/models/<repo>/tree/main` with `lfs.oid`).
   - Add it to `app/src/main/assets/models.json` as a new key, e.g. `"portrait_model"` (portraits only; the phone keeps the small model).
2. **Check engine support** in `third_party/stable-diffusion.cpp` (pinned in `imagegen/build.gradle.kts`):
   - SDXL needs no extra text-encoder files when the checkpoint is a single-file SDXL model.
   - Face fix: use the `adetail.*` options if available in this sd.cpp version (see `src/api/options.cpp`), otherwise do it in `tools/portraits/main.cpp`: detect the face box (OpenCV Haar/YuNet in Python), crop + upscale the face, img2img it with `init_image` + `strength`, paste it back.
   - Upscale: `hires.*` options (`hires.enabled`, `hires.upscaler`, `hires.scale`, `hires.denoising_strength`) or the `sd_upscaler_*` API with an ESRGAN model.
3. **Extend the portrait tool** `tools/portraits/main.cpp`:
   - read width/height/steps/cfg/sampler/scheduler per job line (so SDXL settings are not hard-coded),
   - optional `init_image` + `strength` (face pass), optional `hires.*` settings.
4. **Workflow** `.github/workflows/portraits.yml`:
   - new inputs: `model` (sd15 | sdxl), `seeds_per_character` (1–4), `face_fix` (bool), `upscale` (bool),
   - job `timeout-minutes: 350` (GitHub max is 6 h per job),
   - one job per (character, seed) → with 36 characters × 3 seeds = 108 jobs, 20 run at a time (~6 rounds),
   - output file names `<id>_s<n>.webp` into an artifact `portrait-candidates` (do **not** commit all candidates),
   - a contact sheet (`tools/portraits/contact_sheet.py`) with labels so the owner can pick.
5. **Selection step**: owner lists the picks (e.g. `emily:2, riya:1, …`); a small workflow input `picks` copies the chosen candidates to `app/src/main/assets/portraits/<id>.webp` and commits.
6. Run **Build APK**.

### 1.3 Time and minutes

* SDXL, 3 seeds, face fix: roughly **5–8 hours** wall time with 20 parallel jobs.
* Free while the repo is **public**. On a private repo this would cost far more than the 2,000 free minutes/month (each machine-hour = 60 minutes), so only run it while public — or on a rented GPU (see 1.4).

### 1.4 Faster alternative: a GPU

On any NVIDIA GPU (Google Colab, RunPod, Vast.ai) the same SDXL picture takes **10–30 seconds** instead of hours.
Build `tools/portraits` with `-DSD_CUDA=ON`, copy `jobs.tsv` (from `make_jobs.py`), run `sdgen`, then commit the chosen `.webp` files.

### 1.5 Limits to remember

* **In-chat photos** are made on the phone with the small SD 1.5 model (SDXL is too heavy for phone RAM/CPU). They will look less polished than SDXL portraits and the face will differ somewhat from the portrait.
  Possible later improvement: use the portrait as an `init_image` / reference (img2img, or IP-Adapter/PhotoMaker if supported by sd.cpp) so phone photos keep her face.
* All portraits must show clearly adult women (prompt says early twenties; negative prompt blocks teen/child looks) and be fully clothed (they appear on the home screen).

---

### 1.6 HD photos on the phone (optional, 12 GB+ RAM phones)

| | Standard (now) | HD (planned) |
|---|---|---|
| Model | Realistic Vision 6, SD 1.5, Q8 GGUF + LCM-LoRA | SDXL realistic **Lightning/Turbo** variant (4–8 steps), Q8 or Q4 GGUF |
| Download | ~1.9 GB | ~3.5–4 GB (Q8) / ~2–2.5 GB (Q4) |
| RAM while drawing | ~2.5–3 GB | ~5–7 GB |
| Phones | 6 GB+ RAM, ARMv8.2 dotprod | 12 GB+ RAM (8 GB at reduced size, slow) |
| Time per photo | ~1–4 min | ~2–5 min (Lightning, 768×1152) |

How: add `image_hd` (+ no LoRA needed for Lightning) to `models.json`; in `ImageEngine` pick HD when installed and RAM ≥ 11 GB;
settings for Lightning: sampler `euler` (or `dpm++2m` with `sgm_uniform`), 6 steps, cfg 1.5–2, 768×1152.
Same SDXL family as the portraits → chat photos match each portrait's face better.
Verify first with a GitHub test render, then on a real 12 GB phone (time, heat, memory).

## 2. Signing key (needed so updates install over old versions)

Without it each APK is signed with a throw-away key → uninstall (and lose chats) before every update.

1. On a computer: `keytool -genkeypair -v -keystore velvet-release.jks -alias velvet -keyalg RSA -keysize 2048 -validity 10000`
2. `base64 -w0 velvet-release.jks > keystore.b64` (macOS: `base64 -i velvet-release.jks`)
3. GitHub → repo **Settings → Secrets and variables → Actions → New repository secret**:
   `VELVET_KEYSTORE_BASE64`, `VELVET_KEYSTORE_PASSWORD`, `VELVET_KEY_ALIAS` (= velvet), `VELVET_KEY_PASSWORD`.
4. Keep the `.jks` file and password safe; never commit them.

## 3. Test on real phones

Install the APK and check: model downloads (chat, voice, photo), first-reply time, tokens/s (Settings → AI model),
voice-note quality, photo time and quality, app lock, notifications, backup/restore, 200-message stability.
Report anything slow or broken with screenshots.

## 4. Repo visibility

The repo was made **public** temporarily so GitHub Actions minutes are free. Switch it back when done:
**Settings → General → Danger Zone → Change visibility → Make private.**
While public, anyone can read/fork the code, characters, portraits and APKs; copies made meanwhile can't be recalled.

## 5. Other improvements (later)

* Group chats: run memory extraction for group conversations.
* Premium / licensing (P10) if the app will be sold.
* Fine-tuned chat model (P9): `tools/finetune/` — needs a GPU machine.
* Optional: phone photos keep the portrait face (see 1.5).
