package com.screen.classifier.data

import com.screen.classifier.data.local.ContentUnitGroundTruthDao
import com.screen.classifier.data.local.ContentUnitGroundTruthEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnitGroundTruth
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class GroundTruthImportEntry(
    val unitId: Long,
    val labels: List<String>,
)

data class GroundTruthImportSummary(
    val updatedCount: Int,
    val skippedBlankCount: Int,
    val unmatchedUnitIds: List<Long>,
)

/**
 * Manages manual and CSV-imported ground-truth annotations for captured Content Units.
 * Stored in a dedicated table completely separate from classification probability scores.
 */
class GroundTruthRepository(
    private val groundTruthDao: ContentUnitGroundTruthDao,
    private val contentUnitRepository: ContentUnitRepository,
    private val clock: Clock = SystemClock,
) {

    fun observeForSession(sessionId: Long): Flow<Map<Long, ContentUnitGroundTruth>> =
        groundTruthDao.observeBySessionId(sessionId).map { entities ->
            entities.associate { entity -> entity.contentUnitId to entity.toDomain() }
        }

    suspend fun getForSession(sessionId: Long): Map<Long, ContentUnitGroundTruth> =
        groundTruthDao.getBySessionId(sessionId).associate { it.contentUnitId to it.toDomain() }

    suspend fun getAll(): Map<Long, ContentUnitGroundTruth> =
        groundTruthDao.getAll().associate { it.contentUnitId to it.toDomain() }

    /**
     * Sets the ground-truth labels for [contentUnitId]. Passing an empty list marks the unit
     * as explicitly negative (e.g. "not political").
     */
    suspend fun setLabels(
        sessionId: Long,
        contentUnitId: Long,
        labels: List<String>,
    ) {
        val cleaned = canonicalizeLabels(labels)
        groundTruthDao.upsert(
            ContentUnitGroundTruthEntity(
                contentUnitId = contentUnitId,
                sessionId = sessionId,
                labels = LabelListCodec.encode(cleaned),
                labeledAtMillis = clock.nowMillis(),
            ),
        )
    }

    /**
     * Toggles a single [label] on [contentUnitId]. If the unit was previously unlabeled,
     * creates a ground-truth annotation containing [label]. If [label] was already present,
     * removes it (leaving an explicit negative annotation if no other labels remain).
     */
    suspend fun toggleLabel(
        sessionId: Long,
        contentUnitId: Long,
        label: String,
    ) {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return
        val existing = groundTruthDao.getByContentUnitId(contentUnitId)?.toDomain()
        val currentLabels = existing?.labels.orEmpty()
        val alreadyHas = currentLabels.any { it.equals(trimmed, ignoreCase = true) }
        val updated = if (alreadyHas) {
            currentLabels.filterNot { it.equals(trimmed, ignoreCase = true) }
        } else {
            currentLabels + trimmed
        }
        setLabels(sessionId = sessionId, contentUnitId = contentUnitId, labels = updated)
    }

    /**
     * Removes any manual ground-truth annotation for [contentUnitId], returning it to unlabeled.
     */
    suspend fun clearAnnotation(contentUnitId: Long) {
        groundTruthDao.deleteByContentUnitId(contentUnitId)
    }

    /**
     * Imports ground-truth labels matched by stable [ContentUnit.id].
     * When [sessionId] is non-null, only Content Units belonging to that Session are matched.
     */
    suspend fun importLabels(
        entries: List<GroundTruthImportEntry>,
        skippedBlankCount: Int = 0,
        sessionId: Long? = null,
    ): GroundTruthImportSummary {
        val existingUnits = if (sessionId != null) {
            contentUnitRepository.getContentUnitsForSession(sessionId)
        } else {
            contentUnitRepository.getAllContentUnits()
        }
        val sessionIdByUnitId = existingUnits.associate { it.id to it.sessionId }

        val now = clock.nowMillis()
        val toUpsert = ArrayList<ContentUnitGroundTruthEntity>()
        val unmatched = ArrayList<Long>()

        for (entry in entries) {
            val targetSessionId = sessionIdByUnitId[entry.unitId]
            if (targetSessionId == null) {
                unmatched.add(entry.unitId)
                continue
            }
            toUpsert.add(
                ContentUnitGroundTruthEntity(
                    contentUnitId = entry.unitId,
                    sessionId = targetSessionId,
                    labels = LabelListCodec.encode(canonicalizeLabels(entry.labels)),
                    labeledAtMillis = now,
                ),
            )
        }

        if (toUpsert.isNotEmpty()) {
            groundTruthDao.upsertAll(toUpsert)
        }

        return GroundTruthImportSummary(
            updatedCount = toUpsert.size,
            skippedBlankCount = skippedBlankCount,
            unmatchedUnitIds = unmatched,
        )
    }

    companion object {
        fun canonicalizeLabels(labels: List<String>): List<String> {
            val map = LinkedHashMap<String, String>()
            labels.forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty()) {
                    map.putIfAbsent(trimmed.lowercase(), trimmed)
                }
            }
            return map.values.toList()
        }
    }
}
