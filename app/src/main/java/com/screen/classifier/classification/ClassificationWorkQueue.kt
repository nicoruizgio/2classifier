package com.screen.classifier.classification

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf

/** Background work that executes Classification Runs, one at a time per target. */
interface ClassificationWorkQueue {
    /** Queues work for the run, replacing any work for the same target. */
    fun enqueue(targetId: Long, runId: Long)

    fun cancel(targetId: Long)
}

/**
 * @param workName prefix of the unique work names, which WorkManager persists across app updates.
 * @param workerClass a worker that executes the run whose id is stored under [KEY_RUN_ID].
 */
class WorkManagerClassificationQueue(
    private val context: Context,
    private val workName: String,
    private val workerClass: Class<out ListenableWorker>,
) : ClassificationWorkQueue {

    override fun enqueue(targetId: Long, runId: Long) {
        val request = OneTimeWorkRequest.Builder(workerClass)
            .setInputData(workDataOf(KEY_RUN_ID to runId))
            .addTag(workName)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(targetId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override fun cancel(targetId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(targetId))
    }

    fun uniqueWorkName(targetId: Long): String = "${workName}_$targetId"

    companion object {
        const val KEY_RUN_ID = "run_id"
    }
}
