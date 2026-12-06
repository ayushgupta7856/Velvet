#!/usr/bin/env python3
"""QLoRA fine-tune of Qwen3.5 on the Velvet dataset, then merge to 16-bit (P9 step 2)."""
import argparse
from unsloth import FastLanguageModel
from datasets import load_dataset
from trl import SFTTrainer, SFTConfig

ap = argparse.ArgumentParser()
ap.add_argument("--base", default="Qwen/Qwen3.5-4B")
ap.add_argument("--data", default="data/train.jsonl")
ap.add_argument("--out", default="out/velvet")
ap.add_argument("--epochs", type=float, default=2)
ap.add_argument("--max-len", type=int, default=4096)
a = ap.parse_args()

model, tok = FastLanguageModel.from_pretrained(a.base, max_seq_length=a.max_len, load_in_4bit=True)
model = FastLanguageModel.get_peft_model(
    model, r=32, lora_alpha=32, lora_dropout=0.0, bias="none",
    target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    use_gradient_checkpointing="unsloth",
)
ds = load_dataset("json", data_files=a.data, split="train")
ds = ds.map(lambda ex: {"text": tok.apply_chat_template(ex["messages"], tokenize=False)})

trainer = SFTTrainer(
    model=model, tokenizer=tok, train_dataset=ds,
    args=SFTConfig(output_dir=a.out, num_train_epochs=a.epochs, per_device_train_batch_size=2,
                   gradient_accumulation_steps=8, learning_rate=1.5e-4, lr_scheduler_type="cosine",
                   warmup_ratio=0.03, logging_steps=10, save_strategy="epoch", bf16=True,
                   dataset_text_field="text", max_seq_length=a.max_len, packing=False),
)
trainer.train()
model.save_pretrained_merged(f"{a.out}/merged", tok, save_method="merged_16bit")
print("Merged model saved to", f"{a.out}/merged")
