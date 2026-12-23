package com.screen.classifier.session

import com.screen.classifier.classifier.GbnfGrammarBuilder
import com.screen.classifier.classifier.LocalLlmBatchClassifier
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerateFn
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.coroutines.runCatchingCancellable
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SystemClock
import com.screen.classifier.evaluation.ZeroShotClassifyFn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface SessionClassificationOutcome {
    data class Completed(
        val sessionId: Long,
        val runId: Long,
        val processedUnits: Int,
        val totalUnits: Int,
    ) : SessionClassificationOutcome

    data class Failed(
        val sessionId: Long,
        val runId: Long,
        val processedUnits: Int,
        val totalUnits: Int,
        val errorMessage: String,
    ) : SessionClassificationOutcome
}

/**
 * Executes on-demand classification (ONNX zero-shot or Local LLM with a Classification Prompt)
 * over every Content Unit in a Session, persisting per-unit outputs in Room.
 */
class SessionClassificationRunner(
    private val contentUnitRepository: ContentUnitRepository,
    private val classificationRepository: SessionClassificationRepository,
    private val classifyUnit: ZeroShotClassifyFn = { _, _, _ ->
        Result.failure(IllegalStateException("ONNX classifier is not configured."))
    },
    private val generateLlm: LocalLlmGenerateFn? = null,
    private val llmContextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    private val clock: Clock = SystemClock,
) {

    constructor(
        contentUnitRepository: ContentUnitRepository,
        classificationRepository: SessionClassificationRepository,
        classifier: ZeroShotClassifier,
        clock: Clock = SystemClock,
    ) : this(
        contentUnitRepository = contentUnitRepository,
        classificationRepository = classificationRepository,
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
        contentUnitRepository: ContentUnitRepository,
        classificationRepository: SessionClassificationRepository,
        localLlmEngine: LocalLlmEngine,
        clock: Clock = SystemClock,
    ) : this(
        contentUnitRepository = contentUnitRepository,
        classificationRepository = classificationRepository,
        generateLlm = { input, grammar, options ->
            localLlmEngine.generate(
                input = input,
                gbnfGrammar = grammar,
                options = options,
            )
        },
        llmContextSize = localLlmEngine.contextSize,
        clock = clock,
    )

    suspend fun run(
        runId: Long,
        onProgress: suspend (processedUnits: Int, totalUnits: Int) -> Unit = { _, _ -> },
    ): SessionClassificationOutcome {
        val run = classificationRepository.getRun(runId)
            ?: return SessionClassificationOutcome.Failed(
                sessionId = -1L,
                runId = runId,
                processedUnits = 0,
                totalUnits = 0,
                errorMessage = "Classification run #$runId not found.",
            )

        val units = contentUnitRepository.getContentUnitsForSession(run.sessionId)
        if (units.isEmpty()) {
            val message = "Session #${run.sessionId} has no Content Units to classify."
            classificationRepository.markRunFailed(runId, 0, 0, message)
            return SessionClassificationOutcome.Failed(run.sessionId, runId, 0, 0, message)
        }

        return when (run.backendType) {
            ClassifierBackendType.ONNX -> runOnnx(run, units, onProgress)
            ClassifierBackendType.LOCAL_LLM -> runLocalLlm(run, units, onProgress)
        }
    }

    private suspend fun runOnnx(
        run: SessionClassificationRun,
        units: List<ContentUnit>,
        onProgress: suspend (processedUnits: Int, totalUnits: Int) -> Unit,
    ): SessionClassificationOutcome {
        val runId = run.id
        if (run.labels.isEmpty()) {
            val message = "At least one candidate label is required."
            classificationRepository.markRunFailed(runId, 0, units.size, message)
            return SessionClassificationOutcome.Failed(run.sessionId, runId, 0, units.size, message)
        }

        var processedCount = 0
        try {
            classificationRepository.markRunRunning(runId, units.size)
            onProgress(0, units.size)

            for (unit in units) {
                currentCoroutineContext().ensureActive()

                val result = classifyUnit(unit.text, run.labels, run.hypothesisTemplate)
                val classification = result.getOrElse { error ->
                    if (error is CancellationException) throw error
                    val message = error.message?.takeIf { it.isNotBlank() }
                        ?: "Classification failed (${error.javaClass.simpleName})"
                    withContext(NonCancellable) {
                        classificationRepository.markRunFailed(
                            runId = runId,
                            processedUnits = processedCount,
                            totalUnits = units.size,
                            errorMessage = message,
                        )
                    }
                    return SessionClassificationOutcome.Failed(
                        sessionId = run.sessionId,
                        runId = runId,
                        processedUnits = processedCount,
                        totalUnits = units.size,
                        errorMessage = message,
                    )
                }

                currentCoroutineContext().ensureActive()

                processedCount++
                classificationRepository.recordUnitScores(
                    runId = runId,
                    sessionId = run.sessionId,
                    contentUnitId = unit.id,
                    scores = classification.scores,
                    processedUnitsCount = processedCount,
                    scoredAtMillis = clock.nowMillis(),
                )
                onProgress(processedCount, units.size)
            }

            classificationRepository.markRunCompleted(
                runId = runId,
                processedUnits = processedCount,
                totalUnits = units.size,
                completedAtMillis = clock.nowMillis(),
            )
            return SessionClassificationOutcome.Completed(
                sessionId = run.sessionId,
                runId = runId,
                processedUnits = processedCount,
                totalUnits = units.size,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                classificationRepository.markRunCancelled(
                    runId = runId,
                    processedUnits = processedCount,
                    totalUnits = units.size,
                )
            }
            throw cancelled
        }
    }

    private suspend fun runLocalLlm(
        run: SessionClassificationRun,
        units: List<ContentUnit>,
        onProgress: suspend (processedUnits: Int, totalUnits: Int) -> Unit,
    ): SessionClassificationOutcome {
        val runId = run.id
        if (run.promptClasses.isEmpty()) {
            val message = "Classification Prompt has no output classes."
            classificationRepository.markRunFailed(runId, 0, units.size, message)
            return SessionClassificationOutcome.Failed(run.sessionId, runId, 0, units.size, message)
        }

        val llmGenerate = generateLlm
            ?: run {
                val message = "Local LLM engine is not configured."
                classificationRepository.markRunFailed(runId, 0, units.size, message)
                return SessionClassificationOutcome.Failed(run.sessionId, runId, 0, units.size, message)
            }

        val instructions = run.promptInstructions.orEmpty()
        val gbnfGrammar = GbnfGrammarBuilder.buildFromClasses(run.promptClasses)
        val generationOptions = LocalLlmGenerationOptions(contextSize = llmContextSize)

        var processedCount = 0
        try {
            classificationRepository.markRunRunning(runId, units.size)
            onProgress(0, units.size)

            for (unit in units) {
                currentCoroutineContext().ensureActive()

                val classification = LocalLlmBatchClassifier.classifyUnit(
                    instructions = instructions,
                    classes = run.promptClasses,
                    contentUnitText = unit.text,
                    gbnfGrammar = gbnfGrammar,
                    generate = llmGenerate,
                    options = generationOptions,
                )

                currentCoroutineContext().ensureActive()

                processedCount++
                classificationRepository.recordUnitLlmPrediction(
                    runId = runId,
                    sessionId = run.sessionId,
                    contentUnitId = unit.id,
                    predictedCode = classification.predictedCode,
                    predictedLabel = classification.predictedLabel,
                    rawOutput = classification.rawOutput,
                    parseStatus = classification.parseStatus,
                    processedUnitsCount = processedCount,
                    scoredAtMillis = clock.nowMillis(),
                )
                onProgress(processedCount, units.size)
            }

            classificationRepository.markRunCompleted(
                runId = runId,
                processedUnits = processedCount,
                totalUnits = units.size,
                completedAtMillis = clock.nowMillis(),
            )
            return SessionClassificationOutcome.Completed(
                sessionId = run.sessionId,
                runId = runId,
                processedUnits = processedCount,
                totalUnits = units.size,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                classificationRepository.markRunCancelled(
                    runId = runId,
                    processedUnits = processedCount,
                    totalUnits = units.size,
                )
            }
            throw cancelled
        }
    }
}
