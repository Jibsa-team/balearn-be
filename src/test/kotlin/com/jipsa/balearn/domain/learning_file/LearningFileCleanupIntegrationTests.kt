package com.jipsa.balearn.domain.learning_file

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.Storage
import com.jipsa.balearn.common.dto.File
import com.jipsa.balearn.database.learning_file.entity.LearningFIleInfoVO
import com.jipsa.balearn.database.learning_file.entity.LearningFileEntity
import com.jipsa.balearn.database.learning_file.repository.LearningFileCleanupRepository
import com.jipsa.balearn.database.learning_file.repository.LearningFileJpaRepository
import com.jipsa.balearn.database.team.entity.TeamEntity
import com.jipsa.balearn.database.team.entity.TeamInfoVO
import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.database.team_user.entity.TeamUserProfileVO
import com.jipsa.balearn.database.user.entity.UserEntity
import com.jipsa.balearn.database.user.entity.UserProfileVO
import com.jipsa.balearn.database.user.entity.UserProviderVO
import com.jipsa.balearn.domain.storage.LearningFileObjectStore
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team.TeamReader
import com.jipsa.balearn.domain.team.TeamService
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.infra.gcs.GcsMediaStorage
import com.jipsa.balearn.infra.jwt.JwtGenerator
import com.jipsa.balearn.infra.storage.LocalMediaStorage
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@AutoConfigureMockMvc
@SpringBootTest(properties = ["balearn.storage.cleanup-interval-ms=3600000"])
class LearningFileCleanupIntegrationTests @Autowired constructor(
    private val entityManager: EntityManager,
    private val transaction: TransactionTemplate,
    private val teams: TeamService,
    private val mvc: MockMvc,
    private val generator: JwtGenerator,
    private val teamReader: TeamReader,
    private val learningFiles: LearningFileService,
    private val files: LearningFileJpaRepository,
    private val jobs: LearningFileCleanupRepository,
    private val worker: LearningFileCleanupWorker,
    private val local: LocalMediaStorage,
    private val jdbc: JdbcTemplate
) {
    @Test
    fun removesOnlyTheDeletedTeamsObjects() = withTeam { removed ->
        withTeam { retained ->
            val first = upload(removed)
            val second = upload(retained)

            teams.deleteTeam(removed.id, removed.owner)

            assertFalse(files.existsById(first.id))
            assertTrue(jobs.existsById(first.id))
            assertTrue(present(first))
            worker.processPending()

            assertFalse(jobs.existsById(first.id))
            assertFalse(present(first))
            assertTrue(files.existsById(second.id))
            assertTrue(present(second))
        }
    }

    @Test
    fun rollbackPreservesMetadataAndObjects() = withTeam { team ->
        val file = upload(team)
        transaction.executeWithoutResult { status ->
            teams.deleteTeam(team.id, team.owner)
            assertTrue(jobs.existsById(file.id))
            worker.processPending()
            assertTrue(present(file))
            status.setRollbackOnly()
        }

        assertTrue(files.existsById(file.id))
        assertFalse(jobs.existsById(file.id))
        assertTrue(present(file))
    }

    @Test
    fun retriesAfterStorageFailureAndFinishesAnAlreadyMissingObject() = withTeam { team ->
        val first = upload(team)
        val alreadyMissing = upload(team)
        local.deleteLearningFile(alreadyMissing.url)
        teams.deleteTeam(team.id, team.owner)

        val failingWorker = workerWith { url ->
            if (url == first.url) throw IOException("Simulated storage outage")
            local.deleteLearningFile(url)
        }
        failingWorker.processPending()

        assertTrue(present(first))
        assertTrue(jobs.findById(first.id).orElseThrow().nextAttemptAt.isAfter(LocalDateTime.now(ZoneOffset.UTC)))
        assertFalse(jobs.existsById(alreadyMissing.id))
        assertEquals(1, jdbc.update(
            "UPDATE learning_file_cleanup_jobs SET next_attempt_at = UTC_TIMESTAMP(6) WHERE file_id = ?", first.id
        ))

        worker.processPending()
        assertFalse(jobs.existsById(first.id))
        assertFalse(present(first))
    }

    @Test
    fun otherWorkerSkipsAnInProgressDeletion() = withTeam { team ->
        val file = upload(team)
        teams.deleteTeam(team.id, team.owner)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstWorker = workerWith { url ->
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            local.deleteLearningFile(url)
        }
        val threads = Executors.newFixedThreadPool(2)
        try {
            val first = threads.submit { firstWorker.processPending() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            threads.submit { worker.processPending() }.get(5, TimeUnit.SECONDS)
            assertTrue(present(file))
            assertTrue(jobs.existsById(file.id))
            release.countDown()
            first.get(5, TimeUnit.SECONDS)
            assertFalse(present(file))
            assertFalse(jobs.existsById(file.id))
        } finally {
            release.countDown()
            threads.shutdownNow()
        }
    }

    @Test
    fun deletionIncludesAnUploadThatWasAlreadyInProgress() = withTeam { team ->
        val uploadStarted = CountDownLatch(1)
        val finishUpload = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(2)
        try {
            val upload = threads.submit<StoredFile> {
                requireNotNull(transaction.execute {
                    teamReader.readForFileUpload(team.id)
                    uploadStarted.countDown()
                    check(finishUpload.await(10, TimeUnit.SECONDS))
                    upload(team)
                })
            }
            assertTrue(uploadStarted.await(5, TimeUnit.SECONDS))
            val deletion = threads.submit { teams.deleteTeam(team.id, team.owner) }
            assertFailsWith<TimeoutException> { deletion.get(200, TimeUnit.MILLISECONDS) }
            finishUpload.countDown()
            val file = upload.get(5, TimeUnit.SECONDS)
            deletion.get(5, TimeUnit.SECONDS)

            assertTrue(jobs.existsById(file.id))
            assertFalse(files.existsById(file.id))
            worker.processPending()
            assertFalse(present(file))
        } finally {
            finishUpload.countDown()
            threads.shutdownNow()
        }
    }

    @Test
    fun queuesBothCurrentAndLegacyGcsObjectReferences() = withTeam { team ->
        val privateKey = "learningFile/${UUID.randomUUID()}.pdf"
        val legacyKey = "learningFile/${UUID.randomUUID()}.pdf"
        val first = attach(team, "gs://private-qa/$privateKey")
        val second = attach(team, "https://media.example.test/$legacyKey")
        val storage = mock(Storage::class.java)
        val gcs = GcsMediaStorage(storage, "public-qa", "https://media.example.test", "private-qa")

        teams.deleteTeam(team.id, team.owner)
        workerWith(gcs::deleteLearningFile).processPending()

        verify(storage).delete(BlobId.of("private-qa", privateKey))
        verify(storage).delete(BlobId.of("public-qa", legacyKey))
        assertFalse(jobs.existsById(first.id))
        assertFalse(jobs.existsById(second.id))
    }

    @Test
    fun formerAuthorsCannotDownloadOrDeleteTheirFiles() = withTeam { team ->
        withTeam { other ->
            val author = other.owner
            val authorAuth = "Bearer " + generator.generateAccessToken(author)
            val ownerAuth = "Bearer " + generator.generateAccessToken(team.owner)
            val teamPath = "/api/team/${team.id.value}"
            for (leave in listOf(true, false)) {
                val membership = requireNotNull(transaction.execute {
                    TeamUserEntity(0, TeamUserProfileVO("Author", "/Avatar.png", TeamUserRole.MEMBER),
                        entityManager.find(TeamEntity::class.java, team.id.value),
                        entityManager.find(UserEntity::class.java, author.id.value))
                        .also(entityManager::persist).toDomain()
                })
                val fixture = team.copy(owner = author)
                val active = upload(fixture)
                val retained = upload(fixture)
                // Service tests have no authenticated request for JPA auditing.
                for (file in listOf(active, retained)) {
                    assertEquals(1, jdbc.update("UPDATE learning_files SET created_by = ? WHERE id = ?", author.id.value, file.id))
                }
                val path = "/api/file/${retained.id}"
                mvc.perform(delete("/api/file/${active.id}").header("Authorization", authorAuth))
                    .andExpect(status().isOk)
                assertFalse(files.existsById(active.id))
                val removal = if (leave) delete("$teamPath/me").header("Authorization", authorAuth)
                    else delete("$teamPath/user/${membership.id.value}").header("Authorization", ownerAuth)
                mvc.perform(removal).andExpect(status().isOk)
                mvc.perform(get("$path/download").header("Authorization", authorAuth))
                    .andExpect(status().isForbidden)
                mvc.perform(delete(path).header("Authorization", authorAuth))
                    .andExpect(status().isForbidden)
                assertTrue(files.existsById(retained.id))
                assertTrue(present(retained))
                assertFalse(jobs.existsById(retained.id))
                mvc.perform(delete(path).header("Authorization", ownerAuth)).andExpect(status().isOk)
            }
        }
    }

    private fun workerWith(delete: (String) -> Boolean): LearningFileCleanupWorker {
        val storage = object : LearningFileObjectStore {
            override fun openLearningFile(url: String): InputStream? = null
            override fun deleteLearningFile(url: String): Boolean = delete(url)
        }
        return LearningFileCleanupWorker(jobs, listOf(storage), requireNotNull(transaction.transactionManager))
    }

    private fun upload(team: Fixture): StoredFile {
        val bytes = "QA attachment".toByteArray()
        val file = learningFiles.appendLearningFile(
            "QA attachment", File("text/plain", bytes, "qa.txt", bytes.size.toLong()), team.owner, team.id
        )
        val url = requireNotNull(jdbc.queryForObject(
            "SELECT file_url FROM learning_files WHERE id = ?", String::class.java, file.id
        ))
        return StoredFile(file.id, url).also(team.files::add)
    }

    private fun attach(team: Fixture, url: String): StoredFile = requireNotNull(transaction.execute {
        val entity = LearningFileEntity(0, entityManager.find(TeamEntity::class.java, team.id.value),
            LearningFIleInfoVO("QA attachment", url, 0, "application/pdf"))
        entityManager.persist(entity)
        StoredFile(entity.id, url)
    }).also(team.files::add)

    private fun present(file: StoredFile): Boolean = local.openLearningFile(file.url)?.use { true } ?: false

    private fun withTeam(test: (Fixture) -> Unit) {
        val fixture = requireNotNull(transaction.execute {
            val team = TeamEntity(0, TeamInfoVO("File cleanup QA", "")).also(entityManager::persist)
            val key = UUID.randomUUID().toString()
            val owner = UserEntity(0, UserProfileVO("File cleanup QA", "$key@balearn.test", null),
                UserProviderVO(AuthProvider.KAKAO, key)).also(entityManager::persist)
            TeamUserEntity(0, TeamUserProfileVO("Owner", "/Avatar.png", TeamUserRole.OWNER), team, owner)
                .also(entityManager::persist)
            Fixture(TeamId(team.id), owner.toDomain())
        })
        try {
            test(fixture)
        } finally {
            transaction.executeWithoutResult {
                if (entityManager.find(TeamEntity::class.java, fixture.id.value) != null) {
                    teams.deleteTeam(fixture.id, fixture.owner)
                }
                entityManager.flush()
                entityManager.remove(entityManager.find(UserEntity::class.java, fixture.owner.id.value))
            }
            fixture.files.forEach { file ->
                local.deleteLearningFile(file.url)
                jobs.deleteById(file.id)
            }
        }
    }

    private data class Fixture(val id: TeamId, val owner: User, val files: MutableList<StoredFile> = mutableListOf())
    private data class StoredFile(val id: Long, val url: String)
}
