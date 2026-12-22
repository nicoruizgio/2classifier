package com.screen.classifier.evaluation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock

data class EvaluationWorkerDependencies(
    val repository: EvaluationDatasetRepository,
    val classifyUnit: ZeroShotClassifyFn,
    val clock: Clock = SystemClock,
)

class EvaluationClassificationWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val datasetId = inputData.getLong(KEY_DATASET_ID, -1L)
        if (datasetId <= 0L) {
            return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "Missing or invalid datasetId."),
            )
        }

        val hypothesisTemplate = inputData.getString(KEY_HYPOTHESIS_TEMPLATE)
        val deps = dependenciesProvider(applicationContext)
        val runner = EvaluationClassificationRunner(
            repository = deps.repository,
            classifyUnit = deps.classifyUnit,
            clock = deps.clock,
        )

        return when (
            val outcome = runner.run(
                datasetId = datasetId,
                hypothesisTemplateOverride = hypothesisTemplate,
                onProgress = { completed, total ->
                    setProgress(
                        workDataOf(
                            KEY_DATASET_ID to datasetId,
                            KEY_COMPLETED_UNITS to completed,
                            KEY_TOTAL_UNITS to total,
                        ),
                    )
                },
            )
        ) {
            is EvaluationRunOutcome.Completed -> Result.success(
                workDataOf(
                    KEY_DATASET_ID to outcome.datasetId,
                    KEY_COMPLETED_UNITS to outcome.completedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                ),
            )
            is EvaluationRunOutcome.Failed -> Result.failure(
                workDataOf(
                    KEY_DATASET_ID to outcome.datasetId,
                    KEY_COMPLETED_UNITS to outcome.completedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                    KEY_ERROR_MESSAGE to outcome.errorMessage,
                ),
            )
        }
    }

    companion object {
        const val KEY_DATASET_ID = "dataset_id"
        const val KEY_HYPOTHESIS_TEMPLATE = "hypothesis_template"
        const val KEY_COMPLETED_UNITS = "completed_units"
        const val KEY_TOTAL_UNITS = "total_units"
        const val KEY_ERROR_MESSAGE = "error_message"

        @Volatile
        internal var dependenciesProvider: (Context) -> EvaluationWorkerDependencies =
            ::defaultDependencies

        internal fun resetDependenciesProvider() {
            dependenciesProvider = ::defaultDependencies
        }

        private fun defaultDependencies(context: Context): EvaluationWorkerDependencies {
            val app = context.applicationContext as ClassifierApplication
            return EvaluationWorkerDependencies(
                repository = app.evaluationDatasetRepository,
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
