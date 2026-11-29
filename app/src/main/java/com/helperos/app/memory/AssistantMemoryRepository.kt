package com.helperos.app.memory

import android.content.ContentValues
import android.content.Context
import com.helperos.app.model.ConversationTurn
import com.helperos.app.model.MemoryFact

class AssistantMemoryRepository(context: Context) {
    private val dbHelper = MemoryDatabaseHelper(context.applicationContext)

    fun upsertFact(key: String, value: String, category: String = "general") {
        val cleanKey = key.trim().lowercase().replace(Regex("\\s+"), "_")
        val cleanVal = value.trim()
        if (cleanKey.isEmpty() || cleanVal.isEmpty()) return

        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("fact_key", cleanKey)
            put("fact_value", cleanVal)
            put("category", category.trim().ifBlank { "general" })
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("memory_facts", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllFacts(limit: Int = 50): List<MemoryFact> {
        val out = mutableListOf<MemoryFact>()
        val db = dbHelper.readableDatabase
        db.query(
            "memory_facts",
            arrayOf("id", "fact_key", "fact_value", "category", "updated_at"),
            null,
            null,
            null,
            null,
            "updated_at DESC",
            limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MemoryFact(
                        id = c.getLong(0),
                        key = c.getString(1),
                        value = c.getString(2),
                        category = c.getString(3),
                        updatedAt = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    fun searchFacts(query: String, limit: Int = 12): List<MemoryFact> {
        val tokens = query.lowercase()
            .split(Regex("[^a-z0-9\\u0600-\\u06FF]+"))
            .filter { it.length >= 2 }
            .distinct()
        val all = getAllFacts(60)
        if (tokens.isEmpty()) return all.take(limit)

        return all.sortedByDescending { fact ->
            val hay = "${fact.key} ${fact.value} ${fact.category}".lowercase()
            tokens.count { hay.contains(it) }
        }.take(limit)
    }

    fun deleteFact(factId: Long) {
        dbHelper.writableDatabase.delete("memory_facts", "id = ?", arrayOf(factId.toString()))
    }

    fun appendTurn(role: String, content: String) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("role", role)
            put("content", clean)
            put("timestamp", System.currentTimeMillis())
        }
        db.insert("conversation_turns", null, values)
    }

    fun getRecentTurns(limit: Int = 6): List<ConversationTurn> {
        val out = mutableListOf<ConversationTurn>()
        val db = dbHelper.readableDatabase
        db.query(
            "conversation_turns",
            arrayOf("id", "role", "content", "timestamp"),
            null,
            null,
            null,
            null,
            "id DESC",
            limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ConversationTurn(
                        id = c.getLong(0),
                        role = c.getString(1),
                        content = c.getString(2),
                        timestamp = c.getLong(3)
                    )
                )
            }
        }
        return out.reversed()
    }

    fun formatRecentTurns(limit: Int = 6): String {
        return getRecentTurns(limit).joinToString("\n") { turn ->
            val speaker = if (turn.role == "user") "User" else "HELPER"
            "$speaker: ${turn.content}"
        }
    }

    fun clearAllMemory() {
        val db = dbHelper.writableDatabase
        db.delete("memory_facts", null, null)
        db.delete("conversation_turns", null, null)
    }
}
