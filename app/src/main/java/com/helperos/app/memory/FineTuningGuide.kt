package com.helperos.app.memory

object FineTuningGuide {
    fun buildSummary(): String = """
Weight Adaptation Architecture (Honest Separation):
• Long-Term Memory (SQLite) & Local Docs (TXT/PDF RAG) inject context at inference time—they do NOT alter GGUF neural weights.
• Phone GPUs/RAM cannot safely backpropagate 1.5B FP16/BF16 weights on-device.
• Real weight training uses LoRA / QLoRA on a desktop PC via scripts/train_helper_lora.py (included in HELPER-OS source):
  1. Train a LoRA adapter on Qwen2.5-1.5B-Instruct with your HELPER persona & domain dataset.
  2. Merge the LoRA adapter into base weights with PEFT merge_and_unload().
  3. Convert & quantize to Q4_K_M GGUF via llama.cpp convert_hf_to_gguf.py + llama-quantize.
  4. Transfer the resulting .gguf file to your phone and load it from Model GGUF -> Load Local .gguf.
    """.trimIndent()
}
