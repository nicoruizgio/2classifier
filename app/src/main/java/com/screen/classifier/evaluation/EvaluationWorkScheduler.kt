package com.screen.classifier.evaluation

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.EvaluationClassificationStatus

interface EvaluationWorkScheduler {
    suspend fun enqueueClassification(
        datasetId: Long,
        hypothesisTemplate: String? = null,
    )

    suspend fun enqueueLlmClassification(
        datasetId: Long,
        promptId: Long,
        modelName: String? = null,
    ) {
        throw UnsupportedOperationException("Local LLM evaluation scheduling is not configured.")
    }

    suspend fun cancelClassification(datasetId: Long)
}

class WorkManagerEvaluationWorkScheduler(
    private val context: Context,
    private val repository: EvaluationDatasetRepository,
) : EvaluationWorkScheduler {

    override suspend fun enqueueClassification(
        datasetId: Long,
        hypothesisTemplate: String?,
    ) {
        repository.markQueued(datasetId)
        val inputData = workDataOf(
            EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
            EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.ONNX.name,
            EvaluationClassificationWorker.KEY_HYPOTHESIS_TEMPLATE to hypothesisTemplate,
        )
        val request = OneTimeWorkRequestBuilder<EvaluationClassificationWorker>()
            .setInputData(inputData)
            .addTag(TAG_EVALUATION_CLASSIFICATION)
            .addTag(datasetTag(datasetId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(datasetId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override suspend fun enqueueLlmClassification(
        datasetId: Long,
        promptId: Long,
        modelName: String?,
    ) {
        repository.markQueued(datasetId)
        val inputData = workDataOf(
            EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
            EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
            EvaluationClassificationWorker.KEY_PROMPT_ID to promptId,
            EvaluationClassificationWorker.KEY_MODEL_NAME to modelName,
        )
        val request = OneTimeWorkRequestBuilder<EvaluationClassificationWorker>()
            .setInputData(inputData)
            .addTag(TAG_EVALUATION_CLASSIFICATION)
            .addTag(datasetTag(datasetId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(datasetId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override suspend fun cancelClassification(datasetId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(datasetId))
        // An active worker marks its own RUNNING run cancelled once it has stopped.
        val hasActiveWork = EvaluationClassificationWorker.activeDatasets.isActive(datasetId)
        val current = repository.getDataset(datasetId) ?: return
        val status = current.classificationStatus
        val isStuck = status == EvaluationClassificationStatus.RUNNING && !hasActiveWork
        if (status == EvaluationClassificationStatus.QUEUED || isStuck) {
            repository.markCancelled(datasetId, current.classifiedUnitCount)
        }
    }

    companion object {
        const val TAG_EVALUATION_CLASSIFICATION = "evaluation_classification"

        fun uniqueWorkName(datasetId: Long): String = "evaluation_classification_$datasetId"

        fun datasetTag(datasetId: Long): String = "evaluation_dataset_$datasetId"
    }
}
