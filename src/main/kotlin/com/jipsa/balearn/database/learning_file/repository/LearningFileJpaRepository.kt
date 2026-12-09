package com.jipsa.balearn.database.learning_file.repository

import com.jipsa.balearn.database.learning_file.entity.LearningFileEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface LearningFileJpaRepository : JpaRepository<LearningFileEntity, Long> {
    fun findByTeam_Id(teamId: Long): List<LearningFileEntity>

    @Modifying
    @Query("delete from LearningFileEntity f where f.team.id = :teamId")
    fun deleteByTeam_Id(@Param("teamId") teamId: Long)

    fun findByTeam_IdOrderByCreatedAtDesc(teamId: Long, pageable: Pageable): List<LearningFileEntity>
}
