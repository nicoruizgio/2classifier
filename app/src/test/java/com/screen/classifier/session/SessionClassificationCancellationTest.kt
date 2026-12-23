package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.data.local.SessionClassificationDao
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.domain.SessionClassificationStatus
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionClassificationCancellationTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        classificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
    }

    @After
    fun tearDown() {
        SessionClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun onnxRunCancelledDuringFirstProgressUpdateEndsCancelled() = runTest {
        assertCancelledDuringFirstProgressUpdate(createOnnxRun(createSession()))
    }

    @Test
    fun llmRunCancelledDuringFirstProgressUpdateEndsCancelled() = runTest {
        assertCancelledDuringFirstProgressUpdate(createLlmRun(createSession()))
    }

    @Test
    fun onnxRunCancelledWhileRunningStatusIsWrittenEndsCancelled() = runTest {
        assertCancelledWhileRunningStatusIsWritten(createOnnxRun(createSession()))
    }

    @Test
    fun llmRunCancelledWhileRunningStatusIsWrittenEndsCancelled() = runTest {
        assertCancelledWhileRunningStatusIsWritten(createLlmRun(createSession()))
    }

    @Test
    fun cancelClearsRunningRunWithNoActiveWorkAndKeepsItsProgress() = runTest {
        val sessionId = createSession()
        val runId = createOnnxRun(sessionId)
        classificationRepository.markRunRunning(runId, totalUnits = 2)
        database.sessionClassificationDao().updateRunProcessedUnits(runId, processedUnits = 1)

        scheduler().cancelClassification(sessionId)

        val run = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.CANCELLED, run.status)
        assertEquals(1, run.processedUnits)
        assertEquals(2, run.totalUnits)
    }

    @Test
    fun cancelLeavesRunningRunToItsActiveWorker() = runTest {
        val sessionId = createSession()
        val runId = createOnnxRun(sessionId)
        val classifying = CompletableDeferred<Unit>()
        SessionClassificationWorker.dependenciesProvider = {
            SessionWorkerDependencies(
                contentUnitRepository = contentUnitRepository,
                classificationRepository = classificationRepository,
                classifyUnit = { _, _, _ ->
                    classifying.complete(Unit)
                    awaitCancellation()
                },
            )
        }
        val worker = TestListenableWorkerBuilder<SessionClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    SessionClassificationWorker.KEY_SESSION_ID to sessionId,
                    SessionClassificationWorker.KEY_RUN_ID to runId,
                ),
            )
            .build()
        val job = launch { worker.doWork() }
        classifying.await()

        scheduler().cancelClassification(sessionId)
        assertEquals(SessionClassificationStatus.RUNNING, classificationRepository.getRun(runId)!!.status)

        job.cancelAndJoin()
        assertEquals(SessionClassificationStatus.CANCELLED, classificationRepository.getRun(runId)!!.status)
    }

    private suspend fun TestScope.assertCancelledDuringFirstProgressUpdate(runId: Long) {
        val rethrown = runAndCatchCancellation {
            runner(classificationRepository).run(runId) { _, _ ->
                currentCoroutineContext().cancel()
                awaitCancellation()
            }
        }

        assertTrue(rethrown)
        assertCancelledBeforeAnyUnit(runId)
    }

    private suspend fun TestScope.assertCancelledWhileRunningStatusIsWritten(runId: Long) {
        val dao = CancelAfterRunningWriteDao(database.sessionClassificationDao())
        val rethrown = runAndCatchCancellation(onStart = { dao.cancelRun = it }) {
            runner(SessionClassificationRepository(dao)).run(runId)
        }

        assertTrue(rethrown)
        assertCancelledBeforeAnyUnit(runId)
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

    private suspend fun assertCancelledBeforeAnyUnit(runId: Long) {
        val run = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.CANCELLED, run.status)
        assertEquals(0, run.processedUnits)
        assertEquals(2, run.totalUnits)
    }

    private fun scheduler() = WorkManagerSessionClassificationScheduler(
        context = context,
        contentUnitRepository = contentUnitRepository,
        classificationRepository = classificationRepository,
    )

    private fun runner(repository: SessionClassificationRepository) = SessionClassificationRunner(
        contentUnitRepository = contentUnitRepository,
        classificationRepository = repository,
        generateLlm = { _, _, _ -> LocalLlmGenerationResult.Success("1") },
    )

    private suspend fun createSession(): Long {
        val session = SessionRepository(database.sessionDao()).startSession(startedAtMillis = 1_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Unit 1", "a", false),
                ParsedContentUnit(ContentType.FEED_POST, "Unit 2", "b", false),
            ),
            capturedAtMillis = 2_000L,
        )
        return session.id
    }

    private suspend fun createOnnxRun(sessionId: Long): Long = classificationRepository.createQueuedRun(
        sessionId = sessionId,
        modelName = "model.onnx",
        hypothesisTemplate = "This text is about {}.",
        labels = listOf("political"),
        totalUnits = 2,
    )

    private suspend fun createLlmRun(sessionId: Long): Long = classificationRepository.createQueuedLlmRun(
        sessionId = sessionId,
        modelName = "model.gguf",
        promptId = null,
        promptName = "Political Binary",
        promptInstructions = "Classify the text.",
        promptClasses = listOf(
            ClassificationPromptClass("political", "1"),
            ClassificationPromptClass("non-political", "2"),
        ),
        negativeClassLabel = "non-political",
        totalUnits = 2,
    )

    /** Cancels the run once its RUNNING status is stored, before the write returns to the runner. */
    private class CancelAfterRunningWriteDao(
        private val delegate: SessionClassificationDao,
    ) : SessionClassificationDao by delegate {
        lateinit var cancelRun: () -> Unit

        override suspend fun updateRunState(
            runId: Long,
            status: String,
            processedUnits: Int,
            totalUnits: Int,
            completedAtMillis: Long?,
            lastError: String?,
        ) {
            delegate.updateRunState(runId, status, processedUnits, totalUnits, completedAtMillis, lastError)
            if (status == SessionClassificationStatus.RUNNING.name) {
                cancelRun()
                currentCoroutineContext().ensureActive()
            }
        }
    }
}
