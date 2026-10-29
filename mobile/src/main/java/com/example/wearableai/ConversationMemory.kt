package com.example.wearableai

import java.util.ArrayDeque

private const val DEFAULT_MAX_TURNS = 4

data class ChatTurn(
    val role: Role,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    enum class Role {
        User,
        Assistant,
    }
}

class ConversationMemory(
    private val maxTurns: Int = DEFAULT_MAX_TURNS,
) {
    private val maxMessages: Int = maxTurns.coerceAtLeast(1) * 2
    private val turns = ArrayDeque<ChatTurn>(maxMessages)

    @Synchronized
    fun addUserMessage(content: String) {
        append(ChatTurn(ChatTurn.Role.User, content.trim()))
    }

    @Synchronized
    fun addAssistantMessage(content: String) {
        append(ChatTurn(ChatTurn.Role.Assistant, content.trim()))
    }

    @Synchronized
    fun snapshot(): List<ChatTurn> = turns.toList()

    @Synchronized
    fun clear() {
        turns.clear()
    }

    @Synchronized
    fun size(): Int = turns.size

    private fun append(turn: ChatTurn) {
        if (turn.content.isBlank()) return
        turns.addLast(turn)
        while (turns.size > maxMessages) {
            turns.removeFirst()
        }
    }
}

