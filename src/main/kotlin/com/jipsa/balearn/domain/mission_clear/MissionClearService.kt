package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.api.mission_clear.dto.LeaderboardResponse
import com.jipsa.balearn.domain.mission.MissionId
import com.jipsa.balearn.domain.mission.MissionReader
import com.jipsa.balearn.domain.notice.exception.CustomMissionException
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserReader
import com.jipsa.balearn.domain.team_user.TeamUserValidator
import com.jipsa.balearn.domain.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class MissionClearService(
    private val missionClearAppender: MissionClearAppender,
    private val missionReader: MissionReader,
    private val missionClearDeleter: MissionClearDeleter,
    private val teamUserReader: TeamUserReader,
    private val leaderboardReader: LeaderboardReader,
    private val teamUserValidator: TeamUserValidator
) {
    @Transactional
    fun appendMissionClear(teamId: TeamId, user: User, missionId: MissionId): MissionClear {
        val teamUser = teamUserReader.readForMissionUpdate(teamId, user.id)
        val mission = readTeamMission(teamId, missionId)
        val missionClear = MissionClear(
            missionClearId = MissionClearId(missionId, teamUser.id),
            mission = mission,
            teamUser = teamUser
        )
        return missionClearAppender.append(missionClear)
    }

    @Transactional
    fun deleteMissionClear(teamId: TeamId, user: User, missionId: MissionId) {
        val teamUser = teamUserReader.readForMissionUpdate(teamId, user.id)
        readTeamMission(teamId, missionId)
        missionClearDeleter.delete(teamUser, missionId)
    }

    @Transactional
    fun appendMissionClears(teamId: TeamId, user: User, createIds: List<MissionId>?, deleteIds: List<MissionId>?) {
        val teamUser = teamUserReader.readForMissionUpdate(teamId, user.id)
        val canceled = deleteIds.orEmpty().toSet()
        val completed = createIds.orEmpty().toSet() - canceled
        val completions = completed.map { missionId ->
            MissionClear(MissionClearId(missionId, teamUser.id), readTeamMission(teamId, missionId), teamUser)
        }
        canceled.forEach { readTeamMission(teamId, it) }
        missionClearAppender.appendAll(completions)
        missionClearDeleter.deleteAll(teamUser, canceled.toList())
    }

    private fun readTeamMission(teamId: TeamId, missionId: MissionId) =
        missionReader.read(missionId).takeIf { it.schedule.team.id == teamId }
            ?: throw CustomMissionException.MissionNotFoundException

    fun readLeaderboard(teamId: TeamId, user: User, topN: Int): List<LeaderboardResponse> {
        teamUserValidator.validTeamUser(teamId, user.id)
        return leaderboardReader.read(teamId, topN)
    }

    fun readMyRank(teamId: TeamId, user: User): LeaderboardResponse {
        val teamUser = teamUserReader.readBy(teamId, user.id)
        return leaderboardReader.read(teamUser)
    }
}
