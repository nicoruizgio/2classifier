package com.screen.classifier.ui

import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.forCode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object SessionFormatters {

    private val dateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm:ss", Locale.getDefault())

    fun formatTimestamp(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dateTimeFormatter)
    }

    fun formatDuration(durationMillis: Long): String {
        val safeMillis = durationMillis.coerceAtLeast(0L)
        val totalSeconds = safeMillis / 1_000L
        if (totalSeconds == 0L) {
            return if (safeMillis > 0L) "< 1s" else "0s"
        }
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L

        return buildString {
            if (hours > 0L) append("${hours}h ")
            if (minutes > 0L || hours > 0L) append("${minutes}m ")
            append("${seconds}s")
        }.trim()
    }

    fun formatProbability(probability: Float): String = String.format(Locale.US, "%.2f", probability)

    /** A predicted class as "political (code: 1) · 0.93", without the probability when there is none. */
    fun formatPrediction(label: String, code: String?, classProbabilities: List<ClassProbability>): String =
        buildString {
            append(label)
            if (!code.isNullOrBlank()) append(" (code: $code)")
            classProbabilities.forCode(code)?.let { append(" · ${formatProbability(it)}") }
        }

    fun formatFileSize(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return when {
            safeBytes < 1_024L -> "$safeBytes B"
            safeBytes < 1_024L * 1_024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1_024.0)
            else -> String.format(Locale.US, "%.2f MB", safeBytes / (1_024.0 * 1_024.0))
        }
    }
}
