# PROJECT_CONTEXT

Read this at the start of every session. Brief: `docs/MASTER_PROMPT.md`.

## Architecture

Single Gradle module `:app`, packages split by layer/feature (feature modules can be extracted later
without code changes because features only talk to `core.*`).

```
app/src/main/
├─ cpp/                       velvet_llama.cpp (JNI) + CMakeLists.txt; llama.cpp pinned tag fetched by Gradle (fetchLlamaCpp)
├─ assets/characters/*.json   all 36 personas (30 companion + 6 adult partners)
├─ assets/models.json         model catalog (URLs, sizes, sha256, context per tier)
└─ java/com/velvet/app/
   ├─ app/                    VelvetApp (Hilt, WorkManager), MainActivity, navigation, theme, DI
   ├─ core/llm/               LlmEngine interface, LlamaCppEngine, LlamaNative (JNI), PromptBuilder,
   │                          ReplyGenerator (prompt → stream → safety check), ModelManager,
   │                          ModelDownloadWorker, ModelCatalog, DeviceInfo
   ├─ core/memory/            Embedder (GGUF embed model or hashing fallback), MemoryRepository
   │                          (retrieval, dedupe >0.9 cosine), MemoryWorker (fact extraction + summaries)
   ├─ core/safety/            SafetyGate (5 hard rules, input + output, deflections, crisis helplines)
   ├─ core/relationship/      RelationshipEngine (affection, mood, schedule), ProactiveWorker, Notifications
   ├─ core/security/          KeystoreCrypto (SQLCipher key in Android Keystore), PasswordCrypto (backup, PIN),
   │                          AppLock, DecoyIcon
   ├─ core/data/              Room entities/DAOs (SQLCipher), repositories, SettingsRepository (DataStore),
   │                          CharacterRepository, ChatRepository, BackupManager
   ├─ feature/onboarding      splash, age gate, profile, content prefs, PIN, model download
   ├─ feature/home            character grid (tabs, search, favourites, online now, unread), chats list
   ├─ feature/profile         character profile + scenarios
   ├─ feature/chat            chat screen + ChatViewModel
   ├─ feature/memories        per-character memories (search/edit/pin/delete/forget everything)
   ├─ feature/settings        settings, lock screen, user profile
   └─ feature/modelmanager    tiers, download/pause/resume, import GGUF, perf stats
```

Single build (no flavors) — the owner chose one full build with everything. CI: `.github/workflows/build.yml` (manual trigger, signed APK, artifact + release).

## Key decisions

* **One module, package boundaries** instead of 7 Gradle feature modules: much faster CI builds; split later if needed.
* **llama.cpp pinned to `b13030`**, CPU backend built with `GGML_CPU_ALL_VARIANTS` + `GGML_BACKEND_DL`; the right
  ARM64 variant (NEON/dotprod/i8mm/SVE) is chosen at runtime from `nativeLibraryDir` (so `useLegacyPackaging=true`).
* **KV-cache reuse**: native side keeps the token list in the cache and only decodes the new suffix; for
  recurrent/hybrid models that can't drop a partial sequence it falls back to a full re-process.
* **Chat template**: model's own template via `llama_chat_apply_template`, ChatML fallback. `<think>` blocks are stripped.
* **Embeddings**: optional ~25 MB GGUF embedding model; without it a deterministic hashing embedder is used
  (vectors are tagged so the two kinds are never compared).
* **Age gate** stores only `verified=true` + timestamp, never the DOB.
* **Content**: no topic filtering for verified adults; adult content + explicit intensity are the defaults.
  `SafetyGate` only enforces: no minors in sexual content, no sexual content about named celebrities,
  no weapon/drug-making instructions, crisis care on self-harm. Output that breaks character ("As an AI")
  is regenerated once. No strike/cooldown.
* **Model URLs** in `assets/models.json` are best-guess Hugging Face paths for Qwen3.5 GGUFs and have **no sha256 yet**.

## Status by phase

| Phase | State |
|---|---|
| P0 setup, CI | done |
| P1 llama.cpp + JNI + streaming + stop + KV reuse | done (compiled; not yet run on a phone) |
| P2 model manager | done |
| P3 characters (36), home, profile | done (generated avatars, no artwork yet) |
| P4 chat | done |
| P5 memory | done |
| P6 relationship + proactive | done |
| P7 onboarding, safety, settings | done |
| P8 privacy & polish | mostly done (see open issues) |
| P9 fine-tune | not started (off-device work) |
| P10 release (licensing, update check) | not started |

## Open issues / next steps

* Verify model URLs and add sha256 hashes in `models.json` (or host the files yourself).
* Test on real 6 / 8 / 12 GB phones: first-token latency, tokens/s, 200-message stability.
* Character artwork (WebP avatars) — currently generated gradient initials.
* Custom characters UI (v1.1) — repository support exists (`CharacterRepository.saveCustom`), no screen yet.
* Voice (TTS/STT), group chat — v1.1+.
* Licensing / premium tiers, in-app update check — P10.
* Optional third-party age verification for regions that require it.
