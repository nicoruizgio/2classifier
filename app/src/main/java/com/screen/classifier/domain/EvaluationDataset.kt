package com.screen.classifier.domain

import com.screen.classifier.classifier.ZeroShotClassifier

enum class EvaluationDatasetSourceType {
    CSV,
    SESSIONS;

    companion object {
        fun fromStorageValue(raw: String): EvaluationDatasetSourceType =
            entries.firstOrNull { it.name == raw } ?: CSV
    }
}

enum class EvaluationClassificationStatus {
    NOT_CLASSIFIED,
    QUEUED,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED;

    val isInProgress: Boolean
        get() = this == QUEUED || this == RUNNING

    companion object {
        fun fromStorageValue(raw: String): EvaluationClassificationStatus =
            entries.firstOrNull { it.name == raw } ?: NOT_CLASSIFIED
    }
}

data class EvaluationDataset(
    val id: Long,
    val name: String,
    val sourceFileName: String?,
    val importedAtMillis: Long,
    val unitCount: Int,
    val candidateLabels: List<String>,
    val hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    val classificationStatus: EvaluationClassificationStatus = EvaluationClassificationStatus.NOT_CLASSIFIED,
    val classifiedUnitCount: Int = 0,
    val classifiedAtMillis: Long? = null,
    val lastError: String? = null,
    val sourceType: EvaluationDatasetSourceType = EvaluationDatasetSourceType.CSV,
    val sessionCount: Int = 0,
    val labeledUnitCount: Int = unitCount,
    /** Whether any Evaluation Run of this dataset has stored predictions, whatever its status. */
    val hasResults: Boolean = false,
) {
    val isSessionBacked: Boolean
        get() = sourceType == EvaluationDatasetSourceType.SESSIONS

    val progressFraction: Float
        get() = if (unitCount <= 0) 0f else (classifiedUnitCount.toFloat() / unitCount.toFloat()).coerceIn(0f, 1f)

    /**
     * Whether this dataset's status describes [latestRun], its newest Evaluation Run. A run and its
     * dataset are updated together, while an evaluation that ends before creating a run changes only
     * the dataset.
     */
    fun hasStatusOf(latestRun: EvaluationRun): Boolean =
        classificationStatus == latestRun.status &&
            classifiedUnitCount == latestRun.processedUnits &&
            lastError == latestRun.lastError
}

data class EvaluationUnit(
    val id: Long,
    val datasetId: Long,
    val rowIndex: Int,
    val text: String,
    val groundTruthLabels: List<String>,
    val isLabeled: Boolean = true,
)

data class EvaluationScore(
    val id: Long,
    val runId: Long = 0,
    val datasetId: Long,
    val unitId: Long,
    val label: String,
    val probability: Float,
    val scoredAtMillis: Long,
)
