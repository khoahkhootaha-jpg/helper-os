package com.helperos.app.llm

import android.content.Context
import com.helperos.app.model.ModelProfile
import java.io.File
import java.io.RandomAccessFile

object ModelCatalog {
    val QWEN_1_5B = ModelProfile(
        id = "qwen2.5-1.5b-q4km",
        displayName = "Qwen2.5-1.5B-Instruct (Q4_K_M)",
        fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        approxSizeMb = 1120,
        recommendedRamMb = 1750,
        defaultContextSize = 2048
    )

    val QWEN_0_5B = ModelProfile(
        id = "qwen2.5-0.5b-q4km",
        displayName = "Qwen2.5-0.5B-Instruct (Q4_K_M Fallback)",
        fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        approxSizeMb = 400,
        recommendedRamMb = 850,
        defaultContextSize = 2048
    )

    const val VOSK_SMALL_EN_URL =
        "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"

    fun modelsDir(context: Context): File =
        File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    fun voskModelDir(context: Context): File =
        File(context.filesDir, "vosk-model-en")

    fun findBestLocalModel(context: Context): File? {
        val dir = modelsDir(context)
        val primary = File(dir, QWEN_1_5B.fileName)
        if (isValidGgufFile(primary)) return primary
        val fallback = File(dir, QWEN_0_5B.fileName)
        if (isValidGgufFile(fallback)) return fallback
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && isValidGgufFile(it) }
            ?.maxByOrNull { it.length() }
    }

    fun isValidGgufFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 1024L * 1024L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                val read = raf.read(magic)
                read == 4 &&
                    magic[0] == 'G'.code.toByte() &&
                    magic[1] == 'G'.code.toByte() &&
                    magic[2] == 'U'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }
}
