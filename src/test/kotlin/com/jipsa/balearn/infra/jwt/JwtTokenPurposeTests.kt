package com.jipsa.balearn.infra.jwt

import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.domain.user.UserProfile
import com.jipsa.balearn.domain.user.UserProvider
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import java.util.Base64
import java.util.Date
import kotlin.test.assertFailsWith

class JwtTokenPurposeTests {
    private val key = Keys.secretKeyFor(io.jsonwebtoken.SignatureAlgorithm.HS256)
    private val properties = JwtProperties(Base64.getEncoder().encodeToString(key.encoded), 3_600_000, 604_800_000, 60_000)
    private val redis = mock(RedisRepository::class.java)
    private val generator = JwtGenerator(properties)
    private val validator = JwtValidator(properties, JwtProvider(properties), redis)
    private val user = User(UserId(1), UserProfile("Member", "member@example.test"), UserProvider(AuthProvider.KAKAO, "member"))

    @Test
    fun `new tokens can only be used for their issued purpose`() {
        val access = generator.generateAccessToken(user)
        val refresh = generator.generateRefreshToken(user)
        val login = generator.generateLoginToken(user)

        validator.validateAccessToken(access)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateAccessToken(refresh) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateAccessToken(login) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateRefreshToken(login) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateLoginToken(refresh) }
        verifyNoInteractions(redis)
    }

    @Test
    fun `refresh and login tokens still require their stored session value`() {
        val refresh = generator.generateRefreshToken(user)
        val login = generator.generateLoginToken(user)
        `when`(redis.generateRefreshTokenKey(user.id)).thenReturn("refresh")
        `when`(redis.generateLoginTokenKey(user.id)).thenReturn("login")
        `when`(redis.getValue("refresh")).thenReturn(refresh, "rotated")
        `when`(redis.getValue("login")).thenReturn(login, "consumed")

        validator.validateRefreshToken(refresh)
        validator.validateLoginToken(login)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateRefreshToken(refresh) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateLoginToken(login) }
    }

    @Test
    fun `legacy signed tokens remain usable only for their unique configured lifetime`() {
        val access = legacyToken(properties.accessTokenValidity)
        val refresh = legacyToken(properties.refreshTokenValidity)
        val login = legacyToken(properties.loginTokenValidity)
        `when`(redis.generateRefreshTokenKey(user.id)).thenReturn("refresh")
        `when`(redis.generateLoginTokenKey(user.id)).thenReturn("login")
        `when`(redis.getValue("refresh")).thenReturn(refresh)
        `when`(redis.getValue("login")).thenReturn(login)

        validator.validateAccessToken(access)
        validator.validateRefreshToken(refresh)
        validator.validateLoginToken(login)
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateAccessToken(refresh) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateAccessToken(login) }
        assertFailsWith<CustomJwtException.JwtNotValidateException> { validator.validateAccessToken(legacyToken(120_000)) }
    }

    @Test
    fun `overlapping legacy lifetimes fail closed`() {
        val overlapping = properties.copy(loginTokenValidity = properties.accessTokenValidity)
        val overlappingValidator = JwtValidator(overlapping, JwtProvider(overlapping), redis)
        val token = legacyToken(properties.accessTokenValidity)

        assertFailsWith<CustomJwtException.JwtNotValidateException> {
            overlappingValidator.validateAccessToken(token)
        }
    }

    private fun legacyToken(validity: Long): String {
        val now = System.currentTimeMillis()
        return Jwts.builder()
            .setSubject(user.id.value.toString())
            .setIssuedAt(Date(now))
            .setExpiration(Date(now + validity))
            .signWith(key)
            .compact()
    }
}
