package com.jipsa.balearn.domain.learning_file

import com.jipsa.balearn.api.learning_file.dto.LearningFileResponse
import com.jipsa.balearn.common.dto.File
import com.jipsa.balearn.domain.notice.exception.CustomLearningFileException
import com.jipsa.balearn.domain.storage.LearningFileObjectStore
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team.TeamReader
import com.jipsa.balearn.domain.team_user.TeamUser
import com.jipsa.balearn.domain.team_user.TeamUserReader
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.domain.team_user.TeamUserValidator
import com.jipsa.balearn.domain.user.User
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.io.InputStream

@Service
class LearningFileService(
    private val learningFileAppender: LearningFileAppender,
    private val fileAppender: FileAppender,
    private val teamUserReader: TeamUserReader,
    private val teamReader: TeamReader,
    private val learningFileReader: LearningFileReader,
    private val teamUserValidator: TeamUserValidator,
    private val learningFileDeleter: LearningFileDeleter,
    private val objectStores: List<LearningFileObjectStore>
) {
    data class Download(val name: String, val size: Long, val stream: InputStream)

    fun openDownload(id: LearningFileId, user: User): Download {
        val file = learningFileReader.read(id)
        teamUserValidator.validTeamUser(file.team.id, user.id)
        val info = file.learningFileInfo
        val stream = objectStores.firstNotNullOfOrNull { it.openLearningFile(info.fileUrl) }
            ?: throw CustomLearningFileException.LearningFileNotFoundException
        return Download(info.name, info.size, stream)
    }
    @Transactional
    fun appendLearningFile(name: String, file: File, user: User, teamId: TeamId): LearningFileResponse {
        val team = teamReader.readForFileUpload(teamId)
        val teamUser = teamUserReader.readBy(teamId, user.id)

        val fileUrl = fileAppender.append(file)

        val learningFile = LearningFile(
            team = team,
            _learningFileInfo = LearningFIleInfo(
                name = name,
                fileUrl = fileUrl,
                size = file.size,
                type = file.contentType
            )
        )
        return LearningFileResponse.from(
            learningFile = learningFileAppender.append(learningFile),
            createdBy = teamUser,
            modifiedBy = teamUser
        )
    }

    @Transactional(rollbackFor = [Exception::class])
    fun deleteLearningFile(learningFileId: LearningFileId, user: User) {
        val learningFile = learningFileReader.read(learningFileId)

        val member = teamUserValidator.validTeamUserForUpdate(learningFile.team.id, user.id)
        if (member.profile.role == TeamUserRole.MEMBER) {
            learningFile.isCreator(user.id)
        }

        learningFileDeleter.delete(learningFile)
    }

    fun readLearningFile(learningFileId: LearningFileId, user: User): LearningFileResponse {
        val learningFile = learningFileReader.read(learningFileId)
        teamUserValidator.validTeamUser(learningFile.team.id, user.id)

        return try {
            LearningFileResponse.from(
                learningFile = learningFile,
                createdBy = learningFile.createdBy?.let { teamUserReader.readBy(learningFile.team.id, it) },
                modifiedBy = learningFile.modifiedBy?.let { teamUserReader.readBy(learningFile.team.id, it) }
            )
        } catch (e: Exception) {
            LearningFileResponse.from(
                learningFile = learningFile,
                createdBy = TeamUser.ex_member(learningFile.team, user),
                modifiedBy = TeamUser.ex_member(learningFile.team, user)
            )
        }
    }

    fun readLearningFilesPage(teamId: TeamId, user: User, pageable: Pageable): List<LearningFileResponse> {
        teamUserValidator.validTeamUser(teamId, user.id)

        return learningFileReader.readAllBy(teamId, pageable).map { learningFile ->
            try {
                LearningFileResponse.from(
                    learningFile = learningFile,
                    createdBy = learningFile.createdBy?.let { teamUserReader.readBy(learningFile.team.id, it) },
                    modifiedBy = learningFile.modifiedBy?.let { teamUserReader.readBy(learningFile.team.id, it) }
                )
            } catch (e: Exception) {
                LearningFileResponse.from(
                    learningFile = learningFile,
                    createdBy = TeamUser.ex_member(learningFile.team, user),
                    modifiedBy = TeamUser.ex_member(learningFile.team, user)
                )
            }
        }
    }
}
