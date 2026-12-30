package com.jipsa.balearn.api.chat

import com.jipsa.balearn.api.chat.dto.ChatListResponse
import com.jipsa.balearn.api.chat.dto.ChatRequest
import com.jipsa.balearn.api.chat.dto.ChatResponse
import com.jipsa.balearn.api.global.annotation.CurrentUser
import com.jipsa.balearn.common.api.ApiResponse
import com.jipsa.balearn.domain.chat.ChatService
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.domain.user.exception.CustomUserException
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

@RestController
class ChatApi(
    private val chatService: ChatService
) {
    @MessageMapping("/api/chat/send/{teamId}")
    fun sendChatMessage(
        @Payload request: ChatRequest,
        @DestinationVariable teamId: Long,
        headerAccessor: StompHeaderAccessor
    ) {
        val sessionAttributes = headerAccessor.sessionAttributes
        val user = sessionAttributes?.get("user") as? User
            ?: throw CustomUserException.UserNotAuthenticatedException

        if (request.message.isBlank()) return
        chatService.sendChat(TeamId(teamId), request.message, user)
    }

    @PostMapping("/api/chat/{teamId}")
    fun postChat(
        @PathVariable teamId: Long,
        @RequestBody request: ChatRequest,
        @CurrentUser user: User
    ): ApiResponse<ChatResponse> {
        if (request.message.isBlank()) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val saved = chatService.sendChat(TeamId(teamId), request.message, user)
        return ApiResponse.success(ChatResponse.from(saved))
    }

    @GetMapping("/api/chat/{teamId}")
    fun getChatList(
        @PathVariable teamId: Long,
        @RequestParam size: Int?,
        @RequestParam cursor: LocalDateTime?,
        @RequestParam cursorId: String?,
        @CurrentUser user: User
    ): ApiResponse<ChatListResponse> {
        if (cursorId != null && (cursor == null || !cursorId.matches(Regex("[a-zA-Z0-9_-]{1,128}")))) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid chat cursor")
        }
        val chatList = chatService.getChatList(user, TeamId(teamId), cursor, size ?: 10, cursorId)

        return ApiResponse.success(
            ChatListResponse(
                contents = chatList.map { ChatResponse.from(it) },
                cursor = chatList.lastOrNull()?.createdAt,
                cursorId = chatList.lastOrNull()?.stableId()
            )
        )
    }
}
