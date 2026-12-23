package com.screen.classifier.coroutines

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which targets (a Session or an Evaluation Dataset) have a worker executing in this process.
 *
 * WorkManager reports work as cancelled as soon as cancellation is requested, while its worker may
 * still be stopping. A target stays active here until the worker has finished its own cleanup, and
 * is not active after the process dies.
 */
class ActiveWork {
    private val targetIdsByWorkId = ConcurrentHashMap<UUID, Long>()

    fun isActive(targetId: Long): Boolean = targetIdsByWorkId.containsValue(targetId)

    suspend fun <T> track(workId: UUID, targetId: Long, block: suspend () -> T): T {
        targetIdsByWorkId[workId] = targetId
        try {
            return block()
        } finally {
            targetIdsByWorkId.remove(workId)
        }
    }
}
