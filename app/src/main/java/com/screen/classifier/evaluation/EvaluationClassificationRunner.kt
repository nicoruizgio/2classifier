package com.screen.classifier.evaluation

import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface EvaluationRunOutcome {
    data class Completed(
        val datasetId: Long,
        val completedUnits: Int,
        val totalUnits: Int,
    ) : EvaluationRunOutcome

    data class Failed(
        val datasetId: Long,
        val completedUnits: Int,
        val totalUnits: Int,
        val errorMessage: String,
    ) : EvaluationRunOutcome
}

typealias ZeroShotClassifyFn = suspend (
    text: String,
    candidateLabels: List<String>,
    hypothesisTemplate: String,
) -> Result<ZeroShotClassificationResult>

/**
 * Runs on-device zero-shot classification across every unit in an Evaluation Dataset,
 * persisting raw probability scores per `(unit, label)` and reporting progress.
 */
class EvaluationClassificationRunner(
    private val repository: EvaluationDatasetRepository,
    private val classifyUnit: ZeroShotClassifyFn,
    private val clock: Clock = SystemClock,
) {

    constructor(
        repository: EvaluationDatasetRepository,
        classifier: ZeroShotClassifier,
        clock: Clock = SystemClock,
    ) : this(
        repository = repository,
        classifyUnit = { text, candidateLabels, hypothesisTemplate ->
            runCatching {
                classifier.classify(
                    text = text,
                    candidateLabels = candidateLabels,
                    hypothesisTemplate = hypothesisTemplate,
                )
            }
        },
        clock = clock,
    )

    suspend fun run(
        datasetId: Long,
        hypothesisTemplateOverride: String? = null,
        onProgress: suspend (completedUnits: Int, totalUnits: Int) -> Unit = { _, _ -> },
    ): EvaluationRunOutcome {
        val dataset = repository.getDataset(datasetId)
            ?: return EvaluationRunOutcome.Failed(
                datasetId = datasetId,
                completedUnits = 0,
                totalUnits = 0,
                errorMessage = "Evaluation Dataset #$datasetId not found.",
            )

        val units = if (dataset.isSessionBacked) {
            repository.getSessionContentUnits(datasetId).map { ClassifiableUnit(it.id, it.text) }
        } else {
            repository.getUnits(datasetId).map { ClassifiableUnit(it.id, it.text) }
        }
        if (units.isEmpty()) {
            val message = "Evaluation Dataset '${dataset.name}' has no units to classify."
            repository.markFailed(datasetId, 0, message)
            return EvaluationRunOutcome.Failed(datasetId, 0, 0, message)
        }

        val candidateLabels = dataset.candidateLabels
        if (candidateLabels.isEmpty()) {
            val message = "Evaluation Dataset '${dataset.name}' has no candidate labels."
            repository.markFailed(datasetId, 0, message)
            return EvaluationRunOutcome.Failed(datasetId, 0, units.size, message)
        }

        val hypothesisTemplate = hypothesisTemplateOverride
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: dataset.hypothesisTemplate

        val runId = repository.beginClassificationRun(
            datasetId = datasetId,
            hypothesisTemplateOverride = hypothesisTemplate,
        )
        onProgress(0, units.size)

        var completedCount = 0
        try {
            for (unit in units) {
                currentCoroutineContext().ensureActive()

                val result = classifyUnit(unit.text, candidateLabels, hypothesisTemplate)
                val classification = result.getOrElse { error ->
                    if (error is CancellationException) throw error
                    val message = error.message?.takeIf { it.isNotBlank() }
                        ?: "Classification failed (${error.javaClass.simpleName})"
                    withContext(NonCancellable) {
                        repository.markRunFailed(
                            runId = runId,
                            datasetId = datasetId,
                            processedUnits = completedCount,
                            errorMessage = message,
                        )
                    }
                    return EvaluationRunOutcome.Failed(
                        datasetId = datasetId,
                        completedUnits = completedCount,
                        totalUnits = units.size,
                        errorMessage = message,
                    )
                }

                currentCoroutineContext().ensureActive()

                completedCount++
                if (dataset.isSessionBacked) {
                    repository.recordRunSessionUnitScores(
                        runId = runId,
                        datasetId = datasetId,
                        contentUnitId = unit.id,
                        scores = classification.scores,
                        processedUnits = completedCount,
                        scoredAtMillis = clock.nowMillis(),
                    )
                } else {
                    repository.recordRunUnitScores(
                        runId = runId,
                        datasetId = datasetId,
                        unitId = unit.id,
                        scores = classification.scores,
                        processedUnits = completedCount,
                        scoredAtMillis = clock.nowMillis(),
                    )
                }
                onProgress(completedCount, units.size)
            }

            repository.markRunCompleted(
                runId = runId,
                datasetId = datasetId,
                processedUnits = completedCount,
                completedAtMillis = clock.nowMillis(),
            )
            return EvaluationRunOutcome.Completed(
                datasetId = datasetId,
                completedUnits = completedCount,
                totalUnits = units.size,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                repository.markRunCancelled(
                    runId = runId,
                    datasetId = datasetId,
                    processedUnits = completedCount,
                )
            }
            throw cancelled
        }
    }

    private data class ClassifiableUnit(
        val id: Long,
        val text: String,
    )
}
