package com.jipsa.balearn.database.learning_file.repository

import com.jipsa.balearn.database.learning_file.entity.LearningFileEntity
import com.jipsa.balearn.domain.learning_file.LearningFile
import com.jipsa.balearn.domain.learning_file.LearningFileId
import com.jipsa.balearn.domain.learning_file.LearningFileRepository
import com.jipsa.balearn.domain.team.TeamId
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import kotlin.jvm.optionals.getOrNull

@Repository
class LearningFileRepositoryAdaptor(
    private val learningFileJpaRepository: LearningFileJpaRepository,
    private val cleanupJobs: LearningFileCleanupRepository
) : LearningFileRepository {
    override fun save(learningFile: LearningFile): LearningFile {
        return learningFileJpaRepository.save(LearningFileEntity.from(learningFile)).toDomain()
    }

    override fun findById(learningFileId: LearningFileId): LearningFile? {
        return learningFileJpaRepository.findById(learningFileId.value).getOrNull()?.toDomain()
    }

    override fun findByTeamId(teamId: TeamId, pageable: Pageable): List<LearningFile> {
        return learningFileJpaRepository.findByTeam_IdOrderByCreatedAtDesc(teamId.value, pageable).map { it.toDomain() }
    }

    override fun delete(learningFile: LearningFile) {
        learningFileJpaRepository.delete(LearningFileEntity.from(learningFile))
        learningFileJpaRepository.flush()
    }

    override fun deleteById(learningFIleId: LearningFileId) {
        learningFileJpaRepository.deleteById(learningFIleId.value)
    }

    @Transactional(propagation = Propagation.MANDATORY)
    override fun deleteByTeamId(teamId: TeamId) {
        cleanupJobs.enqueueTeamFiles(teamId.value)
        learningFileJpaRepository.deleteByTeam_Id(teamId.value)
    }
}
