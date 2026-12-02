package com.jipsa.balearn.domain.chat

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonValue
import com.jipsa.balearn.domain.team_user.TeamUser
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.team_user.TeamUserRole
import java.util.UUID

@JvmInline
value class ChatId(@JsonValue val value: String = UUID.randomUUID().toString())

data class ChatInfo(
    val message: String,
    val type: ChatType
)

@JsonFormat(shape = JsonFormat.Shape.STRING)
enum class ChatType(type: String) {
    ENTER("입장"),
    EXIT("퇴장"),
    TALK("대화")
}

data class Sender(
    val id: TeamUserId,
    val nickname: String,
    val profileImageUrl: String,
    val role: TeamUserRole
) {
    companion object {
        fun from(teamUser: TeamUser): Sender {
            return Sender(
                id = teamUser.id,
                nickname = teamUser.profile.nickname,
                profileImageUrl = teamUser.profile.profileImageUrl,
                role = teamUser.profile.role
            )
        }
    }
}
