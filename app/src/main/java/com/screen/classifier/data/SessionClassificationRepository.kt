package com.screen.classifier.data

import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.local.ContentUnitLlmPredictionEntity
import com.screen.classifier.data.local.ContentUnitScoreEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.data.local.PromptClassListCodec
import com.screen.classifier.data.local.SessionClassificationDao
import com.screen.classifier.data.local.SessionClassificationRunEntity
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnitLlmPrediction
import com.screen.classifier.domain.ContentUnitScore
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SessionClassificationRepository(
    private val dao: SessionClassificationDao,
    private val clock: Clock = SystemClock,
) {

    fun observeLatestRun(sessionId: Long): Flow<SessionClassificationRun?> =
        dao.observeLatestRunForSession(sessionId).map { it?.toDomain() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLatestScores(sessionId: Long): Flow<List<ContentUnitScore>> =
        dao.observeLatestRunForSession(sessionId).flatMapLatest { run ->
            if (run == null) {
                flowOf(emptyList())
            } else {
                dao.observeScoresForRun(run.id).map { list -> list.map { it.toDomain() } }
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLatestLlmPredictions(sessionId: Long): Flow<List<ContentUnitLlmPrediction>> =
        dao.observeLatestRunForSession(sessionId).flatMapLatest { run ->
            if (run == null) {
                flowOf(emptyList())
            } else {
                dao.observeLlmPredictionsForRun(run.id).map { list -> list.map { it.toDomain() } }
            }
        }

    suspend fun getRun(runId: Long): SessionClassificationRun? =
        dao.getRunById(runId)?.toDomain()

    suspend fun getLatestRun(sessionId: Long): SessionClassificationRun? =
        dao.getLatestRunForSession(sessionId)?.toDomain()

    suspend fun getScoresForRun(runId: Long): List<ContentUnitScore> =
        dao.getScoresForRun(runId).map { it.toDomain() }

    suspend fun getLlmPredictionsForRun(runId: Long): List<ContentUnitLlmPrediction> =
        dao.getLlmPredictionsForRun(runId).map { it.toDomain() }

    suspend fun getLatestScoresForSession(sessionId: Long): List<ContentUnitScore> {
        val latest = dao.getLatestRunForSession(sessionId) ?: return emptyList()
        return dao.getScoresForRun(latest.id).map { it.toDomain() }
    }

    suspend fun getLatestLlmPredictionsForSession(sessionId: Long): List<ContentUnitLlmPrediction> {
        val latest = dao.getLatestRunForSession(sessionId) ?: return emptyList()
        return dao.getLlmPredictionsForRun(latest.id).map { it.toDomain() }
    }

    suspend fun getLatestScoresForAllSessions(): List<ContentUnitScore> {
        val latestRuns = dao.getLatestRunPerSession()
        if (latestRuns.isEmpty()) return emptyList()
        return dao.getScoresForRuns(latestRuns.map { it.id }).map { it.toDomain() }
    }

    suspend fun getLatestLlmPredictionsForAllSessions(): List<ContentUnitLlmPrediction> {
        val latestRuns = dao.getLatestRunPerSession()
        if (latestRuns.isEmpty()) return emptyList()
        return dao.getLlmPredictionsForRuns(latestRuns.map { it.id }).map { it.toDomain() }
    }

    suspend fun getLatestLabelsForSessions(sessionIds: Collection<Long>): List<String> {
        if (sessionIds.isEmpty()) return emptyList()
        val idSet = sessionIds.toSet()
        val latestRuns = dao.getLatestRunPerSession()
            .filter { it.sessionId in idSet }
            .sortedByDescending { it.createdAtMillis }
        val unique = LinkedHashMap<String, String>()
        latestRuns.forEach { run ->
            LabelListCodec.decode(run.labels).forEach { label ->
                val trimmed = label.trim()
                if (trimmed.isNotEmpty()) {
                    unique.putIfAbsent(trimmed.lowercase(), trimmed)
                }
            }
        }
        return unique.values.toList()
    }

    suspend fun createQueuedRun(
        sessionId: Long,
        modelName: String,
        hypothesisTemplate: String,
        labels: List<String>,
        totalUnits: Int,
    ): Long {
        val entity = SessionClassificationRunEntity(
            sessionId = sessionId,
            modelName = modelName.trim().ifEmpty { "on-device-nli" },
            hypothesisTemplate = hypothesisTemplate.trim(),
            labels = LabelListCodec.encode(labels),
            status = SessionClassificationStatus.QUEUED.name,
            processedUnits = 0,
            totalUnits = totalUnits,
            createdAtMillis = clock.nowMillis(),
            completedAtMillis = null,
            lastError = null,
            backendType = ClassifierBackendType.ONNX.name,
        )
        return dao.insertRun(entity)
    }

    suspend fun createQueuedLlmRun(
        sessionId: Long,
        modelName: String,
        prompt: ClassificationPrompt,
        totalUnits: Int,
    ): Long = createQueuedLlmRun(
        sessionId = sessionId,
        modelName = modelName,
        promptId = prompt.id.takeIf { it > 0L },
        promptName = prompt.name,
        promptInstructions = prompt.instructions,
        promptClasses = prompt.classes,
        negativeClassLabel = prompt.negativeClassLabel,
        totalUnits = totalUnits,
    )

    suspend fun createQueuedLlmRun(
        sessionId: Long,
        modelName: String,
        promptId: Long?,
        promptName: String,
        promptInstructions: String,
        promptClasses: List<ClassificationPromptClass>,
        negativeClassLabel: String?,
        totalUnits: Int,
    ): Long {
        val entity = SessionClassificationRunEntity(
            sessionId = sessionId,
            modelName = modelName.trim().ifEmpty { DEFAULT_LLM_MODEL_NAME },
            hypothesisTemplate = "",
            labels = LabelListCodec.encode(promptClasses.map { it.label }),
            status = SessionClassificationStatus.QUEUED.name,
            processedUnits = 0,
            totalUnits = totalUnits,
            createdAtMillis = clock.nowMillis(),
            completedAtMillis = null,
            lastError = null,
            backendType = ClassifierBackendType.LOCAL_LLM.name,
            promptId = promptId,
            promptName = promptName.trim(),
            promptInstructions = promptInstructions.trim(),
            promptClassesEncoded = PromptClassListCodec.encode(promptClasses),
            negativeClassLabel = negativeClassLabel?.trim()?.takeIf { it.isNotEmpty() },
        )
        return dao.insertRun(entity)
    }

    suspend fun markRunRunning(runId: Long, totalUnits: Int) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.RUNNING.name,
            processedUnits = 0,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun recordUnitScores(
        runId: Long,
        sessionId: Long,
        contentUnitId: Long,
        scores: List<LabelScore>,
        processedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        val entities = scores.map { score ->
            ContentUnitScoreEntity(
                runId = runId,
                sessionId = sessionId,
                contentUnitId = contentUnitId,
                label = score.label,
                probability = score.probability,
                scoredAtMillis = scoredAtMillis,
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertScores(entities)
        }
        dao.updateRunProcessedUnits(
            runId = runId,
            processedUnits = processedUnitsCount,
        )
    }

    suspend fun recordUnitLlmPrediction(
        runId: Long,
        sessionId: Long,
        contentUnitId: Long,
        predictedCode: String?,
        predictedLabel: String?,
        rawOutput: String,
        parseStatus: LlmParseStatus,
        processedUnitsCount: Int,
        scoredAtMillis: Long = clock.nowMillis(),
    ) {
        dao.upsertLlmPrediction(
            ContentUnitLlmPredictionEntity(
                runId = runId,
                sessionId = sessionId,
                contentUnitId = contentUnitId,
                predictedCode = predictedCode,
                predictedLabel = predictedLabel,
                rawOutput = rawOutput,
                parseStatus = parseStatus.name,
                scoredAtMillis = scoredAtMillis,
            ),
        )
        dao.updateRunProcessedUnits(
            runId = runId,
            processedUnits = processedUnitsCount,
        )
    }

    suspend fun markRunCompleted(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
        completedAtMillis: Long = clock.nowMillis(),
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.COMPLETED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = completedAtMillis,
            lastError = null,
        )
    }

    suspend fun markRunCancelled(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.CANCELLED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = null,
        )
    }

    suspend fun markRunFailed(
        runId: Long,
        processedUnits: Int,
        totalUnits: Int,
        errorMessage: String,
    ) {
        dao.updateRunState(
            runId = runId,
            status = SessionClassificationStatus.FAILED.name,
            processedUnits = processedUnits,
            totalUnits = totalUnits,
            completedAtMillis = null,
            lastError = errorMessage,
        )
    }

    companion object {
        const val DEFAULT_LLM_MODEL_NAME = "local-llm"
    }
}
