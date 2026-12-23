package com.screen.classifier.evaluation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.classifier.LocalLlmModel
import com.screen.classifier.classifier.ZeroShotClassifyFn
import com.screen.classifier.coroutines.ActiveWork
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock

data class EvaluationWorkerDependencies(
    val repository: EvaluationDatasetRepository,
    val classifyUnit: ZeroShotClassifyFn,
    val promptRepository: ClassificationPromptRepository? = null,
    /** Gives the model for one run. */
    val prepareLlm: (suspend () -> Result<LocalLlmModel>)? = null,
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

        val deps = dependenciesProvider(applicationContext)
        // Before tracking: once this worker is active, a RUNNING dataset must mean it has its own run.
        deps.repository.markWorkerStarted(datasetId)
        return activeDatasets.track(id, datasetId) { classify(datasetId, deps) }
    }

    private suspend fun classify(datasetId: Long, deps: EvaluationWorkerDependencies): Result {
        val backendType = inputData.getString(KEY_BACKEND_TYPE)
            ?.let { ClassifierBackendType.fromStorageValue(it) }
            ?: ClassifierBackendType.ONNX

        val outcome = when (backendType) {
            ClassifierBackendType.ONNX -> {
                val hypothesisTemplate = inputData.getString(KEY_HYPOTHESIS_TEMPLATE)
                val runner = EvaluationClassificationRunner(
                    repository = deps.repository,
                    classifyUnit = deps.classifyUnit,
                    clock = deps.clock,
                )
                runner.run(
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
            }
            ClassifierBackendType.LOCAL_LLM -> {
                val promptId = inputData.getLong(KEY_PROMPT_ID, -1L)
                val promptRepo = deps.promptRepository
                if (promptId <= 0L || promptRepo == null) {
                    val message = "Missing Classification Prompt for Local LLM evaluation run."
                    deps.repository.markFailed(datasetId, 0, message)
                    return Result.failure(
                        workDataOf(
                            KEY_DATASET_ID to datasetId,
                            KEY_ERROR_MESSAGE to message,
                        ),
                    )
                }
                val prompt = promptRepo.getPrompt(promptId)
                if (prompt == null) {
                    val message = "Classification Prompt #$promptId no longer exists."
                    deps.repository.markFailed(datasetId, 0, message)
                    return Result.failure(
                        workDataOf(
                            KEY_DATASET_ID to datasetId,
                            KEY_ERROR_MESSAGE to message,
                        ),
                    )
                }

                val model = deps.prepareLlm?.invoke()?.getOrElse { err ->
                    val message = err.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to load local LLM model."
                    deps.repository.markFailed(datasetId, 0, message)
                    return Result.failure(
                        workDataOf(
                            KEY_DATASET_ID to datasetId,
                            KEY_ERROR_MESSAGE to message,
                        ),
                    )
                }
                val modelName = model?.modelName?.takeIf { it.isNotBlank() }
                    ?: inputData.getString(KEY_MODEL_NAME)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: EvaluationDatasetRepository.DEFAULT_LLM_MODEL_NAME

                val runner = EvaluationClassificationRunner(
                    repository = deps.repository,
                    classifyUnit = deps.classifyUnit,
                    localLlm = model,
                    clock = deps.clock,
                )
                val probe = PrototypeForegroundProbe(this)
                probe.start()
                val llmOutcome = runner.runLlm(
                    datasetId = datasetId,
                    prompt = prompt,
                    modelName = modelName,
                    onProgress = { completed, total ->
                        probe.onUnit(completed, total)
                        setProgress(
                            workDataOf(
                                KEY_DATASET_ID to datasetId,
                                KEY_COMPLETED_UNITS to completed,
                                KEY_TOTAL_UNITS to total,
                            ),
                        )
                    },
                )
                if (model != null) probe.soak(prompt, deps.repository.getUnits(datasetId).map { it.text }, model)
                llmOutcome
            }
        }

        return when (outcome) {
            is EvaluationRunOutcome.Completed -> Result.success(
                workDataOf(
                    KEY_DATASET_ID to outcome.datasetId,
                    KEY_RUN_ID to (outcome.runId ?: -1L),
                    KEY_COMPLETED_UNITS to outcome.completedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                ),
            )
            is EvaluationRunOutcome.Failed -> Result.failure(
                workDataOf(
                    KEY_DATASET_ID to outcome.datasetId,
                    KEY_RUN_ID to (outcome.runId ?: -1L),
                    KEY_COMPLETED_UNITS to outcome.completedUnits,
                    KEY_TOTAL_UNITS to outcome.totalUnits,
                    KEY_ERROR_MESSAGE to outcome.errorMessage,
                ),
            )
        }
    }

    companion object {
        const val KEY_DATASET_ID = "dataset_id"
        const val KEY_BACKEND_TYPE = "backend_type"
        const val KEY_PROMPT_ID = "prompt_id"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_RUN_ID = "run_id"
        const val KEY_HYPOTHESIS_TEMPLATE = "hypothesis_template"
        const val KEY_COMPLETED_UNITS = "completed_units"
        const val KEY_TOTAL_UNITS = "total_units"
        const val KEY_ERROR_MESSAGE = "error_message"

        internal val activeDatasets = ActiveWork()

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
                promptRepository = app.classificationPromptRepository,
                prepareLlm = { app.localLlmManager.ensureModelLoaded() },
            )
        }
    }
}
