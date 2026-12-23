package com.screen.classifier.classification

import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalLlmUnitClassification
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass

/** The classifier a Classification Run uses, fixed when the run is requested. */
sealed interface ClassifierConfiguration {
    /** File name of the model. */
    val modelName: String

    data class ZeroShot(
        override val modelName: String,
        val candidateLabels: List<String>,
        val hypothesisTemplate: String,
    ) : ClassifierConfiguration

    data class LocalLlm(
        override val modelName: String,
        val promptId: Long?,
        val promptName: String,
        val instructions: String,
        val classes: List<ClassificationPromptClass>,
        val negativeClassLabel: String?,
    ) : ClassifierConfiguration {
        constructor(modelName: String, prompt: ClassificationPrompt) : this(
            modelName = modelName,
            promptId = prompt.id.takeIf { it > 0L },
            promptName = prompt.name,
            instructions = prompt.instructions,
            classes = prompt.classes,
            negativeClassLabel = prompt.negativeClassLabel,
        )
    }
}

data class ClassifiableUnit(
    val id: Long,
    val text: String,
)

sealed interface UnitResult {
    data class Scores(val scores: List<LabelScore>) : UnitResult
    data class Prediction(val classification: LocalLlmUnitClassification) : UnitResult
}

data class StoredClassificationRun(
    val id: Long,
    val targetId: Long,
    val configuration: ClassifierConfiguration,
    /** Queued or running, as opposed to completed, cancelled or failed. */
    val isInProgress: Boolean,
)

/**
 * Stores the Classification Runs of one kind of target, such as Sessions.
 *
 * A run that has ended never changes status again, so every status change here applies only to a run
 * still in progress. That is what keeps a cancelled run cancelled while its worker is stopping.
 */
interface ClassificationRunStore {
    suspend fun getUnits(targetId: Long): List<ClassifiableUnit>

    /** Creates a queued run and, in the same transaction, cancels the target's other runs in progress. */
    suspend fun createQueuedRun(
        targetId: Long,
        configuration: ClassifierConfiguration,
        totalUnits: Int,
    ): Long

    suspend fun getRun(runId: Long): StoredClassificationRun?

    suspend fun getClassifiedUnitIds(runId: Long): Set<Long>

    /** When the run stored its first result, or null if it has none. */
    suspend fun getFirstResultMillis(runId: Long): Long?

    /** Cancels every run of the target still in progress, keeping its progress. */
    suspend fun cancelRunsInProgress(targetId: Long)

    /** Returns a running run to the queue, keeping its progress. */
    suspend fun requeueRun(runId: Long)

    /** Returns false if the run has already ended. */
    suspend fun startRun(runId: Long, modelName: String, processedUnits: Int, totalUnits: Int): Boolean

    suspend fun recordResult(
        run: StoredClassificationRun,
        unitId: Long,
        result: UnitResult,
        processedUnits: Int,
    )

    /** Returns false if the run has already ended. */
    suspend fun completeRun(runId: Long): Boolean

    /** Keeps the run's progress. Returns false if the run has already ended. */
    suspend fun failRun(runId: Long, errorMessage: String): Boolean
}
