package com.screen.classifier.classification

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.generativeLlm
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ContentType
import com.screen.classifier.session.SessionRunStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** The life of a Classification Run, for every kind of target and classifier. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
class ClassificationRunsTest(
    private val targetKind: TargetKind,
    private val backend: ClassifierBackendType,
) {
    enum class TargetKind { SESSION }

    /** What the database holds for a run, in terms every kind of target shares. */
    private data class RunState(
        val status: String,
        val processedUnits: Int,
        val totalUnits: Int = 3,
        val lastError: String? = null,
    )

    private class Target(
        val store: ClassificationRunStore,
        val create: suspend (texts: List<String>) -> Long,
        val state: suspend (runId: Long) -> RunState,
    )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun parameters(): List<Array<Any>> = TargetKind.entries.flatMap { target ->
            ClassifierBackendType.entries.map { backend -> arrayOf(target, backend) }
        }
    }

    private lateinit var database: AppDatabase
    private lateinit var target: Target
    private val queue = RecordingWorkQueue()

    private val classifiedTexts = mutableListOf<String>()
    private var installedModel = "model-a"
    private var loadError: Throwable? = null
    private var onLoad: suspend () -> Unit = {}
    private var onClassify: suspend (text: String) -> Unit = {}

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        target = when (targetKind) {
            TargetKind.SESSION -> sessionTarget()
        }
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun requestedRunIsQueuedAndCompletesWithAResultForEveryUnit() = runTest {
        val runId = runs().request(createTarget(), configuration())
        assertEquals(RunState("QUEUED", 0), target.state(runId))
        assertEquals(listOf(runId), queue.enqueuedRunIds.value)

        assertEquals(ClassificationOutcome.Completed, runs().execute(runId))

        assertEquals(RunState("COMPLETED", 3), target.state(runId))
        assertEquals(3, target.store.getClassifiedUnitIds(runId).size)
        assertEquals(UNITS, classifiedTexts)
    }

    @Test
    fun newRequestCancelsOnlyTheRunInProgressAndKeepsItsProgress() = runTest {
        val targetId = createTarget()
        val completedRunId = runs().request(targetId, configuration())
        runs().execute(completedRunId)
        val interruptedRunId = interruptedRun(targetId)
        val otherTargetsRunId = runs().request(createTarget(), configuration())

        val newRunId = runs().request(targetId, configuration())

        assertEquals(RunState("COMPLETED", 3), target.state(completedRunId))
        assertEquals(RunState("CANCELLED", 1), target.state(interruptedRunId))
        assertEquals(RunState("QUEUED", 0), target.state(newRunId))
        assertEquals(RunState("QUEUED", 0), target.state(otherTargetsRunId))
    }

    @Test
    fun runCancelledWhileQueuedIsNeverClassified() = runTest {
        val targetId = createTarget()
        val runId = runs().request(targetId, configuration())

        runs().cancel(targetId)

        assertEquals(listOf(targetId), queue.cancelledTargetIds.value)
        assertEquals(ClassificationOutcome.AlreadyEnded, runs().execute(runId))
        assertEquals(RunState("CANCELLED", 0), target.state(runId))
        assertTrue(classifiedTexts.isEmpty())
    }

    @Test
    fun runCancelledWhileClassifyingStaysCancelledOnceItsWorkerStops() = runTest {
        val targetId = createTarget()
        val runs = runs()
        val runId = runs.request(targetId, configuration())
        val worker = executeUntilSecondUnit(runs, runId)

        runs.cancel(targetId)
        assertEquals(RunState("CANCELLED", 1), target.state(runId))

        worker.cancelAndJoin()
        assertEquals(RunState("CANCELLED", 1), target.state(runId))
    }

    @Test
    fun runCancelledDuringItsLastUnitDoesNotComplete() = runTest {
        val targetId = createTarget()
        val runId = runs().request(targetId, configuration())
        onClassify = { text -> if (text == UNITS.last()) runs().cancel(targetId) }

        assertEquals(ClassificationOutcome.AlreadyEnded, runs().execute(runId))

        assertEquals("CANCELLED", target.state(runId).status)
    }

    @Test
    fun runLeftRunningByTheAppDyingCanBeCancelledAndKeepsItsProgress() = runTest {
        val targetId = createTarget()
        val runId = interruptedRun(targetId)

        runs().cancel(targetId)

        assertEquals(RunState("CANCELLED", 1), target.state(runId))
    }

    @Test
    fun cancelLeavesCompletedRunUntouched() = runTest {
        val targetId = createTarget()
        val runId = runs().request(targetId, configuration())
        runs().execute(runId)

        runs().cancel(targetId)

        assertEquals(RunState("COMPLETED", 3), target.state(runId))
    }

    @Test
    fun runWhoseWorkerIsStoppedReturnsToTheQueueAndResumes() = runTest {
        val runId = runs().request(createTarget(), configuration())
        executeUntilSecondUnit(runs(), runId).cancelAndJoin()
        assertEquals(RunState("QUEUED", 1), target.state(runId))

        classifiedTexts.clear()
        onClassify = {}
        assertEquals(ClassificationOutcome.Completed, runs().execute(runId))

        assertEquals(UNITS.drop(1), classifiedTexts)
        assertEquals(RunState("COMPLETED", 3), target.state(runId))
    }

    @Test
    fun runWhoseWorkerIsStoppedAsItStartsRunningReturnsToTheQueue() = runTest {
        val runId = runs().request(createTarget(), configuration())
        val started = CompletableDeferred<Unit>()
        val store = object : ClassificationRunStore by target.store {
            override suspend fun startRun(
                runId: Long,
                modelName: String,
                processedUnits: Int,
                totalUnits: Int,
            ): Boolean {
                target.store.startRun(runId, modelName, processedUnits, totalUnits)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val worker = launch { runs(store).execute(runId) }
        started.await()
        assertEquals(RunState("RUNNING", 0), target.state(runId))

        worker.cancelAndJoin()

        assertEquals(RunState("QUEUED", 0), target.state(runId))
    }

    @Test
    fun runLeftRunningByTheAppDyingResumes() = runTest {
        val runId = interruptedRun(createTarget())

        assertEquals(ClassificationOutcome.Completed, runs().execute(runId))

        assertEquals(UNITS.drop(1), classifiedTexts)
        assertEquals(RunState("COMPLETED", 3), target.state(runId))
    }

    @Test
    fun runInterruptedAfterItsLastUnitCompletesWithoutAModel() = runTest {
        val runId = interruptedRun(createTarget(), classifiedUnits = 3)
        loadError = IllegalStateException("No model.")
        installedModel = "model-b"

        assertEquals(ClassificationOutcome.Completed, runs().execute(runId))

        assertEquals(RunState("COMPLETED", 3), target.state(runId))
        assertTrue(classifiedTexts.isEmpty())
    }

    @Test
    fun interruptedRunFailsRatherThanMixTwoModels() = runTest {
        val runId = interruptedRun(createTarget())
        installedModel = "model-b"

        val outcome = runs().execute(runId) as ClassificationOutcome.Failed

        assertTrue(outcome.errorMessage.contains("model-a") && outcome.errorMessage.contains("model-b"))
        assertEquals(RunState("FAILED", 1, lastError = outcome.errorMessage), target.state(runId))
        assertTrue(classifiedTexts.isEmpty())
    }

    @Test
    fun runWithoutResultsUsesTheModelInstalledWhenItStarts() = runTest {
        val runId = runs().request(createTarget(), configuration())
        installedModel = "model-b"

        assertEquals(ClassificationOutcome.Completed, runs().execute(runId))

        assertEquals("model-b", target.store.getRun(runId)!!.configuration.modelName)
    }

    @Test
    fun interruptedRunKeepsItsProgressWhenTheModelFailsToLoad() = runTest {
        val runId = interruptedRun(createTarget())
        loadError = IllegalStateException("Model failed to load.")

        assertEquals(ClassificationOutcome.Failed("Model failed to load."), runs().execute(runId))

        assertEquals(RunState("FAILED", 1, lastError = "Model failed to load."), target.state(runId))
    }

    @Test
    fun interruptedRunIsQueuedWhileItsModelLoadsAndCanBeCancelled() = runTest {
        assumeTrue("The ONNX model loads with the first unit.", backend == ClassifierBackendType.LOCAL_LLM)
        val targetId = createTarget()
        val runId = interruptedRun(targetId)
        val loading = CompletableDeferred<Unit>()
        onLoad = {
            loading.complete(Unit)
            awaitCancellation()
        }
        val runs = runs()
        val worker = launch { runs.execute(runId) }
        loading.await()
        assertEquals(RunState("QUEUED", 1), target.state(runId))

        runs.cancel(targetId)
        worker.cancelAndJoin()

        assertEquals(RunState("CANCELLED", 1), target.state(runId))
    }

    @Test
    fun restartedWorkerWaitsForTheStoppedOne() = runTest {
        val runs = runs()
        val runId = runs.request(createTarget(), configuration())
        val classifying = CompletableDeferred<Unit>()
        val finishUnit = CompletableDeferred<Unit>()
        val overlapping = CompletableDeferred<Unit>()
        onClassify = {
            if (!classifying.complete(Unit) && !finishUnit.isCompleted) overlapping.complete(Unit)
            withContext(NonCancellable) { finishUnit.await() }
        }
        val stoppedWorker = launch { runs.execute(runId) }
        classifying.await()
        stoppedWorker.cancel()

        val restartedWorker = async { runs.execute(runId) }
        // Real time, because Room works on its own threads.
        val overlapped = withContext(Dispatchers.Default) { withTimeoutOrNull(500L) { overlapping.await() } }
        finishUnit.complete(Unit)

        assertNull(overlapped)
        assertEquals(ClassificationOutcome.Completed, restartedWorker.await())
        assertEquals(RunState("COMPLETED", 3), target.state(runId))
    }

    @Test
    fun runWithoutUnitsFails() = runTest {
        val runId = runs().request(target.create(emptyList()), configuration())

        assertTrue(runs().execute(runId) is ClassificationOutcome.Failed)

        assertEquals("FAILED", target.state(runId).status)
    }

    @Test
    fun runWithoutLabelsFails() = runTest {
        val configuration = when (val valid = configuration()) {
            is ClassifierConfiguration.ZeroShot -> valid.copy(candidateLabels = emptyList())
            is ClassifierConfiguration.LocalLlm -> valid.copy(classes = emptyList())
        }
        val runId = runs().request(createTarget(), configuration)

        assertTrue(runs().execute(runId) is ClassificationOutcome.Failed)

        assertEquals("FAILED", target.state(runId).status)
    }

    @Test
    fun errorOnOneUnitEndsAnOnnxRunButNotALocalLlmRun() = runTest {
        val runId = runs().request(createTarget(), configuration())
        onClassify = { text -> if (text == UNITS[1]) error("Inference failed.") }

        val outcome = runs().execute(runId)

        when (backend) {
            ClassifierBackendType.ONNX -> {
                assertEquals(ClassificationOutcome.Failed("Inference failed."), outcome)
                assertEquals(RunState("FAILED", 1, lastError = "Inference failed."), target.state(runId))
            }
            ClassifierBackendType.LOCAL_LLM -> {
                assertEquals(ClassificationOutcome.Completed, outcome)
                assertEquals(RunState("COMPLETED", 3), target.state(runId))
            }
        }
    }

    @Test
    fun runFailsWhenAResultCannotBeStored() = runTest {
        val runId = runs().request(createTarget(), configuration())
        val store = object : ClassificationRunStore by target.store {
            override suspend fun recordResult(
                run: StoredClassificationRun,
                unitId: Long,
                result: UnitResult,
                processedUnits: Int,
            ) = error("Disk full.")
        }

        assertEquals(ClassificationOutcome.Failed("Disk full."), runs(store).execute(runId))

        assertEquals(RunState("FAILED", 0, lastError = "Disk full."), target.state(runId))
    }

    private fun runs(store: ClassificationRunStore = target.store) = ClassificationRuns(store, engines(), queue)

    private fun engines() = fakeEngines(
        zeroShotModelName = installedModel,
        classifyZeroShot = { text, labels, template ->
            runCatching {
                loadError?.let { throw it }
                classified(text)
                ZeroShotClassificationResult(text, template, labels.map { LabelScore(it, 0.9f) })
            }
        },
        loadLocalLlm = {
            onLoad()
            loadError?.let { Result.failure(it) }
                ?: Result.success(LocalLlmStatus.Loaded(installedModel, 2048, LocalLlmModelKind.GENERATIVE))
        },
        localLlm = generativeLlm { input, _, _ ->
            classified(UNITS.first { it in input.unitSuffix })
            LocalLlmGenerationResult.Success("1")
        },
    )

    private suspend fun classified(text: String) {
        classifiedTexts += text
        onClassify(text)
    }

    private fun configuration(): ClassifierConfiguration = when (backend) {
        ClassifierBackendType.ONNX -> ClassifierConfiguration.ZeroShot(
            modelName = "model-a",
            candidateLabels = listOf("political", "economy"),
            hypothesisTemplate = "This text is about {}.",
        )
        ClassifierBackendType.LOCAL_LLM -> ClassifierConfiguration.LocalLlm(
            modelName = "model-a",
            promptId = null,
            promptName = "Political Binary",
            instructions = "Classify the text.",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
            negativeClassLabel = "non-political",
        )
    }

    private suspend fun createTarget(): Long = target.create(UNITS)

    /** Leaves a run as the app dying does: running in the database, with no worker. */
    private suspend fun interruptedRun(targetId: Long, classifiedUnits: Int = 1): Long {
        val store = target.store
        val runId = store.createQueuedRun(targetId, configuration(), UNITS.size)
        assertTrue(store.startRun(runId, "model-a", processedUnits = 0, totalUnits = UNITS.size))
        val result = when (backend) {
            ClassifierBackendType.ONNX -> scores("political" to 0.9f, "economy" to 0.1f)
            ClassifierBackendType.LOCAL_LLM -> prediction("1", "political")
        }
        store.getUnits(targetId).take(classifiedUnits).forEachIndexed { index, unit ->
            store.recordResult(store.getRun(runId)!!, unit.id, result, processedUnits = index + 1)
        }
        assertEquals(RunState("RUNNING", classifiedUnits), target.state(runId))
        return runId
    }

    private suspend fun TestScope.executeUntilSecondUnit(runs: ClassificationRuns, runId: Long) =
        CompletableDeferred<Unit>().let { reached ->
            onClassify = { text ->
                if (text == UNITS[1]) {
                    reached.complete(Unit)
                    awaitCancellation()
                }
            }
            launch { runs.execute(runId) }.also { reached.await() }
        }

    private fun sessionTarget(): Target {
        val contentUnits = ContentUnitRepository(database.contentUnitDao())
        val sessions = SessionRepository(database.sessionDao())
        return Target(
            store = SessionRunStore(database.sessionClassificationDao(), contentUnits),
            create = { texts ->
                val session = sessions.startSession(startedAtMillis = 1_000L)
                contentUnits.recordContentUnits(
                    sessionId = session.id,
                    units = texts.map { ParsedContentUnit(ContentType.FEED_POST, it, "author $it", false) },
                    capturedAtMillis = 2_000L,
                )
                session.id
            },
            state = { runId ->
                val run = database.sessionClassificationDao().getRunById(runId)!!
                RunState(run.status, run.processedUnits, run.totalUnits, run.lastError)
            },
        )
    }
}

private val UNITS = listOf("Parliament votes on tax", "Sourdough bread tutorial", "Cat plays the piano")
