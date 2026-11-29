====================================================================
HELPER OS — Offline Voice AI Assistant & Minimal Face Launcher
Target Device: POCO X7 Pro / Android 16 (API 36), arm64-v8a
Package ID:    com.helperos.app
====================================================================

1. DELIVERED FILES
------------------
- HELPER-OS-CodeAssist.zip : Standard Android Gradle + NDK/CMake project
  ready to import directly in CodeAssist or Android Studio.
- README.txt               : Installation, GGUF model, wake-word, and
  launcher setup guide.

2. GGUF LANGUAGE MODEL SETUP (OFFLINE AI)
-----------------------------------------
Because real quantized GGUF models are 400 MB - 1.12 GB, they are downloaded
separately from official Hugging Face Qwen repositories (and you can also
download them directly inside HELPER OS -> System Drawer -> Model GGUF):

- Primary Recommended Model (POCO X7 Pro, ~1.12 GB):
  https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF
  File: qwen2.5-1.5b-instruct-q4_k_m.gguf

- Low-RAM Fallback Model (~400 MB):
  https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF
  File: qwen2.5-0.5b-instruct-q4_k_m.gguf

Phone Storage Paths checked automatically on startup:
- /Android/data/com.helperos.app/files/models/
- /Download/HELPER-OS/models/
Or tap "Load Local .gguf" in the Model GGUF tab to pick any .gguf file.

3. OFFLINE WAKE-WORD ("HEY HELPER") SETUP
-----------------------------------------
HELPER OS integrates Vosk Android (com.alphacephei:vosk-android) for
completely offline wake-word spotting using AudioRecord inside a
transparent Foreground Service:
- Open System Drawer -> Voice & Wake -> Download Wake Model (~40 MB).
  Official source: https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip
- Tap "Start Wake Service". A persistent notification appears with a
  "Stop Service" button. Saying "Hey Helper" activates speech capture hands-free.

4. MEMORY, KNOWLEDGE BASE (RAG) & REAL FINE-TUNING
--------------------------------------------------
- Long-Term Memory (SQLite): Stores user facts & preferences locally.
- Knowledge Base (TXT / PDF): Imports local .txt and text-based .pdf files
  for offline retrieval during answers.
- True Fine-Tuning (LoRA): Memory & RAG do NOT alter model weights. Use
  scripts/train_helper_lora.py on a desktop GPU, convert to GGUF via
  llama.cpp, and transfer the resulting .gguf file to your phone.

5. PERMISSIONS & LAUNCHER
-------------------------
- RECORD_AUDIO: Required for SpeechRecognizer & offline wake-word listening.
- WRITE_SETTINGS: Optional, prompted with explanation for screen brightness.
- Notification Listener: Optional, prompted before opening Settings to read
  active notifications aloud on request.
- Accessibility Service: Strictly optional, prompted with disclosure; used
  only for spoken global navigation (Home, Back, Recents, Quick Settings, Lock).
- Set as Default Launcher: Open System Drawer -> "Set as Default Launcher"
  (or "Switch Back / Choose Phone Launcher" anytime to restore your old launcher).
