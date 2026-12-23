package com.screen.classifier.ui

import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationRun

/** Tells the user that the latest evaluation of an Evaluation Dataset failed or was cancelled. */
data class UnfinishedEvaluationNotice(
    val message: String,
    val isError: Boolean,
    /** Set when the results on screen come from an earlier Evaluation Run. */
    val earlierResultsNote: String? = null,
)

/**
 * @param latestRun the dataset's newest Evaluation Run, which may predate the latest evaluation.
 * @param shownRun the Evaluation Run whose results are on screen, or null when it has none.
 */
internal fun unfinishedEvaluationNotice(
    dataset: EvaluationDataset,
    latestRun: EvaluationRun?,
    shownRun: EvaluationRun?,
): UnfinishedEvaluationNotice? {
    val isError = when (dataset.classificationStatus) {
        EvaluationClassificationStatus.FAILED -> true
        EvaluationClassificationStatus.CANCELLED -> false
        else -> return null
    }
    val message = when {
        !isError -> "Latest evaluation was cancelled."
        dataset.lastError.isNullOrBlank() -> "Latest evaluation failed."
        else -> "Latest evaluation failed: ${dataset.lastError}"
    }
    val unfinishedRun = latestRun?.takeIf { dataset.hasStatusOf(it) }
    val isShowingEarlierRun = shownRun != null && shownRun.id != unfinishedRun?.id
    return UnfinishedEvaluationNotice(
        message = message,
        isError = isError,
        earlierResultsNote = if (isShowingEarlierRun) "The results shown are from an earlier run." else null,
    )
}
