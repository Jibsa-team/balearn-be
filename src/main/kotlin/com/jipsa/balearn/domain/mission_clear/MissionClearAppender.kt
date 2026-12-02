package com.jipsa.balearn.domain.mission_clear

import org.springframework.stereotype.Component

@Component
class MissionClearAppender(
    private val missionClearRepository: MissionClearRepository,
    private val missionClearScore: MissionClearScore
) {
    fun append(missionClear: MissionClear): MissionClear {
        if (missionClearRepository.existsById(missionClear.missionClearId)) return missionClear
        val saved = missionClearRepository.save(missionClear)
        missionClearScore.applyAfterCommit(missionClear.teamUser, 1)
        return saved
    }

    fun appendAll(missionClearList: List<MissionClear>): List<MissionClear> {
        val additions = missionClearList.filterNot { missionClearRepository.existsById(it.missionClearId) }
        if (additions.isEmpty()) return emptyList()
        val saved = missionClearRepository.saveAll(additions)
        missionClearScore.applyAfterCommit(additions.first().teamUser, additions.size)
        return saved
    }
}
