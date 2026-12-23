package com.screen.classifier.session

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.classification.ClassificationOutcome
import com.screen.classifier.classification.ClassificationRuns
import com.screen.classifier.classification.WorkManagerClassificationQueue

class SessionClassificationWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val runId = inputData.getLong(WorkManagerClassificationQueue.KEY_RUN_ID, -1L)
        return when (val outcome = runsProvider(applicationContext).execute(runId)) {
            is ClassificationOutcome.Failed ->
                Result.failure(workDataOf(KEY_ERROR_MESSAGE to outcome.errorMessage))
            ClassificationOutcome.Completed, ClassificationOutcome.AlreadyEnded -> Result.success()
        }
    }

    companion object {
        const val WORK_NAME = "session_classification"
        const val KEY_ERROR_MESSAGE = "error_message"

        @Volatile
        internal var runsProvider: (Context) -> ClassificationRuns = ::defaultRuns

        internal fun resetRunsProvider() {
            runsProvider = ::defaultRuns
        }

        private fun defaultRuns(context: Context): ClassificationRuns =
            (context.applicationContext as ClassifierApplication).sessionClassificationRuns
    }
}
