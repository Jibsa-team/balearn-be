package com.jipsa.balearn.infra.jwt

import com.jipsa.balearn.common.constants.BalearnConstants
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import io.jsonwebtoken.Claims
import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.MalformedJwtException
import io.jsonwebtoken.UnsupportedJwtException
import io.jsonwebtoken.security.Keys
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.util.StringUtils
import java.util.Base64


@Component
class JwtValidator(
    private val jwtProperties: JwtProperties,
    private val jwtProvider: JwtProvider,
    private val redisRepository: RedisRepository
) {
    private val parser = Jwts.parserBuilder()
        .setSigningKey(Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtProperties.secret)))
        .build()

    fun resolveToken(request: HttpServletRequest): String? {
        val token = request.getHeader(HttpHeaders.AUTHORIZATION)

        if (StringUtils.hasText(token)) {
            if (token.startsWith(BalearnConstants.BEARER)) {
                return token.substring(7).trim { it <= ' ' }
            }
            return token
        }

        return null
    }

    fun resolveToken(token: String): String? {
        if (StringUtils.hasText(token)) {
            if (token.startsWith(BalearnConstants.BEARER)) {
                return token.substring(7).trim { it <= ' ' }
            }
            return token
        }

        return null
    }

    fun validateAccessToken(token: String) {
        validateToken(token, JwtTokenPurpose.ACCESS)
    }

    fun validateReissueToken(token: String, login: Boolean) =
        validateToken(token, if (login) JwtTokenPurpose.LOGIN else JwtTokenPurpose.REFRESH)

    private fun validateToken(token: String, purpose: JwtTokenPurpose) {
        val claims = try {
            parser.parseClaimsJws(token).body
        } catch (ex: Exception) {
            when (ex) {
                is io.jsonwebtoken.security.SecurityException,
                is MalformedJwtException -> throw CustomJwtException.JwtNotValidateException

                is ExpiredJwtException -> throw CustomJwtException.JwtExpriedException
                is UnsupportedJwtException -> throw CustomJwtException.JwtUnsupportedException
                is IllegalArgumentException -> throw CustomJwtException.JwtNotFountException
                else -> throw CustomJwtException.JwtUnknownException
            }
        }

        if (claims.expiration == null || claims.subject?.toLongOrNull() == null) {
            throw CustomJwtException.JwtNotValidateException
        }

        val tokenPurpose = if (claims.containsKey(JwtTokenPurpose.CLAIM)) {
            claims[JwtTokenPurpose.CLAIM]
        } else {
            legacyPurpose(claims)?.claimValue
        }
        if (tokenPurpose != purpose.claimValue) {
            throw CustomJwtException.JwtNotValidateException
        }
    }

    private fun legacyPurpose(claims: Claims): JwtTokenPurpose? {
        val issuedAt = claims.issuedAt ?: return null
        val expiration = claims.expiration ?: return null
        val seconds = (expiration.time - issuedAt.time) / 1000

        // JWT timestamps have second precision. Accept an unambiguous legacy lifetime
        // while both versions may issue signed tokens during the rolling deployment.
        return JwtTokenPurpose.entries.singleOrNull { purpose ->
            val validity = jwtProperties.validity(purpose)
            val wholeSeconds = validity / 1000
            seconds == wholeSeconds || (validity % 1000 != 0L && seconds == wholeSeconds + 1)
        }
    }

    fun validateRefreshToken(token: String) {
        validateToken(token, JwtTokenPurpose.REFRESH)
        val userId = jwtProvider.getUserIdFromToken(token)
        val refreshToken = redisRepository.getValue(redisRepository.generateRefreshTokenKey(userId))
            ?: throw CustomJwtException.JwtNotValidateException

        if (refreshToken != token) {
            throw CustomJwtException.JwtNotValidateException
        }
    }

    fun validateLoginToken(token: String) {
        validateToken(token, JwtTokenPurpose.LOGIN)
        val userId = jwtProvider.getUserIdFromToken(token)
        val loginToken = redisRepository.getValue(redisRepository.generateLoginTokenKey(userId))
            ?: throw CustomJwtException.JwtNotValidateException

        if (loginToken != token) {
            throw CustomJwtException.JwtNotValidateException
        }
    }

    fun isLogout(accessToken: String) {
        redisRepository.isExistValue(redisRepository.generateBlackListTokenKey(accessToken))
            .let { if (it) throw CustomJwtException.JwtLoggedOutException }
    }
}
