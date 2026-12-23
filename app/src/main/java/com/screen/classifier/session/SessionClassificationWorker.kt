package com.screen.classifier.session

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.classifier.LocalLlmGenerateFn
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.coroutines.ActiveWork
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock
import com.screen.classifier.evaluation.ZeroShotClassifyFn

data class SessionWorkerDependencies(
    val contentUnitRepository: ContentUnitRepository,
    val classificationRepository: SessionClassificationRepository,
    val classifyUnit: ZeroShotClassifyFn,
    val generateLlm: LocalLlmGenerateFn? = null,
    val llmContextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    val prepareLlm: (suspend () -> Result<LocalLlmStatus.Loaded>)? = null,
    val clock: Clock = SystemClock,
)

class SessionClassificationWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result =
        activeSessions.track(id, inputData.getLong(KEY_SESSION_ID, -1L)) { classify() }

    private suspend fun classify(): Result {
        val runId = inputData.getLong(KEY_RUN_ID, -1L)
        if (runId <= 0L) {
            return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "Missing or invalid runId."),
            )
        }

        val deps = dependenciesProvider(applicationContext)
        val existingRun = deps.classificationRepository.getRun(runId)
        var effectiveContextSize = deps.llmContextSize

        if (existingRun != null && existingRun.isLlm && deps.prepareLlm != null) {
            val loaded = deps.prepareLlm.invoke().getOrElse { err ->
                val message = err.message?.takeIf { it.isNotBlank() }
                    ?: "Failed to load local LLM model."
                deps.classificationRepository.markRunFailed(
                    runId = runId,
                    processedUnits = 0,
                    totalUnits = existingRun.totalUnits,
                    errorMessage = message,
                )
                return Result.failure(
                    workDataOf(
                        KEY_SESSION_ID to existingRun.sessionId,
                        KEY_RUN_ID to runId,
                        KEY_PROCESSED_UNITS to 0,
                        KEY_TOTAL_UNITS to existingRun.totalUnits,
                        KEY_ERROR_MESSAGE to message,
                    ),
                )
            }
            effectiveContextSize = loaded.contextSize
        }

        val runner = SessionClassificationRunner(
            contentUnitRepository = deps.contentUnitRepository,
            classificationRepository = deps.classificationRepository,
            classifyUnit = deps.classifyUnit,
            generateLlm = deps.generateLlm,
            llmContextSize = effectiveContextSize,
            clock = deps.clock,
        )

        return when (
            val outcome = runner.run(
                runId = runId,
                onProgress = { processed, total ->
                    setProgress(
                        workDataOf(
                            KEY_RUN_ID to runId,
                            KEY_PROCESSED_UNITS to processed,
                            KEY_TOTAL_UNITS to total,
                        ),
                    )
                },
            )
        ) {
            is SessionClassificationOutcome.Completed -> Result.success(
                workDataOf(
                    KEY_SESSION_ID to outcome.sessionId,
                    KEY_RUN_ID to outcome.runId,
                    KEY_PROCESSED_UNITS to outcome.processedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                ),
            )
            is SessionClassificationOutcome.Failed -> Result.failure(
                workDataOf(
                    KEY_SESSION_ID to outcome.sessionId,
                    KEY_RUN_ID to outcome.runId,
                    KEY_PROCESSED_UNITS to outcome.processedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                    KEY_ERROR_MESSAGE to outcome.errorMessage,
                ),
            )
        }
    }

    companion object {
        const val KEY_SESSION_ID = "session_id"
        const val KEY_RUN_ID = "run_id"
        const val KEY_PROCESSED_UNITS = "processed_units"
        const val KEY_TOTAL_UNITS = "total_units"
        const val KEY_ERROR_MESSAGE = "error_message"

        internal val activeSessions = ActiveWork()

        @Volatile
        internal var dependenciesProvider: (Context) -> SessionWorkerDependencies =
            ::defaultDependencies

        internal fun resetDependenciesProvider() {
            dependenciesProvider = ::defaultDependencies
        }

        private fun defaultDependencies(context: Context): SessionWorkerDependencies {
            val app = context.applicationContext as ClassifierApplication
            return SessionWorkerDependencies(
                contentUnitRepository = app.contentUnitRepository,
                classificationRepository = app.sessionClassificationRepository,
                classifyUnit = { text, candidateLabels, hypothesisTemplate ->
                    app.classifierManager.classify(
                        text = text,
                        candidateLabels = candidateLabels,
                        hypothesisTemplate = hypothesisTemplate,
                    )
                },
                generateLlm = { input, grammar, options ->
                    app.localLlmManager.generate(
                        input = input,
                        gbnfGrammar = grammar,
                        options = options,
                    )
                },
                prepareLlm = { app.localLlmManager.ensureModelLoaded() },
            )
        }
    }
}
