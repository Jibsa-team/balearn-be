package com.jipsa.balearn.domain.user

import com.jipsa.balearn.common.dto.File
import com.jipsa.balearn.domain.team_user.TeamUserValidator
import com.jipsa.balearn.infra.jwt.ReissueTokenGenerator
import com.jipsa.balearn.infra.jwt.JwtProperties
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import java.security.MessageDigest
import java.util.HexFormat
import com.jipsa.balearn.infra.jwt.JwtProvider
import com.jipsa.balearn.infra.jwt.JwtValidator
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserService(
    private val userAppender: UserAppender,
    private val userReader: UserReader,
    private val userUpdater: UserUpdater,
    private val userDeleter: UserDeleter,
    private val jwtGenerator: ReissueTokenGenerator,
    private val jwtProperties: JwtProperties,
    private val redis: RedisRepository,
    private val jwtProvider: JwtProvider,
    private val jwtValidator: JwtValidator,
    private val tokenAppender: TokenAppender,
    private val tokenReader: TokenReader,
    private val tokenDeleter: TokenDeleter,
    private val userImageAppender: UserImageAppender,
    private val teamUserValidator: TeamUserValidator
) {
    @Transactional
    fun appendUser(user: User) {
        userAppender.append(user)
    }

    fun readUser(userId: UserId): User {
        return userReader.read(userId)
    }

    @Transactional
    fun updateUser(user: User, name: String?, phoneNumber: String?, image: File?): User {
        val profileImgUrl = image?.let { userImageAppender.append(image) }
        return userUpdater.update(user, name, phoneNumber, profileImgUrl)
    }

    @Transactional
    fun deleteUser(userId: UserId) {
        teamUserValidator.isExistTeamOwner(userId)
        userDeleter.delete(userId)
    }

    @Transactional
    fun deleteUser(user: User) {
        teamUserValidator.isExistTeamOwner(user.id)
        userDeleter.delete(user)
    }

    fun reissueToken(request: HttpServletRequest, response: HttpServletResponse): ReissueToken {
        val presented = tokenReader.read(request)
        val id = jwtProvider.getUserIdFromToken(presented.value)
        val result = redis.withReissueLock(id) { owner ->
            if (presented.login) {
                jwtValidator.validateLoginToken(presented.value)
            } else {
                jwtValidator.validateReissueToken(presented.value, false)
                val current = redis.getValue(redis.generateRefreshTokenKey(id))
                    ?: throw CustomJwtException.JwtNotValidateException
                if (current != presented.value) {
                    return@withReissueLock replay(id, presented.value, current)
                }
            }

            userReader.read(id)
            val access = jwtGenerator.access(id)
            val refresh = jwtGenerator.refresh(id)
            val expiresAt = System.currentTimeMillis() + jwtProvider.getExpiration(access)
            val grace = if (presented.login) null else RedisRepository.Grace(
                hash(presented.value), access, refresh, expiresAt
            )
            redis.rotateToken(id, owner, presented.value, refresh, jwtProperties.refreshTokenValidity, grace)
            ReissueToken(access, refresh, (expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
        }
        tokenAppender.setRefreshCookie(response, result.refreshToken)
        if (presented.login) tokenDeleter.clearLoginCookie(response)
        return result
    }

    private fun hash(token: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

    private fun replay(id: UserId, previous: String, current: String): ReissueToken {
        val grace = redis.readGrace(id) ?: throw CustomJwtException.JwtNotValidateException
        val remaining = grace.accessExpiresAt - System.currentTimeMillis()
        if (grace.previousTokenHash != hash(previous) || grace.refreshToken != current || remaining <= 0) {
            throw CustomJwtException.JwtNotValidateException
        }
        return ReissueToken(grace.accessToken, grace.refreshToken, remaining)
    }

    fun logoutUser(response: HttpServletResponse, request: HttpServletRequest, userId: UserId) {
        val accessToken = jwtValidator.resolveToken(request) ?: throw CustomJwtException.JwtNotFountException
        jwtValidator.validateAccessToken(accessToken)
        tokenAppender.appendBlackListToken(response, userId, accessToken, jwtProvider.getExpiration(accessToken))
        tokenDeleter.deleteSession(response, userId)
    }
}
