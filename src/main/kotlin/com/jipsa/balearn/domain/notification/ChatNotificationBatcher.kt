package com.jipsa.balearn.domain.notification

import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

internal data class ChatAlert(val actor: Long, val id: String, val sentAt: LocalDateTime)

/**
 * Only the latest chat from somebody else is visible in each member's inbox.
 * Coalesce requests waiting on the previous write, without delaying an idle room.
 * Every caller waits outside a DB transaction until its own group has committed.
 */
internal class ChatNotificationBatcher(
    private val write: (Long, ChatAlert, ChatAlert?) -> Unit
) {
    private class Batch {
        val alerts = mutableListOf<ChatAlert>()
        val done = CompletableFuture<Unit>()
    }

    private val pending = ConcurrentHashMap<Long, Batch>()
    private val lanes = Array(128) { Any() }
    private val newest = compareBy<ChatAlert>({ it.sentAt }, { it.id })

    fun submit(team: Long, alert: ChatAlert) {
        var leader = false
        val batch = pending.compute(team) { _, current ->
            val group = current ?: Batch().also { leader = true }
            group.alerts.add(alert)
            group
        }!!
        if (leader) {
            synchronized(lanes[Math.floorMod(team, lanes.size.toLong()).toInt()]) {
                // Removal and compute are atomic for this team. New arrivals form the next batch.
                pending.remove(team, batch)
                try {
                    val latest = batch.alerts.maxWith(newest)
                    val other = batch.alerts.filter { it.actor != latest.actor }.maxWithOrNull(newest)
                    write(team, latest, other)
                    batch.done.complete(Unit)
                } catch (failure: Throwable) {
                    batch.done.completeExceptionally(failure)
                    throw failure
                }
            }
        } else {
            batch.done.join()
        }
    }
}
