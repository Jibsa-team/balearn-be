package com.jipsa.balearn.infra.jwt

import com.jipsa.balearn.domain.user.UserId
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.stereotype.Component
import java.util.Base64
import java.util.Date
import java.util.UUID
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(JwtProperties::class)
class JwtConfig

@ConfigurationProperties(prefix = "jwt")
data class JwtProperties(
    val secret: String,
    val accessTokenValidity: Long,
    val refreshTokenValidity: Long,
    val loginTokenValidity: Long,
) {
    internal fun validity(purpose: JwtTokenPurpose): Long = when (purpose) {
        JwtTokenPurpose.ACCESS -> accessTokenValidity
        JwtTokenPurpose.REFRESH -> refreshTokenValidity
        JwtTokenPurpose.LOGIN -> loginTokenValidity
    }
}

// A rotation must produce distinct JWTs even within the same NumericDate second.
@Component
class ReissueTokenGenerator(private val properties: JwtProperties) {
    private val key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(properties.secret))

    fun access(id: UserId) = issue(id, JwtTokenPurpose.ACCESS)
    fun refresh(id: UserId) = issue(id, JwtTokenPurpose.REFRESH)

    private fun issue(id: UserId, purpose: JwtTokenPurpose): String {
        val now = Date()
        return Jwts.builder()
            .setId(UUID.randomUUID().toString())
            .claim(JwtTokenPurpose.CLAIM, purpose.claimValue)
            .setSubject(id.value.toString())
            .setIssuedAt(now)
            .setExpiration(Date(now.time + properties.validity(purpose)))
            .signWith(key)
            .compact()
    }
}
