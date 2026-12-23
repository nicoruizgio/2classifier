package com.screen.classifier.evaluation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.data.local.EvaluationDatasetDao
import com.screen.classifier.data.local.EvaluationRunEntity
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private typealias RunEvaluation = suspend EvaluationClassificationRunner.(
    datasetId: Long,
    onProgress: suspend (Int, Int) -> Unit,
) -> Unit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvaluationClassificationCancellationTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var repository: EvaluationDatasetRepository

    private val runOnnx: RunEvaluation = { datasetId, onProgress ->
        run(datasetId = datasetId, onProgress = onProgress)
    }
    private val runLlm: RunEvaluation = { datasetId, onProgress ->
        runLlm(
            datasetId = datasetId,
            prompt = createPrompt(),
            modelName = "model.gguf",
            onProgress = onProgress,
        )
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = EvaluationDatasetRepository(database.evaluationDatasetDao())
    }

    @After
    fun tearDown() {
        EvaluationClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun onnxRunCancelledDuringFirstProgressUpdateEndsCancelled() = runTest {
        assertCancelledDuringFirstProgressUpdate(runOnnx)
    }

    @Test
    fun llmRunCancelledDuringFirstProgressUpdateEndsCancelled() = runTest {
        assertCancelledDuringFirstProgressUpdate(runLlm)
    }

    @Test
    fun onnxRunCancelledWhileRunningStatusIsWrittenEndsCancelled() = runTest {
        assertCancelledWhileRunningStatusIsWritten(runOnnx)
    }

    @Test
    fun llmRunCancelledWhileRunningStatusIsWrittenEndsCancelled() = runTest {
        assertCancelledWhileRunningStatusIsWritten(runLlm)
    }

    @Test
    fun cancelClearsRunningRunWithNoActiveWorkAndKeepsItsProgress() = runTest {
        val datasetId = createDataset()
        val runId = repository.beginClassificationRun(datasetId)
        database.evaluationDatasetDao().updateRunProcessedUnits(runId, processedUnits = 1)
        database.evaluationDatasetDao().updateClassifiedUnitCount(datasetId, classifiedUnitCount = 1)

        scheduler().cancelClassification(datasetId)

        assertLatestRunCancelled(datasetId, processedUnits = 1)
    }

    @Test
    fun cancelLeavesRunningRunToItsActiveWorker() = runTest {
        val datasetId = createDataset()
        val classifying = CompletableDeferred<Unit>()
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ ->
                    classifying.complete(Unit)
                    awaitCancellation()
                },
            )
        }
        val worker = TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(workDataOf(EvaluationClassificationWorker.KEY_DATASET_ID to datasetId))
            .build()
        val job = launch { worker.doWork() }
        classifying.await()

        scheduler().cancelClassification(datasetId)
        assertEquals(EvaluationClassificationStatus.RUNNING, repository.getLatestRun(datasetId)!!.status)

        job.cancelAndJoin()
        assertLatestRunCancelled(datasetId, processedUnits = 0)
    }

    @Test
    fun cancelWhileQueuedLeavesPreviousCompletedRunUntouched() = runTest {
        holdEnqueuedWork()
        var workerStarted = false
        EvaluationClassificationWorker.dependenciesProvider = {
            workerStarted = true
            error("Enqueued work must not run in this test.")
        }
        val datasetId = createDataset()
        val completedRun = completeRun(datasetId)
        scheduler().enqueueClassification(datasetId)
        assertEquals(
            EvaluationClassificationStatus.QUEUED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )

        scheduler().cancelClassification(datasetId)

        assertFalse(workerStarted)
        assertEquals(WorkInfo.State.CANCELLED, workState(datasetId))
        assertEquals(listOf(completedRun), repository.getRuns(datasetId))
        val dataset = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.CANCELLED, dataset.classificationStatus)
        assertEquals(0, dataset.classifiedUnitCount)
    }

    @Test
    fun modelLoadFailureLeavesPreviousCompletedRunUntouched() = runTest {
        val datasetId = createDataset()
        val completedRun = completeRun(datasetId)
        repository.markQueued(datasetId)
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ -> error("Not used by Local LLM runs.") },
                promptRepository = ClassificationPromptRepository(database.classificationPromptDao()),
                prepareLlm = { Result.failure(IllegalStateException("Model failed to load.")) },
            )
        }
        val worker = TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
                    EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
                    EvaluationClassificationWorker.KEY_PROMPT_ID to completedRun.promptId,
                ),
            )
            .build()

        assertTrue(worker.doWork() is ListenableWorker.Result.Failure)

        assertEquals(listOf(completedRun), repository.getRuns(datasetId))
        val dataset = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.FAILED, dataset.classificationStatus)
        assertEquals("Model failed to load.", dataset.lastError)
    }

    /** Gives WorkManager an executor that never runs its tasks, so an enqueued worker never starts. */
    private fun holdEnqueuedWork() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor { }.build(),
        )
    }

    private fun workState(datasetId: Long): WorkInfo.State =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(WorkManagerEvaluationWorkScheduler.uniqueWorkName(datasetId))
            .get()
            .single()
            .state

    private suspend fun completeRun(datasetId: Long): EvaluationRun {
        runner(repository).runLlm(datasetId, createPrompt(), modelName = "model.gguf")
        val run = repository.getRuns(datasetId).single()
        assertEquals(EvaluationClassificationStatus.COMPLETED, run.status)
        assertEquals(2, run.processedUnits)
        assertNotNull(run.completedAtMillis)
        return run
    }

    private suspend fun TestScope.assertCancelledDuringFirstProgressUpdate(runEvaluation: RunEvaluation) {
        val datasetId = createDataset()
        val rethrown = runAndCatchCancellation {
            runner(repository).runEvaluation(datasetId) { _, _ ->
                currentCoroutineContext().cancel()
                awaitCancellation()
            }
        }

        assertTrue(rethrown)
        assertLatestRunCancelled(datasetId, processedUnits = 0)
    }

    private suspend fun TestScope.assertCancelledWhileRunningStatusIsWritten(runEvaluation: RunEvaluation) {
        val datasetId = createDataset()
        val dao = CancelAfterRunInsertDao(database.evaluationDatasetDao())
        val rethrown = runAndCatchCancellation(onStart = { dao.cancelRun = it }) {
            runner(EvaluationDatasetRepository(dao)).runEvaluation(datasetId) { _, _ -> }
        }

        assertTrue(rethrown)
        assertLatestRunCancelled(datasetId, processedUnits = 0)
    }

    private suspend fun TestScope.runAndCatchCancellation(
        onStart: (cancel: () -> Unit) -> Unit = {},
        block: suspend () -> Unit,
    ): Boolean {
        var rethrown = false
        val job = launch {
            val context = currentCoroutineContext()
            onStart { context.cancel() }
            try {
                block()
            } catch (cancelled: CancellationException) {
                rethrown = true
                throw cancelled
            }
        }
        job.join()
        return rethrown
    }

    private suspend fun assertLatestRunCancelled(datasetId: Long, processedUnits: Int) {
        val run = repository.getLatestRun(datasetId)!!
        assertEquals(EvaluationClassificationStatus.CANCELLED, run.status)
        assertEquals(processedUnits, run.processedUnits)

        val dataset = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.CANCELLED, dataset.classificationStatus)
        assertEquals(processedUnits, dataset.classifiedUnitCount)
    }

    private fun scheduler() = WorkManagerEvaluationWorkScheduler(context, repository)

    private fun runner(repository: EvaluationDatasetRepository) = EvaluationClassificationRunner(
        repository = repository,
        generateLlm = { _, _, _ -> LocalLlmGenerationResult.Success("1") },
    )

    private suspend fun createDataset(): Long {
        val csv = """
            text,labels
            "Post one.",political
            "Post two.",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        return repository.importDataset("Cancel at start", "cancel.csv", parsed)
    }

    private suspend fun createPrompt(): ClassificationPrompt =
        ClassificationPromptRepository(database.classificationPromptDao()).createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify the text.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )

    /** Cancels the run once it is stored as RUNNING, before the runner learns its id. */
    private class CancelAfterRunInsertDao(
        private val delegate: EvaluationDatasetDao,
    ) : EvaluationDatasetDao by delegate {
        lateinit var cancelRun: () -> Unit

        override suspend fun insertRun(run: EvaluationRunEntity): Long {
            val runId = delegate.insertRun(run)
            cancelRun()
            currentCoroutineContext().ensureActive()
            return runId
        }
    }
}
