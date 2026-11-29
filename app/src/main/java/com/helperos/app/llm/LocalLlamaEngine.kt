package com.helperos.app.llm

import android.app.ActivityManager
import android.content.Context
import com.helperos.app.model.ToolCallRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class LocalLlamaEngine(private val context: Context) {

    private val engineMutex = Mutex()

    @Volatile
    var isModelLoaded: Boolean = false
        private set

    @Volatile
    var activeModelName: String = ""
        private set

    @Volatile
    var activeModelPath: String = ""
        private set

    @Volatile
    var activeContextSize: Int = 2048
        private set

    @Volatile
    var activeModelInfo: String = ""
        private set

    suspend fun loadModel(
        modelPath: String,
        contextSize: Int = 2048,
        threads: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            val file = File(modelPath)
            if (!ModelCatalog.isValidGgufFile(file)) {
                return@withLock Result.failure(
                    IllegalArgumentException("Invalid or missing GGUF file: ${file.name}")
                )
            }

            // Free any previously loaded model first to prevent concurrent model RAM exhaustion.
            if (isModelLoaded) {
                LlamaNativeBridge.nativeUnloadModel()
                isModelLoaded = false
                activeModelInfo = ""
            }

            val availMb = availableRamMb()
            val fileMb = (file.length() / (1024L * 1024L)).toInt()
            val minNeededMb = (fileMb * 1.15f).toInt() + 180
            if (availMb < minNeededMb) {
                return@withLock Result.failure(
                    IllegalStateException(
                        "Low RAM ($availMb MB free, ~${minNeededMb} MB needed for ${file.name}). Try Qwen2.5-0.5B Q4_K_M or smaller context."
                    )
                )
            }

            LlamaNativeBridge.nativeInitBackend()
            val rc = LlamaNativeBridge.nativeLoadModel(file.absolutePath, contextSize, threads)
            if (rc != 0) {
                val err = LlamaNativeBridge.nativeGetLastError()
                    .ifBlank { "Native llama.cpp rejected model (code $rc)." }
                isModelLoaded = false
                return@withLock Result.failure(IllegalStateException(err))
            }

            isModelLoaded = true
            activeModelName = file.name
            activeModelPath = file.absolutePath
            activeContextSize = contextSize
            activeModelInfo = LlamaNativeBridge.nativeGetModelInfo()
            Result.success(activeModelInfo.ifBlank { file.name })
        }
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            LlamaNativeBridge.nativeUnloadModel()
            isModelLoaded = false
            activeModelName = ""
            activeModelPath = ""
            activeModelInfo = ""
        }
    }

    suspend fun generateStreaming(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 280,
        temperature: Float = 0.65f,
        onToken: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            if (!isModelLoaded) {
                return@withLock Result.failure(
                    IllegalStateException("No GGUF model loaded. Open the drawer -> Model GGUF to load Qwen2.5.")
                )
            }

            val startRc = LlamaNativeBridge.nativeBeginCompletion(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = maxTokens,
                temperature = temperature
            )
            if (startRc != 0) {
                val err = LlamaNativeBridge.nativeGetLastError()
                    .ifBlank { "Prompt evaluation failed (code $startRc)." }
                return@withLock Result.failure(IllegalStateException(err))
            }

            val fullBuilder = StringBuilder()
            while (true) {
                val piece = LlamaNativeBridge.nativeGenerateNextToken() ?: break
                if (piece.isNotEmpty()) {
                    fullBuilder.append(piece)
                    onToken(piece)
                }
            }
            Result.success(fullBuilder.toString().trim())
        }
    }

    fun abortGeneration() {
        LlamaNativeBridge.nativeAbortGeneration()
    }

    fun shutdown() {
        LlamaNativeBridge.nativeAbortGeneration()
        LlamaNativeBridge.nativeShutdown()
        isModelLoaded = false
    }

    fun availableRamMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        return mi.availMem / (1024L * 1024L)
    }

    companion object {
        private val TOOL_REGEX =
            Regex("<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val REMEMBER_REGEX =
            Regex("<remember\\s+key=\"([^\"]+)\"(?:\\s+category=\"([^\"]+)\")?\\s*>(.*?)</remember>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        fun parseToolCall(rawOutput: String): ToolCallRequest? {
            val match = TOOL_REGEX.find(rawOutput) ?: return null
            return try {
                val json = JSONObject(match.groupValues[1])
                val name = json.optString("name").trim()
                if (name.isEmpty()) return null
                val argsObj = json.optJSONObject("args")
                val argsMap = mutableMapOf<String, String>()
                if (argsObj != null) {
                    val keys = argsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        argsMap[k] = argsObj.optString(k, "")
                    }
                }
                ToolCallRequest(name = name, args = argsMap)
            } catch (_: Exception) {
                null
            }
        }

        fun extractRememberFacts(rawOutput: String): List<Triple<String, String, String>> {
            return REMEMBER_REGEX.findAll(rawOutput).mapNotNull { m ->
                val key = m.groupValues[1].trim()
                val cat = m.groupValues[2].trim().ifBlank { "general" }
                val value = m.groupValues[3].trim()
                if (key.isNotEmpty() && value.isNotEmpty()) Triple(key, cat, value) else null
            }.toList()
        }

        fun stripInternalTags(rawOutput: String): String {
            return rawOutput
                .replace(TOOL_REGEX, "")
                .replace(REMEMBER_REGEX, "")
                .replace("<|im_end|>", "")
                .trim()
        }
    }
}
