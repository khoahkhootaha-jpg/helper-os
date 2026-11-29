package com.helperos.app.model

enum class AssistantState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

data class MemoryFact(
    val id: Long = 0L,
    val key: String,
    val value: String,
    val category: String = "general",
    val updatedAt: Long = System.currentTimeMillis()
)

data class ConversationTurn(
    val id: Long = 0L,
    val role: String,
    val content: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class KnowledgeDoc(
    val id: Long = 0L,
    val title: String,
    val mimeType: String,
    val chunkCount: Int,
    val importedAt: Long = System.currentTimeMillis()
)

data class KnowledgeChunk(
    val docTitle: String,
    val content: String,
    val score: Int
)

data class InstalledAppInfo(
    val label: String,
    val packageName: String
)

data class NotificationSummary(
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postedAt: Long
)

data class ModelProfile(
    val id: String,
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    val approxSizeMb: Int,
    val recommendedRamMb: Int,
    val defaultContextSize: Int
)

data class ToolCallRequest(
    val name: String,
    val args: Map<String, String>
)

data class ToolExecutionResult(
    val executed: Boolean,
    val toolName: String,
    val summary: String,
    val success: Boolean
)
