package com.jipsa.balearn.domain.user

import com.fasterxml.jackson.databind.ObjectMapper
import com.jipsa.balearn.api.user.AuthApi
import com.jipsa.balearn.infra.jwt.JwtGenerator
import com.jipsa.balearn.infra.jwt.JwtProperties
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.dao.CannotAcquireLockException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest
class TokenReissueConcurrencyIntegrationTests @Autowired constructor(
    private val service: UserService,
    private val redis: RedisRepository,
    private val redisTemplate: RedisTemplate<String, String>,
    private val generator: JwtGenerator,
    private val properties: JwtProperties,
    private val mapper: ObjectMapper
) {
    @MockBean
    private lateinit var reader: UserReader

    private val id = UserId(UUID.randomUUID().mostSignificantBits)
    private val user = User(id, UserProfile("Member", ""), UserProvider(AuthProvider.KAKAO, "member"))
    private val original = generator.generateRefreshToken(user)
    private val refreshKey = redis.generateRefreshTokenKey(id)
    private val lockKey = "lock:reissue:${id.value}"
    private val graceKey = redis.graceKey(id)

    @BeforeEach
    fun prepare() {
        Mockito.`when`(reader.read(id)).thenReturn(user)
        redis.saveValue(refreshKey, original, 60_000)
    }

    @AfterEach
    fun cleanup() {
        redis.deleteSession(id)
        redis.delete(lockKey)
    }

    private fun reissue(token: String, login: String? = null): ReissueToken {
        val request = MockHttpServletRequest()
        val cookies = mutableListOf(Cookie("refreshToken", token))
        if (login != null) cookies.add(Cookie("loginToken", login))
        request.setCookies(*cookies.toTypedArray())
        return service.reissueToken(request, MockHttpServletResponse())
    }

    private fun <T> concurrent(action: () -> T): List<T> {
        val pool = Executors.newFixedThreadPool(6)
        val barrier = CyclicBarrier(6)
        return try {
            List(6) {
                pool.submit<T> {
                    barrier.await(5, TimeUnit.SECONDS)
                    action()
                }
            }.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `six concurrent POSTs share the access token and refresh cookie`() {
        val mvc = MockMvcBuilders.standaloneSetup(AuthApi(service)).build()
        val pairs = concurrent {
            val response = mvc.perform(post("/api/auth/reissue").cookie(Cookie("refreshToken", original)))
                .andReturn().response
            assertEquals(200, response.status)
            val access = mapper.readTree(response.contentAsByteArray).at("/result/accessToken").asText()
            val cookie = requireNotNull(response.getCookie("refreshToken"))
            assertTrue(access.isNotBlank() && cookie.isHttpOnly)
            access to cookie.value
        }
        assertEquals(1, pairs.distinct().size)
        val rotated = pairs.first().second
        assertTrue(rotated != original && rotated == redis.getValue(refreshKey))
        val ttl = requireNotNull(redisTemplate.getExpire(graceKey, TimeUnit.MILLISECONDS))
        assertTrue(ttl in 1L..10_000L)
        val next = reissue(rotated)
        assertTrue(next.refreshToken != rotated)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(original) }
    }

    @Test
    fun `a replaced refresh invalidates an otherwise matching grace entry`() {
        reissue(original)
        assertTrue(redis.isExistValue(graceKey))
        redis.saveValue(refreshKey, "replacement", 60_000)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(original) }
        assertTrue(redis.getValue(refreshKey) == "replacement")
    }

    @Test
    fun `expired grace rejects previous refresh`() {
        reissue(original)
        assertTrue(redisTemplate.expire(graceKey, 100, TimeUnit.MILLISECONDS) == true)
        Thread.sleep(200)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(original) }
    }

    @Test
    fun `logout removes both generations and blacklists access`() {
        val result = reissue(original)
        val blacklist = redis.generateBlackListTokenKey(result.accessToken)
        try {
            val request = MockHttpServletRequest().apply { addHeader("Authorization", "Bearer ${result.accessToken}") }
            service.logoutUser(MockHttpServletResponse(), request, id)
            assertTrue(redis.isExistValue(blacklist))
            assertTrue(!redis.isExistValue(graceKey) && !redis.isExistValue(refreshKey))
            for (token in listOf(original, result.refreshToken)) {
                assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(token) }
            }
        } finally {
            redis.delete(blacklist)
        }
    }

    @Test
    fun `login cookie takes priority and is consumed once without grace`() {
        val login = generator.generateLoginToken(user)
        redis.saveValue(redis.generateLoginTokenKey(id), login, 60_000)
        val successes = concurrent {
            try {
                reissue(original, login)
                true
            } catch (ex: CustomJwtException.JwtNotValidateException) {
                false
            }
        }
        assertEquals(1, successes.count { it })
        assertTrue(!redis.isExistValue(redis.generateLoginTokenKey(id)) && !redis.isExistValue(graceKey))
    }

    @Test
    fun `invalid JWTs fail before contention and valid requests cannot bypass timeout`() {
        val expired = JwtGenerator(properties.copy(refreshTokenValidity = -5000)).generateRefreshToken(user)
        val prefix = original.substringBeforeLast('.') + "."
        val forged = prefix + (if (original[prefix.length] == 'A') "B" else "A") + original.drop(prefix.length + 1)
        redis.saveValue(lockKey, "other", 30_000)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(forged) }
        assertFailsWith<CustomJwtException.JwtExpriedException> { reissue(expired) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { reissue(generator.generateAccessToken(user)) }
        assertFailsWith<CannotAcquireLockException> { reissue(original) }
        assertTrue(redis.getValue(refreshKey) == original)
    }

    @Test
    fun `lost lease cannot rotate or release another owner lock`() {
        redis.withReissueLock(id) { owner ->
            redis.saveValue(lockKey, "replacement", 5000)
            assertFailsWith<CannotAcquireLockException> {
                redis.rotateToken(id, owner, original, "unused", 5000, null)
            }
        }
        assertTrue(redis.getValue(lockKey) == "replacement" && redis.getValue(refreshKey) == original)
    }
}
