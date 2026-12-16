package com.jipsa.balearn.domain.notification

import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChatNotificationBatcherTests {
    private val time = LocalDateTime.of(2026, 12, 16, 9, 0)

    @Test
    fun concurrentWritesPreserveLatestIncomingMessagePerMember() {
        val latest = ConcurrentHashMap<Pair<Long, Long>, String>()
        val batcher = ChatNotificationBatcher { team, message, other ->
            for (user in 1L..3L) {
                val incoming = if (user == message.actor) other else message
                if (incoming != null) {
                    latest.merge(team to user, incoming.id) { old, new -> maxOf(old, new) }
                }
            }
        }
        val pool = Executors.newFixedThreadPool(8)
        val gate = CyclicBarrier(8)
        try {
            val tasks = (0..7).map { sender ->
                pool.submit {
                    gate.await(10, SECONDS)
                    repeat(25) { n ->
                        val team = 1L + sender % 2
                        val id = (sender * 25 + n).toString().padStart(3, '0')
                        batcher.submit(team, ChatAlert(1L + sender % 3, id, time))
                    }
                }
            }
            tasks.forEach { it.get(15, SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        for (team in 1L..2L) for (user in 1L..3L) {
            val lastSender = (7 downTo 0).first { 1L + it % 2 == team && 1L + it % 3 != user }
            assertEquals((lastSender * 25 + 24).toString().padStart(3, '0'), latest[team to user])
        }
    }

    @Test
    fun aFailedWriteDoesNotPoisonLaterBatches() {
        var calls = 0
        val batcher = ChatNotificationBatcher { _, _, _ ->
            if (++calls == 1) error("test failure")
        }
        assertFailsWith<IllegalStateException> { batcher.submit(1, ChatAlert(1, "a", time)) }
        batcher.submit(1, ChatAlert(2, "b", time))
        assertEquals(2, calls)
    }
}
