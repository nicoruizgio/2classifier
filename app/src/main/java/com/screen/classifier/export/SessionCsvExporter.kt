package com.screen.classifier.export

import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.domain.ContentUnit
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SessionUnitExportMetadata(
    val predictedLabels: List<String> = emptyList(),
    val labelScores: Map<String, Float> = emptyMap(),
    val groundTruthLabels: List<String> = emptyList(),
)

/**
 * Exports captured Content Units for a single Session or across all Sessions
 * to RFC-4180 compliant UTF-8 CSV.
 */
class SessionCsvExporter(
    private val contentUnitRepository: ContentUnitRepository,
) {

    suspend fun exportSessionCsv(
        sessionId: Long,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata> = emptyMap(),
    ): String {
        val units = contentUnitRepository.getContentUnitsForSession(sessionId)
        return formatUnits(units, metadataByUnitId)
    }

    suspend fun exportAllSessionsCsv(
        metadataByUnitId: Map<Long, SessionUnitExportMetadata> = emptyMap(),
    ): String {
        val units = contentUnitRepository.getAllContentUnits()
        return formatUnits(units, metadataByUnitId)
    }

    suspend fun writeSessionCsv(
        sessionId: Long,
        outputStream: OutputStream,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata> = emptyMap(),
    ): Int {
        val units = contentUnitRepository.getContentUnitsForSession(sessionId)
        val csv = formatUnits(units, metadataByUnitId)
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    suspend fun writeAllSessionsCsv(
        outputStream: OutputStream,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata> = emptyMap(),
    ): Int {
        val units = contentUnitRepository.getAllContentUnits()
        val csv = formatUnits(units, metadataByUnitId)
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    companion object {
        val COLUMNS: List<String> = listOf(
            "unit_id",
            "session_id",
            "content_type",
            "author_handle",
            "is_sponsored",
            "captured_at",
            "text",
            "predicted_labels",
            "scores",
            "ground_truth_labels",
        )

        private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

        fun defaultSessionFileName(
            sessionId: Long,
            timestampMillis: Long = System.currentTimeMillis(),
        ): String {
            val stamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMillis))
            return "session_${sessionId}_$stamp.csv"
        }

        fun defaultAllSessionsFileName(
            timestampMillis: Long = System.currentTimeMillis(),
        ): String {
            val stamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMillis))
            return "all_sessions_$stamp.csv"
        }

        fun formatUnits(
            units: List<ContentUnit>,
            metadataByUnitId: Map<Long, SessionUnitExportMetadata> = emptyMap(),
        ): String {
            val sb = StringBuilder()
            sb.append(COLUMNS.joinToString(","))
            sb.append('\n')

            for (unit in units) {
                val meta = metadataByUnitId[unit.id]
                val predicted = meta?.predictedLabels.orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(";")
                val scores = meta?.labelScores.orEmpty()
                    .entries
                    .sortedBy { it.key }
                    .joinToString(";") { (label, prob) ->
                        String.format(Locale.US, "%s=%.4f", label, prob)
                    }
                val groundTruth = meta?.groundTruthLabels.orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(";")

                val row = listOf(
                    unit.id.toString(),
                    unit.sessionId.toString(),
                    unit.contentType.name,
                    unit.authorHandle.orEmpty(),
                    unit.isSponsored.toString(),
                    Instant.ofEpochMilli(unit.capturedAtMillis).toString(),
                    unit.text,
                    predicted,
                    scores,
                    groundTruth,
                )

                sb.append(row.joinToString(",") { escapeCsvField(it) })
                sb.append('\n')
            }

            return sb.toString()
        }

        fun escapeCsvField(value: String): String {
            val needsQuoting = value.indexOfAny(charArrayOf(',', '"', '\n', '\r')) >= 0
            if (!needsQuoting) return value
            return buildString(value.length + 4) {
                append('"')
                for (ch in value) {
                    if (ch == '"') {
                        append("\"\"")
                    } else {
                        append(ch)
                    }
                }
                append('"')
            }
        }
    }
}
