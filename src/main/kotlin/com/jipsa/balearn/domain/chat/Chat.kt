package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.domain.global.Base
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUser
import java.io.Serializable
import java.time.LocalDateTime
import java.util.UUID

class Chat(
    val id: ChatId = ChatId(),
    val teamId: TeamId,
    val sender: Sender,
    val chatInfo: ChatInfo,
    createdAt: LocalDateTime,
    modifiedAt: LocalDateTime,
) : Serializable, Base(
    createdAt = createdAt,
    modifiedAt = modifiedAt
) {
    constructor(
        id: ChatId = ChatId(),
        teamUser: TeamUser,
        chatInfo: ChatInfo,
        createdAt: LocalDateTime,
        modifiedAt: LocalDateTime,
    ) : this(
        id = id,
        teamId = teamUser.team.id,
        sender = Sender.from(teamUser),
        chatInfo = chatInfo,
        createdAt = createdAt,
        modifiedAt = modifiedAt
    )

    fun stableId(): String {
        if (id.value != "0") return id.value

        // Legacy Redis messages all used ID 0. A stable replacement also makes batch retries idempotent.
        val identity = listOf(teamId.value, sender.id.value, createdAt, chatInfo.type, chatInfo.message)
            .joinToString("\n")
        return "legacy-${UUID.nameUUIDFromBytes(identity.toByteArray(Charsets.UTF_8))}"
    }
}
