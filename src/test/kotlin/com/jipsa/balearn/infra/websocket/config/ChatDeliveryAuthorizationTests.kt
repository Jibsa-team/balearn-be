package com.jipsa.balearn.infra.websocket.config

import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserRepository
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.GenericMessage
import org.springframework.messaging.support.MessageBuilder
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChatDeliveryAuthorizationTests {
    private val memberships = mock(TeamUserRepository::class.java)
    private val team = TeamId(7)
    private val formerMember = UserId(11)
    private val activeMember = UserId(12)
    private val chatDestination = "/sub/api/chat/${team.value}"

    @Test
    fun `existing subscriptions follow current membership on each broker node`() {
        `when`(memberships.existsByTeamIdAndUserId(team, formerMember)).thenReturn(true)
        `when`(memberships.existsByTeamIdAndUserId(team, activeMember)).thenReturn(true)

        Node().use { blue ->
            Node().use { green ->
                for (node in listOf(blue, green)) {
                    node.subscribe("former-member", formerMember)
                    node.subscribe("active-member", activeMember)
                    node.publish()
                    assertEquals(listOf("active-member", "former-member"), node.delivered.sorted())
                    node.delivered.clear()
                }

                `when`(memberships.existsByTeamIdAndUserId(team, formerMember)).thenReturn(false)

                for (node in listOf(blue, green)) {
                    node.publish()
                    assertEquals(listOf("active-member"), node.delivered)
                }
            }
        }
    }

    @Test
    fun `disconnect removes the recipient identity even if a subscription remains registered`() {
        Node().use { node ->
            node.subscribe("closed-session", activeMember)
            val disconnect = SessionDisconnectEvent(this, GenericMessage(ByteArray(0)), "closed-session", CloseStatus.NORMAL)
            node.authorization.onDisconnect(disconnect)
            node.authorization.onDisconnect(disconnect)

            node.publish()

            assertEquals(emptyList(), node.delivered)
            verifyNoInteractions(memberships)
        }
    }

    @Test
    fun `an existing session cannot be reassigned to another authenticated user`() {
        val authorization = ChatDeliveryAuthorization(memberships)
        authorization.authenticate("session", formerMember)
        authorization.authenticate("session", formerMember)

        assertFailsWith<CustomJwtException> {
            authorization.authenticate("session", activeMember)
        }
    }

    private inner class Node : AutoCloseable {
        val authorization = ChatDeliveryAuthorization(memberships)
        val delivered = mutableListOf<String>()
        private val inbound = ExecutorSubscribableChannel()
        private val outbound = ExecutorSubscribableChannel()
        private val brokerChannel = ExecutorSubscribableChannel()
        private val broker = SimpleBrokerMessageHandler(inbound, outbound, brokerChannel, listOf("/sub"))

        init {
            outbound.addInterceptor(authorization)
            outbound.subscribe { message ->
                if (SimpMessageHeaderAccessor.getMessageType(message.headers) == SimpMessageType.MESSAGE) {
                    delivered.add(requireNotNull(SimpMessageHeaderAccessor.getSessionId(message.headers)))
                }
            }
            broker.start()
        }

        fun subscribe(sessionId: String, userId: UserId) {
            authorization.authenticate(sessionId, userId)
            inbound.send(frame(SimpMessageType.CONNECT) { setSessionId(sessionId) })
            inbound.send(frame(SimpMessageType.SUBSCRIBE) {
                setSessionId(sessionId)
                setSubscriptionId("chat")
                setDestination(chatDestination)
            })
        }

        fun publish() {
            brokerChannel.send(frame(SimpMessageType.MESSAGE) { setDestination(chatDestination) })
        }

        override fun close() = broker.stop()

        private fun frame(
            type: SimpMessageType,
            initialize: SimpMessageHeaderAccessor.() -> Unit
        ): Message<ByteArray> {
            val headers = SimpMessageHeaderAccessor.create(type).apply(initialize).messageHeaders
            return MessageBuilder.createMessage(ByteArray(0), headers)
        }
    }
}
