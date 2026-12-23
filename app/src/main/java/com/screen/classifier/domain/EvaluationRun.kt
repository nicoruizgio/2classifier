package com.screen.classifier.domain

enum class ClassifierBackendType {
    ONNX,
    LOCAL_LLM;

    companion object {
        fun fromStorageValue(raw: String): ClassifierBackendType =
            entries.firstOrNull { it.name == raw } ?: ONNX
    }
}

enum class LlmParseStatus {
    VALID,
    INVALID_OUTPUT,
    INFERENCE_ERROR;

    val isValid: Boolean
        get() = this == VALID

    companion object {
        fun fromStorageValue(raw: String): LlmParseStatus =
            entries.firstOrNull { it.name == raw } ?: INVALID_OUTPUT
    }
}

data class EvaluationRun(
    val id: Long,
    val datasetId: Long,
    val backendType: ClassifierBackendType,
    val modelName: String,
    val candidateLabels: List<String> = emptyList(),
    val hypothesisTemplate: String? = null,
    val promptId: Long? = null,
    val promptName: String? = null,
    val promptInstructions: String? = null,
    val promptClasses: List<ClassificationPromptClass> = emptyList(),
    val negativeClassLabel: String? = null,
    val status: EvaluationClassificationStatus = EvaluationClassificationStatus.NOT_CLASSIFIED,
    val processedUnits: Int = 0,
    val totalUnits: Int = 0,
    val createdAtMillis: Long = 0L,
    val completedAtMillis: Long? = null,
    val lastError: String? = null,
) {
    val isOnnx: Boolean
        get() = backendType == ClassifierBackendType.ONNX

    val isLlm: Boolean
        get() = backendType == ClassifierBackendType.LOCAL_LLM

    val effectiveLabels: List<String>
        get() = if (isLlm) {
            promptClasses.map { it.label }
        } else {
            candidateLabels
        }

    val progressFraction: Float
        get() = if (totalUnits <= 0) 0f else (processedUnits.toFloat() / totalUnits.toFloat()).coerceIn(0f, 1f)
}

data class EvaluationLlmPrediction(
    val id: Long,
    val runId: Long,
    val datasetId: Long,
    val unitId: Long,
    val predictedCode: String?,
    val predictedLabel: String?,
    val rawOutput: String,
    val parseStatus: LlmParseStatus,
    val scoredAtMillis: Long,
    val classProbabilities: List<ClassProbability> = emptyList(),
)
