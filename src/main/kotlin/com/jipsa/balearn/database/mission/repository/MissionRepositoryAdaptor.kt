package com.jipsa.balearn.database.mission.repository

import com.jipsa.balearn.database.mission.entity.MissionEntity
import com.jipsa.balearn.database.mission.entity.MissionInfoVO
import com.jipsa.balearn.domain.mission.Mission
import com.jipsa.balearn.domain.mission.MissionId
import com.jipsa.balearn.domain.mission.MissionRepository
import com.jipsa.balearn.domain.notice.exception.CustomMissionException
import com.jipsa.balearn.domain.schedule.ScheduleId
import org.springframework.stereotype.Repository
import kotlin.jvm.optionals.getOrNull

@Repository
class MissionRepositoryAdaptor(
    private val missionJpaRepository: MissionJpaRepository
) : MissionRepository {
    override fun save(mission: Mission): Mission {
        return saveAll(listOf(mission)).single()
    }

    override fun saveAll(missions: List<Mission>): List<Mission> {
        val existingIds = missions.map { it.id.value }.filter { it != 0L }
        val existing = missionJpaRepository.findAllById(existingIds).associateBy { it.id }
        val entities = missions.map { mission ->
            if (mission.id.value == 0L) {
                MissionEntity.from(mission)
            } else {
                val entity = existing[mission.id.value] ?: throw CustomMissionException.MissionNotFoundException
                entity.missionInfo = MissionInfoVO.from(mission.missionInfo)
                entity
            }
        }
        return missionJpaRepository.saveAll(entities).map { it.toDomain() }
    }

    override fun findById(missionId: MissionId): Mission? {
        return missionJpaRepository.findById(missionId.value).getOrNull()?.toDomain()
    }

    override fun findByScheduleId(scheduleId: ScheduleId): List<Mission> {
        return missionJpaRepository.findBySchedule_Id(scheduleId.value).map { it.toDomain() }
    }

    override fun deleteById(missionId: MissionId) {
        missionJpaRepository.deleteById(missionId.value)
    }

    override fun delete(mission: Mission) {
        missionJpaRepository.delete(MissionEntity.from(mission))
    }

    override fun deleteByScheduleId(scheduleId: ScheduleId) {
        missionJpaRepository.deleteBySchedule_Id(scheduleId.value)
    }

    override fun deleteAllById(missions: List<MissionId>) {
        missionJpaRepository.deleteAllById(missions.map { it.value })
    }
}
