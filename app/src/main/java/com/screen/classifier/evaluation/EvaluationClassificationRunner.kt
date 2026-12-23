package com.screen.classifier.evaluation

import com.screen.classifier.classifier.LocalLlmBatchClassifier
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmModel
import com.screen.classifier.classifier.LocalLlmModelChangedException
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.classifier.ZeroShotClassifyFn
import com.screen.classifier.coroutines.runCatchingCancellable
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.EvaluationClassificationStatus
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
        val runId: Long? = null,
    ) : EvaluationRunOutcome

    data class Failed(
        val datasetId: Long,
        val completedUnits: Int,
        val totalUnits: Int,
        val errorMessage: String,
        val runId: Long? = null,
    ) : EvaluationRunOutcome
}

/**
 * Runs on-device classification (ONNX zero-shot or Local LLM with a Classification Prompt)
 * across every unit in an Evaluation Dataset, persisting per-unit outputs and reporting progress.
 */
class EvaluationClassificationRunner(
    private val repository: EvaluationDatasetRepository,
    private val classifyUnit: ZeroShotClassifyFn = { _, _, _ ->
        Result.failure(IllegalStateException("ONNX classifier is not configured."))
    },
    private val localLlm: LocalLlmModel? = null,
    private val clock: Clock = SystemClock,
) {

    constructor(
        repository: EvaluationDatasetRepository,
        classifier: ZeroShotClassifier,
        clock: Clock = SystemClock,
    ) : this(
        repository = repository,
        classifyUnit = { text, candidateLabels, hypothesisTemplate ->
            runCatchingCancellable {
                classifier.classify(
                    text = text,
                    candidateLabels = candidateLabels,
                    hypothesisTemplate = hypothesisTemplate,
                )
            }
        },
        clock = clock,
    )

    constructor(
        repository: EvaluationDatasetRepository,
        localLlmEngine: LocalLlmEngine,
        clock: Clock = SystemClock,
    ) : this(
        repository = repository,
        localLlm = localLlmEngine,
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

        // Not cancellable: without the run id, a cancelled run could not be marked cancelled.
        val runId = withContext(NonCancellable) {
            repository.beginClassificationRun(
                datasetId = datasetId,
                hypothesisTemplateOverride = hypothesisTemplate,
            )
        }

        var completedCount = 0
        try {
            onProgress(0, units.size)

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
                        runId = runId,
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
                runId = runId,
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

    suspend fun runLlm(
        datasetId: Long,
        prompt: ClassificationPrompt,
        modelName: String,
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

        if (prompt.classes.isEmpty()) {
            val message = "Classification Prompt '${prompt.name}' has no output classes."
            repository.markFailed(datasetId, 0, message)
            return EvaluationRunOutcome.Failed(datasetId, 0, units.size, message)
        }

        val llm = localLlm
            ?: run {
                val message = "Local LLM engine is not configured."
                repository.markFailed(datasetId, 0, message)
                return EvaluationRunOutcome.Failed(datasetId, 0, units.size, message)
            }

        LocalLlmBatchClassifier.findPromptProblem(llm.kind, prompt.classes)?.let { message ->
            repository.markFailed(datasetId, 0, message)
            return EvaluationRunOutcome.Failed(datasetId, 0, units.size, message)
        }

        // Not cancellable: without the run id, a cancelled run could not be marked cancelled.
        val runId = withContext(NonCancellable) {
            repository.createLlmRun(
                datasetId = datasetId,
                modelName = modelName,
                prompt = prompt,
                totalUnits = units.size,
                status = EvaluationClassificationStatus.RUNNING,
                createdAtMillis = clock.nowMillis(),
            )
        }

        var completedCount = 0
        try {
            onProgress(0, units.size)

            for (unit in units) {
                currentCoroutineContext().ensureActive()

                val classification = LocalLlmBatchClassifier.classifyUnit(
                    instructions = prompt.instructions,
                    classes = prompt.classes,
                    contentUnitText = unit.text,
                    model = llm,
                )

                currentCoroutineContext().ensureActive()

                completedCount++
                if (dataset.isSessionBacked) {
                    repository.recordRunSessionLlmPrediction(
                        runId = runId,
                        datasetId = datasetId,
                        contentUnitId = unit.id,
                        predictedCode = classification.predictedCode,
                        predictedLabel = classification.predictedLabel,
                        rawOutput = classification.rawOutput,
                        parseStatus = classification.parseStatus,
                        processedUnits = completedCount,
                        scoredAtMillis = clock.nowMillis(),
                        classProbabilities = classification.classProbabilities,
                    )
                } else {
                    repository.recordRunLlmPrediction(
                        runId = runId,
                        datasetId = datasetId,
                        unitId = unit.id,
                        predictedCode = classification.predictedCode,
                        predictedLabel = classification.predictedLabel,
                        rawOutput = classification.rawOutput,
                        parseStatus = classification.parseStatus,
                        processedUnits = completedCount,
                        scoredAtMillis = clock.nowMillis(),
                        classProbabilities = classification.classProbabilities,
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
                runId = runId,
            )
        } catch (changed: LocalLlmModelChangedException) {
            val message = changed.message.orEmpty()
            withContext(NonCancellable) {
                repository.markRunFailed(
                    runId = runId,
                    datasetId = datasetId,
                    processedUnits = completedCount,
                    errorMessage = message,
                )
            }
            return EvaluationRunOutcome.Failed(datasetId, completedCount, units.size, message, runId)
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
