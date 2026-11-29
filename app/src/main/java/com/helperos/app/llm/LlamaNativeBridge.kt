package com.helperos.app.llm

object LlamaNativeBridge {
    init {
        System.loadLibrary("helper-llama")
    }

    external fun nativeInitBackend()

    external fun nativeLoadModel(
        modelPath: String,
        contextSize: Int,
        threads: Int
    ): Int

    external fun nativeGetModelInfo(): String

    external fun nativeGetLastError(): String

    external fun nativeBeginCompletion(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        temperature: Float
    ): Int

    external fun nativeGenerateNextToken(): String?

    external fun nativeAbortGeneration()

    external fun nativeUnloadModel()

    external fun nativeShutdown()
}
