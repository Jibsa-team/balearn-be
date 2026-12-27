package com.jipsa.balearn.domain.user

import com.jipsa.balearn.common.constants.BalearnConstants
import com.jipsa.balearn.common.util.CookieUtil
import com.jipsa.balearn.infra.jwt.JwtValidator
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component

@Component
class TokenReader(
    private val cookieUtil: CookieUtil,
    private val jwtValidator: JwtValidator
) {
    class PresentedToken(val value: String, val login: Boolean)

    fun read(request: HttpServletRequest): PresentedToken {
        val login = cookieUtil.getCookieValue(request, BalearnConstants.LOGIN_TOKEN)
        val token = login ?: cookieUtil.getCookieValue(request, BalearnConstants.REFRESH_TOKEN)
            ?: throw CustomJwtException.JwtNotFountException
        jwtValidator.validateReissueToken(token, login != null)
        return PresentedToken(token, login != null)
    }
}
