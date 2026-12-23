package com.screen.classifier.domain

import com.screen.classifier.export.SessionUnitExportMetadata

enum class SessionClassificationStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED;

    val isInProgress: Boolean
        get() = this == QUEUED || this == RUNNING

    companion object {
        fun fromStorageValue(raw: String): SessionClassificationStatus =
            entries.firstOrNull { it.name == raw } ?: FAILED
    }
}

data class SessionClassificationRun(
    val id: Long,
    val sessionId: Long,
    val modelName: String,
    val hypothesisTemplate: String,
    val labels: List<String>,
    val status: SessionClassificationStatus,
    val processedUnits: Int,
    val totalUnits: Int,
    val createdAtMillis: Long,
    val completedAtMillis: Long? = null,
    val lastError: String? = null,
    val backendType: ClassifierBackendType = ClassifierBackendType.ONNX,
    val promptId: Long? = null,
    val promptName: String? = null,
    val promptInstructions: String? = null,
    val promptClasses: List<ClassificationPromptClass> = emptyList(),
    val negativeClassLabel: String? = null,
) {
    val isOnnx: Boolean
        get() = backendType == ClassifierBackendType.ONNX

    val isLlm: Boolean
        get() = backendType == ClassifierBackendType.LOCAL_LLM

    val effectiveLabels: List<String>
        get() = if (isLlm) {
            promptClasses.map { it.label }
        } else {
            labels
        }

    val progressFraction: Float
        get() = if (totalUnits <= 0) 0f else (processedUnits.toFloat() / totalUnits.toFloat()).coerceIn(0f, 1f)
}

data class ContentUnitScore(
    val id: Long,
    val runId: Long,
    val sessionId: Long,
    val contentUnitId: Long,
    val label: String,
    val probability: Float,
    val scoredAtMillis: Long,
)

data class ContentUnitLlmPrediction(
    val id: Long,
    val runId: Long,
    val sessionId: Long,
    val contentUnitId: Long,
    val predictedCode: String?,
    val predictedLabel: String?,
    val rawOutput: String,
    val parseStatus: LlmParseStatus,
    val scoredAtMillis: Long,
    val classProbabilities: List<ClassProbability> = emptyList(),
)

object SessionClassificationDefaults {
    const val DEFAULT_CANDIDATE_LABELS_TEXT = "politics"
    val DEFAULT_CANDIDATE_LABELS: List<String> = listOf("politics")
    const val DEFAULT_HYPOTHESIS_TEMPLATE = "This text is about {}."
    const val DEFAULT_THRESHOLD = 0.5f

    fun parseCandidateLabels(raw: String): List<String> =
        raw.split(',', ';', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun removeCandidateLabel(raw: String, labelToRemove: String): String =
        parseCandidateLabels(raw)
            .filterNot { it == labelToRemove }
            .joinToString(", ")
}

/**
 * Computes predicted labels instantaneously from stored raw probability scores
 * at any confidence threshold without re-running ONNX inference.
 */
object ThresholdEvaluator {

    fun predictedLabels(
        scores: List<ContentUnitScore>,
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
    ): List<String> = scores
        .filter { it.probability >= threshold }
        .sortedByDescending { it.probability }
        .map { it.label }

    fun buildExportMetadata(
        scores: List<ContentUnitScore>,
        threshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
    ): Map<Long, SessionUnitExportMetadata> {
        if (scores.isEmpty()) return emptyMap()
        return scores.groupBy { it.contentUnitId }.mapValues { (_, unitScores) ->
            SessionUnitExportMetadata(
                predictedLabels = predictedLabels(unitScores, threshold),
                labelScores = unitScores.associate { it.label to it.probability },
            )
        }
    }
}
