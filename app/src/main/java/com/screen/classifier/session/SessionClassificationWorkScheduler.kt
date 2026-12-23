package com.screen.classifier.session

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.SessionClassificationStatus

interface SessionClassificationWorkScheduler {
    suspend fun enqueueClassification(
        sessionId: Long,
        modelName: String,
        candidateLabels: List<String>,
        hypothesisTemplate: String,
    ): Long

    suspend fun enqueueLlmClassification(
        sessionId: Long,
        modelName: String,
        prompt: ClassificationPrompt,
    ): Long {
        throw UnsupportedOperationException("Local LLM session scheduling is not configured.")
    }

    suspend fun cancelClassification(sessionId: Long)
}

class WorkManagerSessionClassificationScheduler(
    private val context: Context,
    private val contentUnitRepository: ContentUnitRepository,
    private val classificationRepository: SessionClassificationRepository,
) : SessionClassificationWorkScheduler {

    override suspend fun enqueueClassification(
        sessionId: Long,
        modelName: String,
        candidateLabels: List<String>,
        hypothesisTemplate: String,
    ): Long {
        val totalUnits = contentUnitRepository.getContentUnitsForSession(sessionId).size
        val runId = classificationRepository.createQueuedRun(
            sessionId = sessionId,
            modelName = modelName,
            hypothesisTemplate = hypothesisTemplate,
            labels = candidateLabels,
            totalUnits = totalUnits,
        )

        enqueueWorker(sessionId = sessionId, runId = runId)
        return runId
    }

    override suspend fun enqueueLlmClassification(
        sessionId: Long,
        modelName: String,
        prompt: ClassificationPrompt,
    ): Long {
        val totalUnits = contentUnitRepository.getContentUnitsForSession(sessionId).size
        val runId = classificationRepository.createQueuedLlmRun(
            sessionId = sessionId,
            modelName = modelName,
            prompt = prompt,
            totalUnits = totalUnits,
        )

        enqueueWorker(sessionId = sessionId, runId = runId)
        return runId
    }

    private fun enqueueWorker(sessionId: Long, runId: Long) {
        val request = OneTimeWorkRequestBuilder<SessionClassificationWorker>()
            .setInputData(
                workDataOf(
                    SessionClassificationWorker.KEY_SESSION_ID to sessionId,
                    SessionClassificationWorker.KEY_RUN_ID to runId,
                ),
            )
            .addTag(TAG_SESSION_CLASSIFICATION)
            .addTag(sessionTag(sessionId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(sessionId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override suspend fun cancelClassification(sessionId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(sessionId))
        // An active worker marks its own RUNNING run cancelled once it has stopped.
        val hasActiveWork = SessionClassificationWorker.activeSessions.isActive(sessionId)
        val latest = classificationRepository.getLatestRun(sessionId) ?: return
        val isStuck = latest.status == SessionClassificationStatus.RUNNING && !hasActiveWork
        if (latest.status == SessionClassificationStatus.QUEUED || isStuck) {
            classificationRepository.markRunCancelled(
                runId = latest.id,
                processedUnits = latest.processedUnits,
                totalUnits = latest.totalUnits,
            )
        }
    }

    companion object {
        const val TAG_SESSION_CLASSIFICATION = "session_classification"

        fun uniqueWorkName(sessionId: Long): String = "session_classification_$sessionId"

        fun sessionTag(sessionId: Long): String = "session_classification_$sessionId"
    }
}
