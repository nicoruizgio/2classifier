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
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.generativeLlm
import com.screen.classifier.classifier.ZeroShotClassificationResult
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
        interruptRun(datasetId)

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
        val worker = llmWorker(datasetId, completedRun.promptId!!) {
            Result.failure(IllegalStateException("Model failed to load."))
        }

        assertTrue(worker.doWork() is ListenableWorker.Result.Failure)

        assertEquals(listOf(completedRun), repository.getRuns(datasetId))
        val dataset = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.FAILED, dataset.classificationStatus)
        assertEquals("Model failed to load.", dataset.lastError)
    }

    @Test
    fun restartedOnnxJobCancelsInterruptedRunAndCompletesNewRun() = runTest {
        val datasetId = createDataset()
        val completedRun = completeRun(datasetId)
        val interruptedRun = interruptRun(datasetId)

        assertTrue(onnxWorker(datasetId).doWork() is ListenableWorker.Result.Success)

        assertNewRunCompleted(datasetId, previousRuns = listOf(interruptedRun.cancelled(), completedRun))
    }

    @Test
    fun restartedLlmJobCancelsInterruptedRunAndCompletesNewRun() = runTest {
        val datasetId = createDataset()
        val completedRun = completeRun(datasetId)
        val interruptedRun = interruptRun(datasetId)
        val worker = llmWorker(datasetId, completedRun.promptId!!) {
            Result.success(LocalLlmStatus.Loaded("model.gguf", contextSize = 2048, kind = LocalLlmModelKind.GENERATIVE))
        }

        assertTrue(worker.doWork() is ListenableWorker.Result.Success)

        assertNewRunCompleted(datasetId, previousRuns = listOf(interruptedRun.cancelled(), completedRun))
    }

    @Test
    fun restartedJobFailingToLoadModelKeepsInterruptedRunProgress() = runTest {
        val datasetId = createDataset()
        val interruptedRun = interruptRun(datasetId)
        val worker = llmWorker(datasetId, createPrompt().id) {
            Result.failure(IllegalStateException("Model failed to load."))
        }

        assertTrue(worker.doWork() is ListenableWorker.Result.Failure)

        assertEquals(listOf(interruptedRun.cancelled()), repository.getRuns(datasetId))
        assertEquals(
            EvaluationClassificationStatus.FAILED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )
    }

    @Test
    fun oneCancelWhileRestartedJobLoadsModelLeavesDatasetCancelled() = runTest {
        val datasetId = createDataset()
        val interruptedRun = interruptRun(datasetId)
        val loadingModel = CompletableDeferred<Unit>()
        val worker = llmWorker(datasetId, createPrompt().id) {
            loadingModel.complete(Unit)
            awaitCancellation()
        }
        val job = launch { worker.doWork() }
        loadingModel.await()

        scheduler().cancelClassification(datasetId)
        job.cancelAndJoin()

        assertEquals(
            EvaluationClassificationStatus.CANCELLED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )
        assertEquals(listOf(interruptedRun.cancelled()), repository.getRuns(datasetId))
    }

    @Test
    fun cancelJustBeforeWorkerStartsLeavesDatasetCancelled() = runTest {
        holdEnqueuedWork()
        val datasetId = createDataset()
        val promptId = createPrompt().id
        val loadingModel = CompletableDeferred<Unit>()
        val worker = llmWorker(datasetId, promptId) {
            loadingModel.complete(Unit)
            awaitCancellation()
        }
        scheduler().enqueueLlmClassification(datasetId, promptId)
        scheduler().cancelClassification(datasetId)

        val job = launch { worker.doWork() }
        loadingModel.await()
        job.cancelAndJoin()

        assertEquals(
            EvaluationClassificationStatus.CANCELLED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )
        assertEquals(emptyList<EvaluationRun>(), repository.getRuns(datasetId))
    }

    @Test
    fun cancelWhileNewOnnxJobIsQueuedKeepsInterruptedRunProgress() = runTest {
        assertCancelWhileQueuedKeepsInterruptedRunProgress { enqueueClassification(it) }
    }

    @Test
    fun cancelWhileNewLlmJobIsQueuedKeepsInterruptedRunProgress() = runTest {
        val promptId = createPrompt().id
        assertCancelWhileQueuedKeepsInterruptedRunProgress { enqueueLlmClassification(it, promptId) }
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

    private fun onnxWorker(datasetId: Long): EvaluationClassificationWorker {
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { text, _, hypothesisTemplate ->
                    val scores = listOf(LabelScore("political", 0.9f))
                    Result.success(ZeroShotClassificationResult(text, hypothesisTemplate, scores))
                },
            )
        }
        return TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(workDataOf(EvaluationClassificationWorker.KEY_DATASET_ID to datasetId))
            .build()
    }

    private fun llmWorker(
        datasetId: Long,
        promptId: Long,
        prepareLlm: suspend () -> Result<LocalLlmStatus.Loaded>,
    ): EvaluationClassificationWorker {
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ -> error("Not used by Local LLM runs.") },
                promptRepository = ClassificationPromptRepository(database.classificationPromptDao()),
                localLlm = generativeLlm { _, _, _ -> LocalLlmGenerationResult.Success("1") },
                prepareLlm = prepareLlm,
            )
        }
        return TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
                    EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
                    EvaluationClassificationWorker.KEY_PROMPT_ID to promptId,
                ),
            )
            .build()
    }

    /** Leaves a run as the app dying after one unit does: RUNNING, with no active worker. */
    private suspend fun interruptRun(datasetId: Long): EvaluationRun {
        val runId = repository.beginClassificationRun(datasetId)
        database.evaluationDatasetDao().updateRunProcessedUnits(runId, processedUnits = 1)
        database.evaluationDatasetDao().updateClassifiedUnitCount(datasetId, classifiedUnitCount = 1)
        val run = repository.getRun(runId)!!
        assertEquals(EvaluationClassificationStatus.RUNNING, run.status)
        assertEquals(1, run.processedUnits)
        return run
    }

    private fun EvaluationRun.cancelled() = copy(status = EvaluationClassificationStatus.CANCELLED)

    private suspend fun assertNewRunCompleted(datasetId: Long, previousRuns: List<EvaluationRun>) {
        val runs = repository.getRuns(datasetId)
        assertEquals(previousRuns, runs.drop(1))
        assertEquals(EvaluationClassificationStatus.COMPLETED, runs.first().status)
        assertEquals(2, runs.first().processedUnits)
        assertEquals(
            EvaluationClassificationStatus.COMPLETED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )
    }

    private suspend fun completeRun(datasetId: Long): EvaluationRun {
        runner(repository).runLlm(datasetId, createPrompt(), modelName = "model.gguf")
        val run = repository.getRuns(datasetId).single()
        assertEquals(EvaluationClassificationStatus.COMPLETED, run.status)
        assertEquals(2, run.processedUnits)
        assertNotNull(run.completedAtMillis)
        return run
    }

    private suspend fun assertCancelWhileQueuedKeepsInterruptedRunProgress(
        enqueue: suspend EvaluationWorkScheduler.(datasetId: Long) -> Unit,
    ) {
        holdEnqueuedWork()
        val datasetId = createDataset()
        val interruptedRun = interruptRun(datasetId)

        scheduler().enqueue(datasetId)
        assertEquals(listOf(interruptedRun.cancelled()), repository.getRuns(datasetId))
        assertEquals(
            EvaluationClassificationStatus.QUEUED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )

        scheduler().cancelClassification(datasetId)
        assertEquals(listOf(interruptedRun.cancelled()), repository.getRuns(datasetId))
        assertEquals(
            EvaluationClassificationStatus.CANCELLED,
            repository.getDataset(datasetId)!!.classificationStatus,
        )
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
        localLlm = generativeLlm { _, _, _ -> LocalLlmGenerationResult.Success("1") },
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
