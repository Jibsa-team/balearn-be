package com.jipsa.balearn.infra.jwt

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
