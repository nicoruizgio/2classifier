package com.screen.classifier.session

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock
import com.screen.classifier.evaluation.ZeroShotClassifyFn

data class SessionWorkerDependencies(
    val contentUnitRepository: ContentUnitRepository,
    val classificationRepository: SessionClassificationRepository,
    val classifyUnit: ZeroShotClassifyFn,
    val clock: Clock = SystemClock,
)

class SessionClassificationWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val runId = inputData.getLong(KEY_RUN_ID, -1L)
        if (runId <= 0L) {
            return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "Missing or invalid runId."),
            )
        }

        val deps = dependenciesProvider(applicationContext)
        val runner = SessionClassificationRunner(
            contentUnitRepository = deps.contentUnitRepository,
            classificationRepository = deps.classificationRepository,
            classifyUnit = deps.classifyUnit,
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
            )
        }
    }
}
