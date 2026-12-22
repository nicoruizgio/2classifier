package com.screen.classifier.data

import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.local.EvaluationContentUnitScoreEntity
import com.screen.classifier.data.local.EvaluationDatasetDao
import com.screen.classifier.data.local.EvaluationDatasetEntity
import com.screen.classifier.data.local.EvaluationDatasetSessionEntity
import com.screen.classifier.data.local.EvaluationScoreEntity
import com.screen.classifier.data.local.EvaluationUnitEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ContentUnitGroundTruth
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationDatasetSourceType
import com.screen.classifier.domain.EvaluationScore
import com.screen.classifier.domain.EvaluationUnit
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.SystemClock
import com.screen.classifier.evaluation.ParsedEvaluationDataset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class EvaluationDatasetRepository(
    private val dao: EvaluationDatasetDao,
    private val clock: Clock = SystemClock,
) {

    fun observeDatasets(): Flow<List<EvaluationDataset>> =
        dao.observeDatasetsWithUnitCount().map { list ->
            list.map { it.toDomain() }
        }

    fun observeDataset(datasetId: Long): Flow<EvaluationDataset?> =
        dao.observeDatasetWithUnitCount(datasetId).map { it?.toDomain() }

    suspend fun getDataset(datasetId: Long): EvaluationDataset? =
        dao.getDatasetWithUnitCount(datasetId)?.toDomain()

    fun observeDatasetSessionIds(datasetId: Long): Flow<List<Long>> =
        dao.observeSessionIdsForDataset(datasetId)

    suspend fun getDatasetSessionIds(datasetId: Long): List<Long> =
        dao.getSessionIdsForDataset(datasetId)

    suspend fun getUnits(datasetId: Long): List<EvaluationUnit> =
        dao.getUnitsForDataset(datasetId).map { it.toDomain() }

    fun observeUnits(datasetId: Long): Flow<List<EvaluationUnit>> =
        dao.observeUnitsForDataset(datasetId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getScores(datasetId: Long): List<EvaluationScore> =
        dao.getScoresForDataset(datasetId).map { it.toDomain() }

    fun observeScores(datasetId: Long): Flow<List<EvaluationScore>> =
        dao.observeScoresForDataset(datasetId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getSessionDatasetScores(datasetId: Long): List<EvaluationScore> =
        dao.getContentUnitScoresForDataset(datasetId).map { it.toDomain() }

    fun observeSessionDatasetScores(datasetId: Long): Flow<List<EvaluationScore>> =
        dao.observeContentUnitScoresForDataset(datasetId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getSessionContentUnits(datasetId: Long): List<ContentUnit> =
        dao.getSessionContentUnitsForDataset(datasetId).map { it.toDomain() }

    fun observeSessionContentUnits(datasetId: Long): Flow<List<ContentUnit>> =
        dao.observeSessionContentUnitsForDataset(datasetId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getSessionGroundTruth(datasetId: Long): Map<Long, ContentUnitGroundTruth> =
        dao.getSessionGroundTruthForDataset(datasetId).associate { entity ->
            entity.contentUnitId to entity.toDomain()
        }

    fun observeSessionGroundTruth(datasetId: Long): Flow<Map<Long, ContentUnitGroundTruth>> =
        dao.observeSessionGroundTruthForDataset(datasetId).map { list ->
            list.associate { entity -> entity.contentUnitId to entity.toDomain() }
        }

    suspend fun updateCandidateLabels(
        datasetId: Long,
        candidateLabels: List<String>,
    ) {
        val cleaned = GroundTruthRepository.canonicalizeLabels(candidateLabels)
        require(cleaned.isNotEmpty()) {
            "Enter at least one candidate label."
        }
        dao.updateCandidateLabels(
            datasetId = datasetId,
            candidateLabels = LabelListCodec.encode(cleaned),
        )
    }

    suspend fun setCsvUnitGroundTruth(
        unitId: Long,
        labels: List<String>,
    ) {
        val cleaned = GroundTruthRepository.canonicalizeLabels(labels)
        dao.updateEvaluationUnitGroundTruth(
            unitId = unitId,
            groundTruthLabels = LabelListCodec.encode(cleaned),
            isLabeled = true,
        )
    }

    suspend fun toggleCsvUnitGroundTruthLabel(
        unitId: Long,
        label: String,
    ) {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return
        val existing = dao.getEvaluationUnitById(unitId)?.toDomain() ?: return
        val currentLabels = if (existing.isLabeled) existing.groundTruthLabels else emptyList()
        val alreadyHas = currentLabels.any { it.equals(trimmed, ignoreCase = true) }
        val updated = if (alreadyHas) {
            currentLabels.filterNot { it.equals(trimmed, ignoreCase = true) }
        } else {
            currentLabels + trimmed
        }
        setCsvUnitGroundTruth(unitId = unitId, labels = updated)
    }

    suspend fun clearCsvUnitGroundTruth(unitId: Long) {
        dao.updateEvaluationUnitGroundTruth(
            unitId = unitId,
            groundTruthLabels = "",
            isLabeled = false,
        )
    }

    suspend fun importDataset(
        name: String,
        sourceFileName: String?,
        parsed: ParsedEvaluationDataset,
        hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    ): Long {
        val cleanName = name.trim().ifEmpty {
            sourceFileName?.substringBeforeLast('.')?.trim().orEmpty().ifEmpty { "Evaluation Dataset" }
        }
        val cleanTemplate = hypothesisTemplate.trim().ifEmpty {
            ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE
        }
        val entity = EvaluationDatasetEntity(
            name = cleanName,
            sourceFileName = sourceFileName?.trim()?.takeIf { it.isNotEmpty() },
            importedAtMillis = clock.nowMillis(),
            candidateLabels = LabelListCodec.encode(parsed.candidateLabels),
            hypothesisTemplate = cleanTemplate,
            classificationStatus = EvaluationClassificationStatus.NOT_CLASSIFIED.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = null,
            lastError = null,
            sourceType = EvaluationDatasetSourceType.CSV.name,
        )
        return dao.insertDatasetWithUnits(entity) { datasetId ->
            parsed.units.map { unit ->
                EvaluationUnitEntity(
                    datasetId = datasetId,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    groundTruthLabels = LabelListCodec.encode(unit.groundTruthLabels),
                    isLabeled = true,
                )
            }
        }
    }

    suspend fun createSessionDataset(
        name: String,
        sessionIds: List<Long>,
        candidateLabels: List<String>,
        hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    ): Long {
        val distinctSessionIds = sessionIds.distinct()
        require(distinctSessionIds.isNotEmpty()) {
            "Select at least one Session to create an Evaluation Dataset."
        }
        val cleanName = name.trim().ifEmpty { "Session Evaluation Dataset" }
        val cleanLabels = candidateLabels
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .ifEmpty { SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS }
        val cleanTemplate = hypothesisTemplate.trim().ifEmpty {
            ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE
        }
        val now = clock.nowMillis()
        val entity = EvaluationDatasetEntity(
            name = cleanName,
            sourceFileName = null,
            importedAtMillis = now,
            candidateLabels = LabelListCodec.encode(cleanLabels),
            hypothesisTemplate = cleanTemplate,
            classificationStatus = EvaluationClassificationStatus.NOT_CLASSIFIED.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = null,
            lastError = null,
            sourceType = EvaluationDatasetSourceType.SESSIONS.name,
        )
        return dao.insertSessionDatasetWithLinks(entity) { datasetId ->
            distinctSessionIds.map { sessionId ->
                EvaluationDatasetSessionEntity(
                    datasetId = datasetId,
                    sessionId = sessionId,
                    addedAtMillis = now,
                )
            }
        }
    }

    suspend fun updateDatasetSessions(
        datasetId: Long,
        sessionIds: List<Long>,
    ) {
        val now = clock.nowMillis()
        val links = sessionIds.distinct().map { sessionId ->
            EvaluationDatasetSessionEntity(
                datasetId = datasetId,
                sessionId = sessionId,
                addedAtMillis = now,
            )
        }
        dao.replaceDatasetSessions(datasetId, links)
    }

    suspend fun markQueued(datasetId: Long) {
        val existing = dao.getDatasetWithUnitCount(datasetId) ?: return
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.QUEUED.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = existing.classifiedAtMillis,
            lastError = null,
        )
    }

    suspend fun beginClassificationRun(datasetId: Long) {
        dao.deleteScoresForDataset(datasetId)
        dao.deleteContentUnitScoresForDataset(datasetId)
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.RUNNING.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun recordUnitScores(
        datasetId: Long,
        unitId: Long,
        scores: List<LabelScore>,
        completedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            EvaluationScoreEntity(
                datasetId = datasetId,
                unitId = unitId,
                label = score.label,
                probability = score.probability,
                scoredAtMillis = scoredAtMillis,
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertScores(entities)
        }
        dao.updateClassifiedUnitCount(
            datasetId = datasetId,
            classifiedUnitCount = completedUnitsCount,
        )
    }

    suspend fun recordSessionUnitScores(
        datasetId: Long,
        contentUnitId: Long,
        scores: List<LabelScore>,
        completedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            EvaluationContentUnitScoreEntity(
                datasetId = datasetId,
                contentUnitId = contentUnitId,
                label = score.label,
                probability = score.probability,
                scoredAtMillis = scoredAtMillis,
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertContentUnitScores(entities)
        }
        dao.updateClassifiedUnitCount(
            datasetId = datasetId,
            classifiedUnitCount = completedUnitsCount,
        )
    }

    suspend fun markCompleted(
        datasetId: Long,
        classifiedUnitCount: Int,
        completedAtMillis: Long = clock.nowMillis(),
    ) {
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.COMPLETED.name,
            classifiedUnitCount = classifiedUnitCount,
            classifiedAtMillis = completedAtMillis,
            lastError = null,
        )
    }

    suspend fun markCancelled(
        datasetId: Long,
        classifiedUnitCount: Int,
    ) {
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.CANCELLED.name,
            classifiedUnitCount = classifiedUnitCount,
            classifiedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun markFailed(
        datasetId: Long,
        classifiedUnitCount: Int,
        errorMessage: String,
    ) {
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.FAILED.name,
            classifiedUnitCount = classifiedUnitCount,
            classifiedAtMillis = null,
            lastError = errorMessage,
        )
    }

    suspend fun deleteDataset(datasetId: Long) {
        dao.deleteDatasetById(datasetId)
    }
}
