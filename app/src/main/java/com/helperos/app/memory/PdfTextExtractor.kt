package com.helperos.app.memory

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater

object PdfTextExtractor {

    fun extractText(pdfBytes: ByteArray): String {
        val rawLatin = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val extracted = StringBuilder()

        // 1. Collect uncompressed text blocks directly
        extractPdfTextOperators(rawLatin, extracted)

        // 2. Decompress FlateDecode streams and inspect for BT...ET text operators
        val streamRegex = Regex("stream\\r?\\n(.*?)\\r?\\nendstream", setOf(RegexOption.DOT_MATCHES_ALL))
        for (match in streamRegex.findAll(rawLatin)) {
            val streamData = match.groupValues[1].toByteArray(StandardCharsets.ISO_8859_1)
            val inflated = tryInflate(streamData) ?: continue
            val text = String(inflated, StandardCharsets.ISO_8859_1)
            extractPdfTextOperators(text, extracted)
        }

        val cleaned = extracted.toString()
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()

        return cleaned
    }

    private fun tryInflate(compressed: ByteArray): ByteArray? {
        if (compressed.size < 4) return null
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var loops = 0
            while (!inflater.finished() && loops < 1024) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, count)
                }
                loops++
            }
            val result = out.toByteArray()
            if (result.isEmpty()) null else result
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun extractPdfTextOperators(content: String, out: StringBuilder) {
        val blockRegex = Regex("BT(.*?)ET", setOf(RegexOption.DOT_MATCHES_ALL))
        val literalRegex = Regex("\\(([^()\\\\]*(?:\\\\.[^()\\\\]*)*)\\)")
        for (block in blockRegex.findAll(content)) {
            val body = block.groupValues[1]
            var appended = false
            for (lit in literalRegex.findAll(body)) {
                val unescaped = unescapePdfLiteral(lit.groupValues[1])
                if (unescaped.isNotBlank()) {
                    out.append(unescaped).append(' ')
                    appended = true
                }
            }
            if (appended) out.append('\n')
        }
    }

    private fun unescapePdfLiteral(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < input.length) {
                val next = input[i + 1]
                when (next) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append(' '); i += 2 }
                    't' -> { sb.append(' '); i += 2 }
                    '(', ')', '\\' -> { sb.append(next); i += 2 }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                if (ch.code in 32..126 || ch == '\n') {
                    sb.append(ch)
                }
                i++
            }
        }
        return sb.toString()
    }
}
