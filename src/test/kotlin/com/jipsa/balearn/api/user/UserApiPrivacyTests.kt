package com.jipsa.balearn.api.user

import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.domain.user.UserProfile
import com.jipsa.balearn.domain.user.UserProvider
import com.jipsa.balearn.domain.user.UserService
import com.jipsa.balearn.domain.user.exception.CustomUserException
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UserApiPrivacyTests {
    private val userService = mock(UserService::class.java)
    private val api = UserApi(userService)
    private val user = User(
        UserId(1),
        UserProfile("Member", "member@example.test", "010-0000-0000"),
        UserProvider(AuthProvider.KAKAO, "member")
    )

    @Test
    fun `a user can still read their own contact details by either route`() {
        `when`(userService.readUser(user.id)).thenReturn(user)

        val profile = api.getUser(user.id.value, user).result

        assertEquals(api.me(user).result, profile)
        assertEquals(user.userProfile.email, profile?.email)
        assertEquals(user.userProfile.phoneNumber, profile?.phoneNumber)
    }

    @Test
    fun `a different user's profile is unavailable`() {
        assertFailsWith<CustomUserException.UserNotFoundException> {
            api.getUser(2, user)
        }
        verifyNoInteractions(userService)
    }
}
