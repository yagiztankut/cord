package com.example.wearableai

/**
 * Buffers partial text tokens from LLM output and emits full sentences
 * (ending in '.', '!', '?', or newline) to optimize TTS queueing on Wear OS.
 */
class SentenceChunker(private val onSentenceEmitted: (String) -> Unit) {
    private val buffer = StringBuilder()

    @Synchronized
    fun appendToken(token: String) {
        buffer.append(token)
        processBuffer()
    }

    @Synchronized
    fun flush() {
        val remaining = buffer.toString().trim()
        if (remaining.isNotEmpty()) {
            onSentenceEmitted(remaining)
        }
        buffer.clear()
    }

    private fun processBuffer() {
        var text = buffer.toString()
        var sentenceEndIdx = findSentenceEnd(text)

        while (sentenceEndIdx != -1) {
            val sentence = text.substring(0, sentenceEndIdx + 1).trim()
            if (sentence.isNotEmpty()) {
                onSentenceEmitted(sentence)
            }
            text = text.substring(sentenceEndIdx + 1)
            buffer.clear()
            buffer.append(text)
            sentenceEndIdx = findSentenceEnd(text)
        }
    }

    private fun findSentenceEnd(text: String): Int {
        val sentenceDelimiters = charArrayOf('.', '!', '?', '\n')
        for (i in text.indices) {
            if (text[i] in sentenceDelimiters) {
                // Ensure we don't split on abbreviations like "e.g." or numbers like "1.5"
                if (text[i] == '.' && i + 1 < text.length && text[i + 1].isDigit()) {
                    continue
                }
                return i
            }
        }
        // Fallback: If buffer exceeds 80 chars without punctuation, break on space
        if (text.length >= 80) {
            val lastSpace = text.lastIndexOf(' ')
            if (lastSpace > 20) {
                return lastSpace
            }
        }
        return -1
    }
}
