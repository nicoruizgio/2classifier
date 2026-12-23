package com.screen.classifier.session

import com.screen.classifier.classification.ClassifiableUnit
import com.screen.classifier.classification.ClassificationRunStore
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.StoredClassificationRun
import com.screen.classifier.classification.UnitResult
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.local.ClassProbabilityListCodec
import com.screen.classifier.data.local.ContentUnitLlmPredictionEntity
import com.screen.classifier.data.local.ContentUnitScoreEntity
import com.screen.classifier.data.local.LabelListCodec
import com.screen.classifier.data.local.PromptClassListCodec
import com.screen.classifier.data.local.SessionClassificationDao
import com.screen.classifier.data.local.SessionClassificationRunEntity
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.domain.SystemClock

/** Stores the Classification Runs of Sessions. */
class SessionRunStore(
    private val dao: SessionClassificationDao,
    private val contentUnitRepository: ContentUnitRepository,
    private val clock: Clock = SystemClock,
) : ClassificationRunStore {

    override suspend fun getUnits(targetId: Long): List<ClassifiableUnit> =
        contentUnitRepository.getContentUnitsForSession(targetId).map { ClassifiableUnit(it.id, it.text) }

    override suspend fun createQueuedRun(
        targetId: Long,
        configuration: ClassifierConfiguration,
        totalUnits: Int,
    ): Long {
        val queued = SessionClassificationRunEntity(
            sessionId = targetId,
            modelName = configuration.modelName,
            hypothesisTemplate = "",
            labels = "",
            status = SessionClassificationStatus.QUEUED.name,
            totalUnits = totalUnits,
            createdAtMillis = clock.nowMillis(),
        )
        val run = when (configuration) {
            is ClassifierConfiguration.ZeroShot -> queued.copy(
                backendType = ClassifierBackendType.ONNX.name,
                hypothesisTemplate = configuration.hypothesisTemplate.trim(),
                labels = LabelListCodec.encode(configuration.candidateLabels),
            )
            is ClassifierConfiguration.LocalLlm -> queued.copy(
                backendType = ClassifierBackendType.LOCAL_LLM.name,
                labels = LabelListCodec.encode(configuration.classes.map { it.label }),
                promptId = configuration.promptId,
                promptName = configuration.promptName.trim(),
                promptInstructions = configuration.instructions.trim(),
                promptClassesEncoded = PromptClassListCodec.encode(configuration.classes),
                negativeClassLabel = configuration.negativeClassLabel?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        return dao.insertRunReplacingRunsInProgress(run)
    }

    override suspend fun getRun(runId: Long): StoredClassificationRun? =
        dao.getRunById(runId)?.toDomain()?.let { run ->
            StoredClassificationRun(
                id = run.id,
                targetId = run.sessionId,
                configuration = run.toConfiguration(),
                isInProgress = run.status.isInProgress,
            )
        }

    override suspend fun getClassifiedUnitIds(runId: Long): Set<Long> =
        dao.getClassifiedContentUnitIds(runId).toSet()

    override suspend fun getFirstResultMillis(runId: Long): Long? = dao.getFirstResultMillis(runId)

    override suspend fun cancelRunsInProgress(targetId: Long) = dao.cancelRunsInProgress(targetId)

    override suspend fun requeueRun(runId: Long) = dao.requeueRun(runId)

    override suspend fun startRun(
        runId: Long,
        modelName: String,
        processedUnits: Int,
        totalUnits: Int,
    ): Boolean = dao.startRun(runId, modelName, processedUnits, totalUnits) > 0

    override suspend fun recordResult(
        run: StoredClassificationRun,
        unitId: Long,
        result: UnitResult,
        processedUnits: Int,
    ) {
        val now = clock.nowMillis()
        when (result) {
            is UnitResult.Scores -> dao.upsertScores(
                result.scores.map { score ->
                    ContentUnitScoreEntity(
                        runId = run.id,
                        sessionId = run.targetId,
                        contentUnitId = unitId,
                        label = score.label,
                        probability = score.probability,
                        scoredAtMillis = now,
                    )
                },
            )
            is UnitResult.Prediction -> dao.upsertLlmPrediction(
                ContentUnitLlmPredictionEntity(
                    runId = run.id,
                    sessionId = run.targetId,
                    contentUnitId = unitId,
                    predictedCode = result.classification.predictedCode,
                    predictedLabel = result.classification.predictedLabel,
                    rawOutput = result.classification.rawOutput,
                    parseStatus = result.classification.parseStatus.name,
                    scoredAtMillis = now,
                    classProbabilities = ClassProbabilityListCodec.encode(result.classification.classProbabilities),
                ),
            )
        }
        dao.updateRunProcessedUnits(run.id, processedUnits)
    }

    override suspend fun completeRun(runId: Long): Boolean =
        dao.completeRun(runId, completedAtMillis = clock.nowMillis()) > 0

    override suspend fun failRun(runId: Long, errorMessage: String): Boolean =
        dao.failRun(runId, errorMessage) > 0

    private fun SessionClassificationRun.toConfiguration(): ClassifierConfiguration = when (backendType) {
        ClassifierBackendType.ONNX -> ClassifierConfiguration.ZeroShot(
            modelName = modelName,
            candidateLabels = labels,
            hypothesisTemplate = hypothesisTemplate,
        )
        ClassifierBackendType.LOCAL_LLM -> ClassifierConfiguration.LocalLlm(
            modelName = modelName,
            promptId = promptId,
            promptName = promptName.orEmpty(),
            instructions = promptInstructions.orEmpty(),
            classes = promptClasses,
            negativeClassLabel = negativeClassLabel,
        )
    }
}
