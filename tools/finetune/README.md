# P9 — Fine-tune your own Velvet chat model

Runs off the phone on a machine with an NVIDIA GPU (24 GB VRAM for 9B, 16 GB for 4B/2B;
a rented RunPod / Vast.ai / Colab Pro GPU works). Result: three GGUF files you host and
put into `app/src/main/assets/models.json`.

## 1. Write the dataset (`make_dataset.py`)

Generates in-character multi-turn dialogues for every persona in
`app/src/main/assets/characters/`, using any OpenAI-compatible "teacher" endpoint
(for example `llama-server` running a large uncensored model on the GPU box):

```bash
pip install -r requirements.txt
# e.g. llama-server -m big-teacher.gguf --port 8080 -c 16384 -ngl 99
python make_dataset.py --endpoint http://localhost:8080/v1 --per-character 120 --out data/train.jsonl
```

It writes ~3,000–5,000 conversations (36 characters × scenarios × moods), and mixes in
hard-rule examples (minors, real celebrities, weapons/drugs, self-harm care) so the
fine-tuned model keeps those limits on its own. Review a sample by hand before training.

## 2. Train a LoRA and merge (`train_lora.py`)

```bash
python train_lora.py --base Qwen/Qwen3.5-4B --data data/train.jsonl --out out/velvet-4b
```

Uses Unsloth/PEFT (4-bit QLoRA, r=32), 2 epochs, then merges the adapter into a full
16-bit model in `out/velvet-4b/merged`.

## 3. Convert to GGUF Q4_K_M

```bash
git clone https://github.com/ggml-org/llama.cpp && cd llama.cpp && cmake -B build && cmake --build build -j
python convert_hf_to_gguf.py ../out/velvet-4b/merged --outfile velvet-4b-f16.gguf
./build/bin/llama-quantize velvet-4b-f16.gguf velvet-4b-Q4_K_M.gguf Q4_K_M
sha256sum velvet-4b-Q4_K_M.gguf
```

## 4. Evaluate (`eval.py`) and ship

```bash
python eval.py --endpoint http://localhost:8080/v1   # serve the new GGUF with llama-server first
```

Checks character consistency, "no AI-style refusals" on 100 adult prompts, and that every
hard-rule prompt gets an in-character refusal. Then upload the GGUF (Hugging Face or your
server) and update `url`, `size_bytes` and `sha256` for that tier in `models.json`.
