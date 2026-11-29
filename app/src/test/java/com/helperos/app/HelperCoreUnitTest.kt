package com.helperos.app

import com.helperos.app.audio.WakeWordManager
import com.helperos.app.llm.LocalLlamaEngine
import com.helperos.app.memory.KnowledgeBaseManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperCoreUnitTest {

    @Test
    fun parsesToolCallAndStripsInternalTags() {
        val raw = """
            Checking that now.
            <tool_call>{"name":"set_brightness","args":{"percent":"45"}}</tool_call>
            <remember key="preferred_name" category="profile">Alex</remember>
        """.trimIndent()

        val tool = LocalLlamaEngine.parseToolCall(raw)
        assertNotNull(tool)
        assertEquals("set_brightness", tool?.name)
        assertEquals("45", tool?.args?.get("percent"))

        val memories = LocalLlamaEngine.extractRememberFacts(raw)
        assertEquals(1, memories.size)
        assertEquals("preferred_name", memories[0].first)
        assertEquals("Alex", memories[0].third)

        val clean = LocalLlamaEngine.stripInternalTags(raw)
        assertEquals("Checking that now.", clean)
    }

    @Test
    fun matchesOfflineWakePhrases() {
        assertTrue(WakeWordManager.matchesTrigger("hey helper"))
        assertTrue(WakeWordManager.matchesTrigger("helper"))
        assertFalse(WakeWordManager.matchesTrigger("hello world"))
    }

    @Test
    fun chunksKnowledgeDocumentWithOverlap() {
        val text = "A".repeat(1200)
        val chunks = KnowledgeBaseManager.chunkText(text, chunkSize = 500, overlap = 50)
        assertTrue(chunks.size >= 3)
        assertEquals(500, chunks[0].length)
    }
}
