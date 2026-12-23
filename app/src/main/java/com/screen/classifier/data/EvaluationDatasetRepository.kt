package com.screen.classifier.data

import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.local.ClassProbabilityListCodec
import com.screen.classifier.data.local.EvaluationContentUnitLlmPredictionEntity
import com.screen.classifier.data.local.EvaluationContentUnitScoreEntity
import com.screen.classifier.data.local.EvaluationDatasetDao
import com.screen.classifier.data.local.EvaluationDatasetEntity
import com.screen.classifier.data.local.EvaluationDatasetSessionEntity
import com.screen.classifier.data.local.EvaluationLlmPredictionEntity
import com.screen.classifier.data.local.EvaluationRunEntity
import com.screen.classifier.data.local.EvaluationScoreEntity
import com.screen.classifier.data.local.EvaluationUnitEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.data.local.PromptClassListCodec
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ContentUnitGroundTruth
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationDatasetSourceType
import com.screen.classifier.domain.EvaluationLlmPrediction
import com.screen.classifier.domain.EvaluationRun
import com.screen.classifier.domain.EvaluationScore
import com.screen.classifier.domain.EvaluationUnit
import com.screen.classifier.domain.LlmParseStatus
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

    // --- Evaluation Runs ---

    fun observeRuns(datasetId: Long): Flow<List<EvaluationRun>> =
        dao.observeRunsForDataset(datasetId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getRuns(datasetId: Long): List<EvaluationRun> =
        dao.getRunsForDataset(datasetId).map { it.toDomain() }

    fun observeRun(runId: Long): Flow<EvaluationRun?> =
        dao.observeRunById(runId).map { it?.toDomain() }

    suspend fun getRun(runId: Long): EvaluationRun? =
        dao.getRunById(runId)?.toDomain()

    suspend fun getLatestRun(datasetId: Long): EvaluationRun? =
        dao.getLatestRunForDataset(datasetId)?.toDomain()

    fun observeLatestRun(datasetId: Long): Flow<EvaluationRun?> =
        dao.observeLatestRunForDataset(datasetId).map { it?.toDomain() }

    suspend fun getScoresForRun(runId: Long): List<EvaluationScore> =
        dao.getScoresForRun(runId).map { it.toDomain() }

    fun observeScoresForRun(runId: Long): Flow<List<EvaluationScore>> =
        dao.observeScoresForRun(runId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getSessionDatasetScoresForRun(runId: Long): List<EvaluationScore> =
        dao.getContentUnitScoresForRun(runId).map { it.toDomain() }

    fun observeSessionDatasetScoresForRun(runId: Long): Flow<List<EvaluationScore>> =
        dao.observeContentUnitScoresForRun(runId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getLlmPredictionsForRun(runId: Long): List<EvaluationLlmPrediction> =
        dao.getLlmPredictionsForRun(runId).map { it.toDomain() }

    fun observeLlmPredictionsForRun(runId: Long): Flow<List<EvaluationLlmPrediction>> =
        dao.observeLlmPredictionsForRun(runId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getSessionLlmPredictionsForRun(runId: Long): List<EvaluationLlmPrediction> =
        dao.getContentUnitLlmPredictionsForRun(runId).map { it.toDomain() }

    fun observeSessionLlmPredictionsForRun(runId: Long): Flow<List<EvaluationLlmPrediction>> =
        dao.observeContentUnitLlmPredictionsForRun(runId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun createOnnxRun(
        datasetId: Long,
        modelName: String = DEFAULT_ONNX_MODEL_NAME,
        candidateLabels: List<String>,
        hypothesisTemplate: String,
        totalUnits: Int,
        status: EvaluationClassificationStatus = EvaluationClassificationStatus.RUNNING,
        createdAtMillis: Long = clock.nowMillis(),
    ): Long {
        val runId = dao.insertRun(
            EvaluationRunEntity(
                datasetId = datasetId,
                backendType = ClassifierBackendType.ONNX.name,
                modelName = modelName.trim().ifEmpty { DEFAULT_ONNX_MODEL_NAME },
                candidateLabels = LabelListCodec.encode(candidateLabels),
                hypothesisTemplate = hypothesisTemplate.trim().ifEmpty {
                    ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE
                },
                promptId = null,
                promptName = null,
                promptInstructions = null,
                promptClassesEncoded = "",
                negativeClassLabel = null,
                status = status.name,
                processedUnits = 0,
                totalUnits = totalUnits.coerceAtLeast(0),
                createdAtMillis = createdAtMillis,
                completedAtMillis = null,
                lastError = null,
            ),
        )
        dao.updateClassificationState(
            datasetId = datasetId,
            status = status.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = null,
            lastError = null,
        )
        return runId
    }

    suspend fun createLlmRun(
        datasetId: Long,
        modelName: String,
        prompt: ClassificationPrompt,
        totalUnits: Int,
        status: EvaluationClassificationStatus = EvaluationClassificationStatus.RUNNING,
        createdAtMillis: Long = clock.nowMillis(),
    ): Long = createLlmRun(
        datasetId = datasetId,
        modelName = modelName,
        promptId = prompt.id.takeIf { it > 0L },
        promptName = prompt.name,
        promptInstructions = prompt.instructions,
        promptClasses = prompt.classes,
        negativeClassLabel = prompt.negativeClassLabel,
        totalUnits = totalUnits,
        status = status,
        createdAtMillis = createdAtMillis,
    )

    suspend fun createLlmRun(
        datasetId: Long,
        modelName: String,
        promptId: Long?,
        promptName: String,
        promptInstructions: String,
        promptClasses: List<ClassificationPromptClass>,
        negativeClassLabel: String?,
        totalUnits: Int,
        status: EvaluationClassificationStatus = EvaluationClassificationStatus.RUNNING,
        createdAtMillis: Long = clock.nowMillis(),
    ): Long {
        val runId = dao.insertRun(
            EvaluationRunEntity(
                datasetId = datasetId,
                backendType = ClassifierBackendType.LOCAL_LLM.name,
                modelName = modelName.trim().ifEmpty { DEFAULT_LLM_MODEL_NAME },
                candidateLabels = LabelListCodec.encode(promptClasses.map { it.label }),
                hypothesisTemplate = null,
                promptId = promptId,
                promptName = promptName.trim(),
                promptInstructions = promptInstructions.trim(),
                promptClassesEncoded = PromptClassListCodec.encode(promptClasses),
                negativeClassLabel = negativeClassLabel?.trim()?.takeIf { it.isNotEmpty() },
                status = status.name,
                processedUnits = 0,
                totalUnits = totalUnits.coerceAtLeast(0),
                createdAtMillis = createdAtMillis,
                completedAtMillis = null,
                lastError = null,
            ),
        )
        dao.updateClassificationState(
            datasetId = datasetId,
            status = status.name,
            classifiedUnitCount = 0,
            classifiedAtMillis = null,
            lastError = null,
        )
        return runId
    }

    suspend fun recordRunUnitScores(
        runId: Long,
        datasetId: Long,
        unitId: Long,
        scores: List<LabelScore>,
        processedUnits: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            EvaluationScoreEntity(
                runId = runId,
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
        dao.updateRunProcessedUnits(runId = runId, processedUnits = processedUnits)
        dao.updateClassifiedUnitCount(datasetId = datasetId, classifiedUnitCount = processedUnits)
    }

    suspend fun recordRunSessionUnitScores(
        runId: Long,
        datasetId: Long,
        contentUnitId: Long,
        scores: List<LabelScore>,
        processedUnits: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            EvaluationContentUnitScoreEntity(
                runId = runId,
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
        dao.updateRunProcessedUnits(runId = runId, processedUnits = processedUnits)
        dao.updateClassifiedUnitCount(datasetId = datasetId, classifiedUnitCount = processedUnits)
    }

    suspend fun recordRunLlmPrediction(
        runId: Long,
        datasetId: Long,
        unitId: Long,
        predictedCode: String?,
        predictedLabel: String?,
        rawOutput: String,
        parseStatus: LlmParseStatus,
        processedUnits: Int,
        scoredAtMillis: Long = clock.nowMillis(),
        classProbabilities: List<ClassProbability> = emptyList(),
    ) {
        dao.upsertLlmPrediction(
            EvaluationLlmPredictionEntity(
                runId = runId,
                datasetId = datasetId,
                unitId = unitId,
                predictedCode = predictedCode,
                predictedLabel = predictedLabel,
                rawOutput = rawOutput,
                parseStatus = parseStatus.name,
                scoredAtMillis = scoredAtMillis,
                classProbabilities = ClassProbabilityListCodec.encode(classProbabilities),
            ),
        )
        dao.updateRunProcessedUnits(runId = runId, processedUnits = processedUnits)
        dao.updateClassifiedUnitCount(datasetId = datasetId, classifiedUnitCount = processedUnits)
    }

    suspend fun recordRunSessionLlmPrediction(
        runId: Long,
        datasetId: Long,
        contentUnitId: Long,
        predictedCode: String?,
        predictedLabel: String?,
        rawOutput: String,
        parseStatus: LlmParseStatus,
        processedUnits: Int,
        scoredAtMillis: Long = clock.nowMillis(),
        classProbabilities: List<ClassProbability> = emptyList(),
    ) {
        dao.upsertContentUnitLlmPrediction(
            EvaluationContentUnitLlmPredictionEntity(
                runId = runId,
                datasetId = datasetId,
                contentUnitId = contentUnitId,
                predictedCode = predictedCode,
                predictedLabel = predictedLabel,
                rawOutput = rawOutput,
                parseStatus = parseStatus.name,
                scoredAtMillis = scoredAtMillis,
                classProbabilities = ClassProbabilityListCodec.encode(classProbabilities),
            ),
        )
        dao.updateRunProcessedUnits(runId = runId, processedUnits = processedUnits)
        dao.updateClassifiedUnitCount(datasetId = datasetId, classifiedUnitCount = processedUnits)
    }

    suspend fun markRunCompleted(
        runId: Long,
        datasetId: Long,
        processedUnits: Int,
        completedAtMillis: Long = clock.nowMillis(),
    ) {
        dao.updateRunState(
            runId = runId,
            status = EvaluationClassificationStatus.COMPLETED.name,
            processedUnits = processedUnits,
            completedAtMillis = completedAtMillis,
            lastError = null,
        )
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.COMPLETED.name,
            classifiedUnitCount = processedUnits,
            classifiedAtMillis = completedAtMillis,
            lastError = null,
        )
    }

    suspend fun markRunCancelled(
        runId: Long,
        datasetId: Long,
        processedUnits: Int,
    ) {
        dao.updateRunState(
            runId = runId,
            status = EvaluationClassificationStatus.CANCELLED.name,
            processedUnits = processedUnits,
            completedAtMillis = null,
            lastError = null,
        )
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.CANCELLED.name,
            classifiedUnitCount = processedUnits,
            classifiedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun markRunFailed(
        runId: Long,
        datasetId: Long,
        processedUnits: Int,
        errorMessage: String,
    ) {
        dao.updateRunState(
            runId = runId,
            status = EvaluationClassificationStatus.FAILED.name,
            processedUnits = processedUnits,
            completedAtMillis = null,
            lastError = errorMessage,
        )
        dao.updateClassificationState(
            datasetId = datasetId,
            status = EvaluationClassificationStatus.FAILED.name,
            classifiedUnitCount = processedUnits,
            classifiedAtMillis = null,
            lastError = errorMessage,
        )
    }

    suspend fun deleteRun(runId: Long) {
        val existing = dao.getRunById(runId) ?: return
        val isLatestEvaluation = getLatestRun(existing.datasetId)?.let { latest ->
            latest.id == runId && getDataset(existing.datasetId)?.hasStatusOf(latest) == true
        } == true
        dao.deleteRunById(runId)
        // Otherwise the dataset's status belongs to another run, or to an evaluation without one.
        if (!isLatestEvaluation) return
        val latestRemaining = dao.getLatestRunForDataset(existing.datasetId)
        if (latestRemaining != null) {
            dao.updateClassificationState(
                datasetId = existing.datasetId,
                status = latestRemaining.status,
                classifiedUnitCount = latestRemaining.processedUnits,
                classifiedAtMillis = latestRemaining.completedAtMillis,
                lastError = latestRemaining.lastError,
            )
        } else {
            dao.updateClassificationState(
                datasetId = existing.datasetId,
                status = EvaluationClassificationStatus.NOT_CLASSIFIED.name,
                classifiedUnitCount = 0,
                classifiedAtMillis = null,
                lastError = null,
            )
        }
    }

    // --- Dataset-level compatibility methods (backed by latest ONNX Evaluation Run) ---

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

    /**
     * Prepares a dataset for a new job, which never resumes an earlier Evaluation Run. Any run still
     * in progress, such as one interrupted by the app dying, is cancelled with its progress kept.
     */
    suspend fun markQueued(datasetId: Long) {
        dao.cancelRunsInProgressAndQueueDataset(datasetId)
    }

    /**
     * Cancels runs left in progress, as [markQueued] does, when a job's worker starts. Only a RUNNING
     * dataset returns to QUEUED, so a cancel that lands just before the worker starts is kept.
     */
    suspend fun markWorkerStarted(datasetId: Long) {
        dao.cancelRunsInProgressAndRequeueRunningDataset(datasetId)
    }

    suspend fun beginClassificationRun(
        datasetId: Long,
        modelName: String = DEFAULT_ONNX_MODEL_NAME,
        hypothesisTemplateOverride: String? = null,
    ): Long {
        val dataset = dao.getDatasetWithUnitCount(datasetId)?.toDomain()
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")
        val template = hypothesisTemplateOverride
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: dataset.hypothesisTemplate
        return createOnnxRun(
            datasetId = datasetId,
            modelName = modelName,
            candidateLabels = dataset.candidateLabels,
            hypothesisTemplate = template,
            totalUnits = dataset.unitCount,
            status = EvaluationClassificationStatus.RUNNING,
            createdAtMillis = clock.nowMillis(),
        )
    }

    suspend fun recordUnitScores(
        datasetId: Long,
        unitId: Long,
        scores: List<LabelScore>,
        completedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val runId = resolveOrCreateActiveOnnxRunId(datasetId)
        recordRunUnitScores(
            runId = runId,
            datasetId = datasetId,
            unitId = unitId,
            scores = scores,
            processedUnits = completedUnitsCount,
            scoredAtMillis = scoredAtMillis,
        )
    }

    suspend fun recordSessionUnitScores(
        datasetId: Long,
        contentUnitId: Long,
        scores: List<LabelScore>,
        completedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val runId = resolveOrCreateActiveOnnxRunId(datasetId)
        recordRunSessionUnitScores(
            runId = runId,
            datasetId = datasetId,
            contentUnitId = contentUnitId,
            scores = scores,
            processedUnits = completedUnitsCount,
            scoredAtMillis = scoredAtMillis,
        )
    }

    suspend fun markCompleted(
        datasetId: Long,
        classifiedUnitCount: Int,
        completedAtMillis: Long = clock.nowMillis(),
    ) {
        val latest = dao.getLatestRunForDataset(datasetId)
        if (latest != null) {
            markRunCompleted(
                runId = latest.id,
                datasetId = datasetId,
                processedUnits = classifiedUnitCount,
                completedAtMillis = completedAtMillis,
            )
        } else {
            dao.updateClassificationState(
                datasetId = datasetId,
                status = EvaluationClassificationStatus.COMPLETED.name,
                classifiedUnitCount = classifiedUnitCount,
                classifiedAtMillis = completedAtMillis,
                lastError = null,
            )
        }
    }

    suspend fun markCancelled(
        datasetId: Long,
        classifiedUnitCount: Int,
    ) {
        val activeRun = getLatestRunInProgress(datasetId)
        if (activeRun != null) {
            markRunCancelled(
                runId = activeRun.id,
                datasetId = datasetId,
                processedUnits = classifiedUnitCount,
            )
        } else {
            dao.updateClassificationState(
                datasetId = datasetId,
                status = EvaluationClassificationStatus.CANCELLED.name,
                classifiedUnitCount = classifiedUnitCount,
                classifiedAtMillis = null,
                lastError = null,
            )
        }
    }

    suspend fun markFailed(
        datasetId: Long,
        classifiedUnitCount: Int,
        errorMessage: String,
    ) {
        val activeRun = getLatestRunInProgress(datasetId)
        if (activeRun != null) {
            markRunFailed(
                runId = activeRun.id,
                datasetId = datasetId,
                processedUnits = classifiedUnitCount,
                errorMessage = errorMessage,
            )
        } else {
            dao.updateClassificationState(
                datasetId = datasetId,
                status = EvaluationClassificationStatus.FAILED.name,
                classifiedUnitCount = classifiedUnitCount,
                classifiedAtMillis = null,
                lastError = errorMessage,
            )
        }
    }

    suspend fun deleteDataset(datasetId: Long) {
        dao.deleteDatasetById(datasetId)
    }

    /**
     * A queued dataset has no Evaluation Run until its worker starts one, so its latest run may be
     * an earlier, finished run that must not be changed.
     */
    private suspend fun getLatestRunInProgress(datasetId: Long): EvaluationRun? =
        getLatestRun(datasetId)?.takeIf { it.status.isInProgress }

    private suspend fun resolveOrCreateActiveOnnxRunId(datasetId: Long): Long {
        val existing = dao.getLatestOnnxRunForDataset(datasetId)
        if (existing != null) return existing.id
        return beginClassificationRun(datasetId)
    }

    companion object {
        const val DEFAULT_ONNX_MODEL_NAME = "ONNX"
        const val DEFAULT_LLM_MODEL_NAME = "Local LLM"
    }
}
