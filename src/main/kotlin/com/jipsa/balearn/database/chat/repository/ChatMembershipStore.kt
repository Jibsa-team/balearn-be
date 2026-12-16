package com.jipsa.balearn.database.chat.repository

import com.jipsa.balearn.domain.chat.Sender
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.domain.user.UserId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
class ChatMembershipStore(private val jdbc: JdbcTemplate) {
    // Query the shared DB at delivery time. Do not cache a positive result across messages.
    fun isMember(teamId: TeamId, userId: UserId): Boolean =
        jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM team_users WHERE $ACTIVE)",
            Boolean::class.java, teamId.value, userId.value) == true

    fun sender(teamId: TeamId, userId: UserId): Sender? =
        jdbc.query("SELECT id, nickname, profile_image_url, role FROM team_users WHERE $ACTIVE",
            { row, _ ->
                Sender(TeamUserId(row.getLong("id")), row.getString("nickname"),
                    row.getString("profile_image_url"), TeamUserRole.valueOf(row.getString("role")))
            }, teamId.value, userId.value).singleOrNull()

    private companion object {
        const val ACTIVE = "team_id = ? AND user_id = ? AND role <> 'EX_MEMBER'"
    }
}
