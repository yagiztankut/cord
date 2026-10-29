package com.example.wearableai

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationMemoryTest {
    @Test
    fun trimsToConfiguredWindow() {
        val memory = ConversationMemory(maxTurns = 2)

        memory.addUserMessage("first user")
        memory.addAssistantMessage("first assistant")
        memory.addUserMessage("second user")
        memory.addAssistantMessage("second assistant")
        memory.addUserMessage("third user")
        memory.addAssistantMessage("third assistant")

        val snapshot = memory.snapshot()

        assertEquals(4, snapshot.size)
        assertEquals("second user", snapshot[0].content)
        assertEquals(ChatTurn.Role.User, snapshot[0].role)
        assertEquals("second assistant", snapshot[1].content)
        assertEquals("third user", snapshot[2].content)
        assertEquals("third assistant", snapshot[3].content)
    }
}

