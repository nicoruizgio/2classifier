package com.screen.classifier.domain

/**
 * A continuous period during which Instagram is in the foreground on the device,
 * starting immediately when Instagram opens or enters the foreground and ending
 * immediately when it closes or moves to the background (zero grace period).
 */
data class Session(
    val id: Long,
    val startedAtMillis: Long,
    val endedAtMillis: Long?,
    val contentUnitCount: Int = 0,
) {
    val isActive: Boolean
        get() = endedAtMillis == null

    fun durationMillis(nowMillis: Long): Long {
        val end = endedAtMillis ?: nowMillis
        return (end - startedAtMillis).coerceAtLeast(0L)
    }
}
