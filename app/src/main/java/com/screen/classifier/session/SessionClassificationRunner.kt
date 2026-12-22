package com.screen.classifier.session

import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.Clock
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
 * Executes on-demand multi-label zero-shot classification over every Content Unit
 * in a Session, persisting raw probability scores per `(Content Unit, Label)` in Room.
 */
class SessionClassificationRunner(
    private val contentUnitRepository: ContentUnitRepository,
    private val classificationRepository: SessionClassificationRepository,
    private val classifyUnit: ZeroShotClassifyFn,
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

        if (run.labels.isEmpty()) {
            val message = "At least one candidate label is required."
            classificationRepository.markRunFailed(runId, 0, units.size, message)
            return SessionClassificationOutcome.Failed(run.sessionId, runId, 0, units.size, message)
        }

        classificationRepository.markRunRunning(runId, units.size)
        onProgress(0, units.size)

        var processedCount = 0
        try {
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
}
