package com.screen.classifier.evaluation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.classifier.LocalLlmGenerateFn
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmStatus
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
    val generateLlm: LocalLlmGenerateFn? = null,
    val llmContextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    val prepareLlm: (suspend () -> Result<LocalLlmStatus.Loaded>)? = null,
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

                var effectiveModelName = inputData.getString(KEY_MODEL_NAME)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: EvaluationDatasetRepository.DEFAULT_LLM_MODEL_NAME
                var effectiveContextSize = deps.llmContextSize

                val prepareLlm = deps.prepareLlm
                if (prepareLlm != null) {
                    val loadedResult = prepareLlm()
                    val loaded = loadedResult.getOrElse { err ->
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
                    effectiveModelName = loaded.modelName.ifBlank { effectiveModelName }
                    effectiveContextSize = loaded.contextSize
                }

                val runner = EvaluationClassificationRunner(
                    repository = deps.repository,
                    classifyUnit = deps.classifyUnit,
                    generateLlm = deps.generateLlm,
                    llmContextSize = effectiveContextSize,
                    clock = deps.clock,
                )
                runner.runLlm(
                    datasetId = datasetId,
                    prompt = prompt,
                    modelName = effectiveModelName,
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
