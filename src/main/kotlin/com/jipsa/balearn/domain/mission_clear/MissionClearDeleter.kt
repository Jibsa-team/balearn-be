package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.domain.mission.MissionId
import com.jipsa.balearn.domain.team_user.TeamUser
import org.springframework.stereotype.Component

@Component
class MissionClearDeleter(
    private val missionClearRepository: MissionClearRepository,
    private val missionClearScore: MissionClearScore
) {
    fun delete(teamUser: TeamUser, missionId: MissionId) {
        deleteAll(teamUser, listOf(missionId))
    }

    fun deleteAll(teamUser: TeamUser, missionIds: List<MissionId>) {
        val removals = missionIds.filter { missionClearRepository.existsById(it, teamUser.id) }
        if (removals.isEmpty()) return
        missionClearRepository.deleteAllById(teamUser.id, removals)
        missionClearScore.applyAfterCommit(teamUser, -removals.size)
    }
}
