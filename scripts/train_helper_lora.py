"""
Desktop QLoRA Fine-Tuning Template for HELPER OS (Run on PC with NVIDIA GPU, NOT on phone)
Exports a custom LoRA adapter trained on HELPER persona dialogues for Qwen2.5-1.5B-Instruct,
ready to convert and quantize to GGUF via llama.cpp for POCO X7 Pro (arm64-v8a).

Requirements on PC:
  pip install torch transformers datasets peft trl bitsandbytes accelerate
"""

import json
from pathlib import Path

BASE_MODEL = "Qwen/Qwen2.5-1.5B-Instruct"
DATASET_PATH = Path("helper_persona_dataset.jsonl")
OUTPUT_DIR = Path("./helper-lora-out")


def create_sample_dataset():
    samples = [
        {
            "messages": [
                {"role": "system", "content": "You are HELPER, a calm offline personal voice assistant."},
                {"role": "user", "content": "Who are you?"},
                {"role": "assistant", "content": "I am HELPER, your local voice assistant running directly on your phone."}
            ]
        },
        {
            "messages": [
                {"role": "system", "content": "You are HELPER, a calm offline personal voice assistant."},
                {"role": "user", "content": "Check my battery."},
                {"role": "assistant", "content": "<tool_call>{\"name\":\"get_battery_status\",\"args\":{}}</tool_call>"}
            ]
        }
    ]
    with DATASET_PATH.open("w", encoding="utf-8") as f:
        for row in samples:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    create_sample_dataset()
    print(f"Sample ChatML dataset written to {DATASET_PATH}.")
    print("Next steps on PC:")
    print(f"1. Train LoRA on {BASE_MODEL} using PEFT / TRL SFTTrainer and save to {OUTPUT_DIR}.")
    print("2. Merge LoRA or run: python llama.cpp/convert_lora_to_gguf.py ./helper-lora-out --outfile helper-lora.gguf")
    print("3. Or merge + convert_hf_to_gguf.py + llama-quantize merged.gguf HELPER-Model.gguf Q4_K_M")
    print("4. Copy HELPER-Model.gguf to your Android phone and load it in HELPER OS -> Model GGUF.")
