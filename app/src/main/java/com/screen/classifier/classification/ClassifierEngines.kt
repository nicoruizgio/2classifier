package com.screen.classifier.classification

import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LocalLlmBatchClassifier
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmInference
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.ZeroShotClassifyFn

/** A classifier ready to classify the units of one run. */
class PreparedClassifier(
    val modelName: String,
    /** A failure ends the run. An error that concerns only this unit is part of its result instead. */
    val classify: suspend (text: String) -> Result<UnitResult>,
)

/** The on-device classifiers that Classification Runs can use. */
class ClassifierEngines(
    private val currentZeroShotModelName: () -> String?,
    private val classifyZeroShot: ZeroShotClassifyFn,
    private val loadLocalLlm: suspend () -> Result<LocalLlmStatus.Loaded>,
    private val localLlm: LocalLlmInference,
) {
    constructor(classifierManager: ClassifierManager, localLlmManager: LocalLlmManager) : this(
        currentZeroShotModelName = { classifierManager.modelStore.snapshot.value.onnxModel?.name },
        classifyZeroShot = { text, candidateLabels, hypothesisTemplate ->
            classifierManager.classify(text, candidateLabels, hypothesisTemplate)
        },
        loadLocalLlm = { localLlmManager.ensureModelLoaded() },
        localLlm = localLlmManager,
    )

    suspend fun prepare(configuration: ClassifierConfiguration): Result<PreparedClassifier> =
        when (configuration) {
            is ClassifierConfiguration.ZeroShot -> prepareZeroShot(configuration)
            is ClassifierConfiguration.LocalLlm -> prepareLocalLlm(configuration)
        }

    /** The ONNX model loads when the first unit is classified. */
    private fun prepareZeroShot(configuration: ClassifierConfiguration.ZeroShot): Result<PreparedClassifier> {
        if (configuration.candidateLabels.isEmpty()) {
            return Result.failure(IllegalStateException("At least one candidate label is required."))
        }
        return Result.success(
            PreparedClassifier(currentZeroShotModelName() ?: configuration.modelName) { text ->
                classifyZeroShot(text, configuration.candidateLabels, configuration.hypothesisTemplate)
                    .map { UnitResult.Scores(it.scores) }
            },
        )
    }

    private suspend fun prepareLocalLlm(
        configuration: ClassifierConfiguration.LocalLlm,
    ): Result<PreparedClassifier> {
        if (configuration.classes.isEmpty()) {
            return Result.failure(IllegalStateException("Classification Prompt has no output classes."))
        }
        val loaded = loadLocalLlm().getOrElse { return Result.failure(it) }
        LocalLlmBatchClassifier.findPromptProblem(loaded.kind, configuration.classes)
            ?.let { return Result.failure(IllegalStateException(it)) }
        val options = LocalLlmGenerationOptions(contextSize = loaded.contextSize)
        return Result.success(
            PreparedClassifier(loaded.modelName.ifBlank { configuration.modelName }) { text ->
                val classification = LocalLlmBatchClassifier.classifyUnit(
                    instructions = configuration.instructions,
                    classes = configuration.classes,
                    contentUnitText = text,
                    kind = loaded.kind,
                    model = localLlm,
                    options = options,
                )
                Result.success(UnitResult.Prediction(classification))
            },
        )
    }
}
