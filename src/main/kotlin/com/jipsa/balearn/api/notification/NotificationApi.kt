package com.jipsa.balearn.api.notification

import com.jipsa.balearn.api.global.annotation.CurrentUser
import com.jipsa.balearn.common.api.ApiResponse
import com.jipsa.balearn.domain.notification.NotificationPreferences
import com.jipsa.balearn.domain.notification.NotificationService
import com.jipsa.balearn.domain.user.User
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/notifications")
class NotificationApi(private val notifications: NotificationService) {
    data class ChatRead(val messageId: String)
    data class UnreadCount(val count: Long)

    @GetMapping
    fun list(
        @CurrentUser user: User,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "false") unreadOnly: Boolean
    ) = ApiResponse.success(notifications.inbox(user.id.value, page, unreadOnly))

    @GetMapping("/unread-count")
    fun unread(@CurrentUser user: User) = ApiResponse.success(UnreadCount(notifications.unreadCount(user.id.value)))

    @PutMapping("/{id}/read")
    fun markRead(@CurrentUser user: User, @PathVariable id: Long): ApiResponse<Unit> {
        notifications.markRead(user.id.value, id)
        return ApiResponse.success()
    }

    @PutMapping("/read-all")
    fun markAllRead(@CurrentUser user: User): ApiResponse<Unit> {
        notifications.markAllRead(user.id.value)
        return ApiResponse.success()
    }

    @PutMapping("/chat/{teamId}/read")
    fun markChatRead(@CurrentUser user: User, @PathVariable teamId: Long, @RequestBody request: ChatRead): ApiResponse<Unit> {
        notifications.markChatRead(user.id.value, teamId, request.messageId)
        return ApiResponse.success()
    }

    @GetMapping("/preferences/{teamId}")
    fun preferences(@CurrentUser user: User, @PathVariable teamId: Long) =
        ApiResponse.success(notifications.preferences(user.id.value, teamId))

    @PutMapping("/preferences/{teamId}")
    fun savePreferences(@CurrentUser user: User, @PathVariable teamId: Long, @RequestBody prefs: NotificationPreferences) =
        ApiResponse.success(notifications.savePreferences(user.id.value, teamId, prefs))
}
