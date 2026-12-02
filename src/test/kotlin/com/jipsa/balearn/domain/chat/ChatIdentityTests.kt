package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.api.chat.dto.ChatResponse
import com.jipsa.balearn.database.chat.document.ChatDocument
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.team_user.TeamUserRole
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ChatIdentityTests {
    private val createdAt = LocalDateTime.of(2026, 12, 2, 9, 0)
    private val sender = Sender(TeamUserId(2), "Member", "/Avatar.png", TeamUserRole.MEMBER)

    @Test
    fun `two new messages with identical content and timestamps still have unique ids`() {
        val first = chat(ChatId(), "hello")
        val second = chat(ChatId(), "hello")
        assertNotEquals("0", first.stableId())
        assertNotEquals(first.stableId(), second.stableId())
        assertEquals(first.stableId(), ChatResponse.from(first).id)
        assertEquals(first.stableId(), ChatDocument.from(first).id)
    }

    @Test
    fun `legacy ids are distinct by message and stable across responses and repeat indexing`() {
        val message = chat(ChatId("0"), "hello")
        val original = chat(ChatId("0"), "hello")
        val different = chat(ChatId("0"), "another message")
        assertEquals(message.stableId(), original.stableId())
        assertNotEquals("0", message.stableId())
        assertNotEquals(message.stableId(), different.stableId())
        assertEquals(ChatResponse.from(original).id, ChatDocument.from(message).id)
        assertEquals(message.stableId(), ChatDocument.from(message).toDomain().stableId())
    }

    private fun chat(id: ChatId, text: String): Chat {
        return Chat(id, TeamId(1), sender, ChatInfo(text, ChatType.TALK), createdAt, createdAt)
    }
}
