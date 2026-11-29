package com.helperos.app.memory

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.helperos.app.model.KnowledgeChunk
import com.helperos.app.model.KnowledgeDoc
import java.nio.charset.StandardCharsets

class KnowledgeBaseManager(private val context: Context) {
    private val dbHelper = MemoryDatabaseHelper(context.applicationContext)

    fun importFromUri(uri: Uri): Result<KnowledgeDoc> {
        return try {
            val cr = context.contentResolver
            val title = resolveFileName(uri) ?: "document_${System.currentTimeMillis()}"
            val mimeType = cr.getType(uri) ?: if (title.endsWith(".pdf", true)) "application/pdf" else "text/plain"
            val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
                ?: return Result.failure(IllegalStateException("Unable to read selected file."))

            val extractedText = if (mimeType.contains("pdf", true) || title.endsWith(".pdf", true)) {
                PdfTextExtractor.extractText(bytes)
            } else {
                String(bytes, StandardCharsets.UTF_8)
            }.trim()

            if (extractedText.length < 10) {
                return Result.failure(
                    IllegalStateException("No readable text extracted from $title (image-only scanned PDFs are unsupported offline without OCR).")
                )
            }

            val chunks = chunkText(extractedText, chunkSize = 520, overlap = 80)
            val now = System.currentTimeMillis()
            val db = dbHelper.writableDatabase
            db.beginTransaction()
            try {
                val docValues = ContentValues().apply {
                    put("title", title)
                    put("mime_type", mimeType)
                    put("chunk_count", chunks.size)
                    put("imported_at", now)
                }
                val docId = db.insertOrThrow("knowledge_docs", null, docValues)
                for (chunk in chunks) {
                    val cv = ContentValues().apply {
                        put("doc_id", docId)
                        put("doc_title", title)
                        put("content", chunk)
                    }
                    db.insertOrThrow("knowledge_chunks", null, cv)
                }
                db.setTransactionSuccessful()
                Result.success(
                    KnowledgeDoc(
                        id = docId,
                        title = title,
                        mimeType = mimeType,
                        chunkCount = chunks.size,
                        importedAt = now
                    )
                )
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun listDocuments(): List<KnowledgeDoc> {
        val out = mutableListOf<KnowledgeDoc>()
        dbHelper.readableDatabase.query(
            "knowledge_docs",
            arrayOf("id", "title", "mime_type", "chunk_count", "imported_at"),
            null,
            null,
            null,
            null,
            "imported_at DESC"
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    KnowledgeDoc(
                        id = c.getLong(0),
                        title = c.getString(1),
                        mimeType = c.getString(2),
                        chunkCount = c.getInt(3),
                        importedAt = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    fun searchRelevantChunks(query: String, limit: Int = 3): List<KnowledgeChunk> {
        val terms = query.lowercase()
            .split(Regex("[^a-z0-9\\u0600-\\u06FF]+"))
            .filter { it.length >= 2 }
            .distinct()
        if (terms.isEmpty()) return emptyList()

        val candidates = mutableListOf<KnowledgeChunk>()
        dbHelper.readableDatabase.query(
            "knowledge_chunks",
            arrayOf("doc_title", "content"),
            null,
            null,
            null,
            null,
            "id DESC",
            "250"
        ).use { c ->
            while (c.moveToNext()) {
                val docTitle = c.getString(0)
                val body = c.getString(1)
                val lower = "$docTitle $body".lowercase()
                val score = terms.sumOf { term ->
                    if (lower.contains(term)) 1 else 0
                }
                if (score > 0) {
                    candidates.add(KnowledgeChunk(docTitle = docTitle, content = body, score = score))
                }
            }
        }
        return candidates.sortedByDescending { it.score }.take(limit)
    }

    fun clearKnowledgeBase() {
        val db = dbHelper.writableDatabase
        db.delete("knowledge_chunks", null, null)
        db.delete("knowledge_docs", null, null)
    }

    private fun resolveFileName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    companion object {
        fun chunkText(text: String, chunkSize: Int = 520, overlap: Int = 80): List<String> {
            val normalized = text.replace(Regex("\\s+"), " ").trim()
            if (normalized.length <= chunkSize) return listOf(normalized)
            val chunks = mutableListOf<String>()
            var start = 0
            while (start < normalized.length) {
                val end = (start + chunkSize).coerceAtMost(normalized.length)
                chunks.add(normalized.substring(start, end).trim())
                if (end == normalized.length) break
                start = (end - overlap).coerceAtLeast(start + 1)
            }
            return chunks
        }
    }
}
