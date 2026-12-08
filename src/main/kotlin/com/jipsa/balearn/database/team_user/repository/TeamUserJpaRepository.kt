package com.jipsa.balearn.database.team_user.repository

import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.domain.team_user.TeamUserRole
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface TeamUserJpaRepository : JpaRepository<TeamUserEntity, Long> {

    fun findByTeam_Id(teamId: Long): List<TeamUserEntity>

    fun findByUser_Id(userId: Long): List<TeamUserEntity>

    fun findByTeam_IdAndUser_Id(teamId: Long, userId: Long): TeamUserEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TeamUserEntity t where t.team.id = :teamId and t.user.id = :userId")
    fun findForUpdate(@Param("teamId") teamId: Long, @Param("userId") userId: Long): TeamUserEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findByIdAndTeam_Id(id: Long, teamId: Long): TeamUserEntity?

    fun existsByTeam_IdAndUser_Id(teamId: Long, userId: Long): Boolean

    fun existsByUser_IdAndProfile_Role(userId: Long, role: TeamUserRole): Boolean

    fun existsByTeam_IdAndUser_IdAndProfile_Role(teamId: Long, userId: Long, role: TeamUserRole): Boolean

    fun deleteByTeam_Id(teamId: Long)

    fun deleteByUser_Id(userId: Long)
}
