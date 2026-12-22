package com.screen.classifier.export

import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ContentUnitGroundTruth
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.ThresholdEvaluator
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SessionUnitExportMetadata(
    val predictedLabels: List<String> = emptyList(),
    val labelScores: Map<String, Float> = emptyMap(),
    val groundTruthLabels: List<String> = emptyList(),
    val hasExplicitGroundTruth: Boolean = false,
)

/**
 * Exports captured Content Units for a single Session or across all Sessions
 * to RFC-4180 compliant UTF-8 CSV.
 */
class SessionCsvExporter(
    private val contentUnitRepository: ContentUnitRepository,
    private val classificationRepository: SessionClassificationRepository? = null,
    private val groundTruthRepository: GroundTruthRepository? = null,
) {

    suspend fun exportSessionCsv(
        sessionId: Long,
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata>? = null,
    ): String {
        val units = contentUnitRepository.getContentUnitsForSession(sessionId)
        val resolvedMetadata = metadataByUnitId ?: resolveSessionMetadata(sessionId, threshold)
        return formatUnits(units, resolvedMetadata)
    }

    suspend fun exportAllSessionsCsv(
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata>? = null,
    ): String {
        val units = contentUnitRepository.getAllContentUnits()
        val resolvedMetadata = metadataByUnitId ?: resolveAllSessionsMetadata(threshold)
        return formatUnits(units, resolvedMetadata)
    }

    suspend fun writeSessionCsv(
        sessionId: Long,
        outputStream: OutputStream,
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata>? = null,
    ): Int {
        val units = contentUnitRepository.getContentUnitsForSession(sessionId)
        val resolvedMetadata = metadataByUnitId ?: resolveSessionMetadata(sessionId, threshold)
        val csv = formatUnits(units, resolvedMetadata)
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    suspend fun writeAllSessionsCsv(
        outputStream: OutputStream,
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
        metadataByUnitId: Map<Long, SessionUnitExportMetadata>? = null,
    ): Int {
        val units = contentUnitRepository.getAllContentUnits()
        val resolvedMetadata = metadataByUnitId ?: resolveAllSessionsMetadata(threshold)
        val csv = formatUnits(units, resolvedMetadata)
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    private suspend fun resolveSessionMetadata(
        sessionId: Long,
        threshold: Float,
    ): Map<Long, SessionUnitExportMetadata> {
        val scoreMeta = classificationRepository
            ?.let { ThresholdEvaluator.buildExportMetadata(it.getLatestScoresForSession(sessionId), threshold) }
            .orEmpty()
        val groundTruth = groundTruthRepository?.getForSession(sessionId).orEmpty()
        return mergeMetadata(scoreMeta, groundTruth)
    }

    private suspend fun resolveAllSessionsMetadata(
        threshold: Float,
    ): Map<Long, SessionUnitExportMetadata> {
        val scoreMeta = classificationRepository
            ?.let { ThresholdEvaluator.buildExportMetadata(it.getLatestScoresForAllSessions(), threshold) }
            .orEmpty()
        val groundTruth = groundTruthRepository?.getAll().orEmpty()
        return mergeMetadata(scoreMeta, groundTruth)
    }

    private fun mergeMetadata(
        scoreMeta: Map<Long, SessionUnitExportMetadata>,
        groundTruthByUnitId: Map<Long, ContentUnitGroundTruth>,
    ): Map<Long, SessionUnitExportMetadata> {
        if (groundTruthByUnitId.isEmpty()) return scoreMeta
        val merged = LinkedHashMap<Long, SessionUnitExportMetadata>(scoreMeta)
        groundTruthByUnitId.forEach { (unitId, gt) ->
            val existing = merged[unitId] ?: SessionUnitExportMetadata()
            merged[unitId] = existing.copy(
                groundTruthLabels = gt.labels,
                hasExplicitGroundTruth = true,
            )
        }
        return merged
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
                val cleanedGt = meta?.groundTruthLabels.orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val groundTruth = when {
                    cleanedGt.isNotEmpty() -> cleanedGt.joinToString(";")
                    meta?.hasExplicitGroundTruth == true -> "none"
                    else -> ""
                }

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
