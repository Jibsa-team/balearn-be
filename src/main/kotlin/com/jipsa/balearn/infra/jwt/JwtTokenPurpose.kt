package com.jipsa.balearn.infra.jwt

internal enum class JwtTokenPurpose(val claimValue: String) {
    ACCESS("access"),
    REFRESH("refresh"),
    LOGIN("login");

    companion object {
        const val CLAIM = "token_use"
    }
}
