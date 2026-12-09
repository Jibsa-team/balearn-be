package com.jipsa.balearn.database.team.repository

import com.jipsa.balearn.database.team.entity.TeamEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface TeamJpaRepository : JpaRepository<TeamEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select t from TeamEntity t where t.id = :id")
    fun findForFileUpload(@Param("id") id: Long): TeamEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TeamEntity t where t.id = :id")
    fun findForDeletion(@Param("id") id: Long): TeamEntity?
}
