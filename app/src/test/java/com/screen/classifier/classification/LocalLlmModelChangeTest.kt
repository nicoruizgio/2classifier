package com.screen.classifier.classification

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LocalLlmDecisionResult
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalLlmPromptInput
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.evaluation.EvaluationClassificationWorker
import com.screen.classifier.evaluation.EvaluationCsvParseResult
import com.screen.classifier.evaluation.EvaluationCsvParser
import com.screen.classifier.evaluation.EvaluationWorkerDependencies
import com.screen.classifier.session.SessionRunStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** A Classification Run never mixes local LLMs, whatever happens to the model file during it. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
class LocalLlmModelChangeTest(private val targetKind: TargetKind) {

    enum class TargetKind { SESSION, EVALUATION_DATASET }

    private data class StoredRun(val status: String, val outputs: List<String>, val error: String?)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun parameters(): List<Array<Any>> = TargetKind.entries.map { arrayOf(it) }

        private const val MODEL_NAME = "model.gguf"
        private const val CHANGED = "The model file of model.gguf was replaced or removed during classification. " +
            "Start again to use the current model."
        private val UNITS = listOf("Unit 1", "Unit 2", "Unit 3")

        // The fake model file holds the kind of the model and the code it always answers with.
        private const val GENERATIVE_1 = "generative 1"
        private const val GENERATIVE_2 = "generative 2"
        private const val DECISION_2 = "decision 2"
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var modelStore: LocalLlmModelStore
    private lateinit var manager: LocalLlmManager

    /** Called with the number of the unit, before and after the model classifies it. */
    private var beforeAnswer: suspend (unit: Int) -> Unit = {}
    private var afterAnswer: suspend (unit: Int) -> Unit = {}

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        modelStore = LocalLlmModelStore(tempFolder.newFolder("llm"))
        manager = LocalLlmManager(modelStore, loader = { file, contextSize ->
            val (kind, code) = file.readText().split(" ")
            FakeEngine(file.name, contextSize, LocalLlmModelKind.valueOf(kind.uppercase()), code)
        })
        install(GENERATIVE_1, installedSecondsAgo = 60)
    }

    @After
    fun tearDown() {
        EvaluationClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun runFailsWhenItsModelIsReplacedByOneOfTheSameKindAndName() = runTest {
        afterAnswer = { unit -> if (unit == 1) replaceModel(GENERATIVE_2) }

        assertEquals(StoredRun("FAILED", listOf("1"), CHANGED), run())
    }

    @Test
    fun runFailsWhenItsModelIsReplacedByOneOfAnotherKind() = runTest {
        afterAnswer = { unit -> if (unit == 1) replaceModel(DECISION_2) }

        assertEquals(StoredRun("FAILED", listOf("1"), CHANGED), run())
    }

    @Test
    fun runFailsWhenItsModelIsCleared() = runTest {
        afterAnswer = { unit ->
            if (unit == 1) {
                manager.unloadModel()
                modelStore.clearAll()
                manager.refreshStorage()
            }
        }

        assertEquals(StoredRun("FAILED", listOf("1"), CHANGED), run())
    }

    @Test
    fun runContinuesWhenTheSameModelFileIsReloaded() = runTest {
        afterAnswer = { unit ->
            if (unit == 1) manager.unloadModel()
            if (unit == 2) manager.loadModel().getOrThrow()
        }

        assertEquals(StoredRun("COMPLETED", listOf("1", "1", "1"), null), run())
    }

    /** The unit has its engine already, but the engine closes before it reads the text. */
    @Test
    fun unitWhoseEngineClosesUnderItGetsNoResultFromAReplacedModel() = runTest {
        beforeAnswer = { unit -> if (unit == 2) replaceModel(GENERATIVE_2) }

        assertEquals(StoredRun("FAILED", listOf("1"), CHANGED), run())
    }

    @Test
    fun unitWhoseEngineClosesUnderItIsClassifiedAgainByTheSameModel() = runTest {
        var unloaded = false
        beforeAnswer = { unit ->
            if (unit == 2 && !unloaded) {
                unloaded = true
                manager.unloadModel()
            }
        }

        assertEquals(StoredRun("COMPLETED", listOf("1", "1", "1"), null), run())
    }

    @Test
    fun newRunUsesTheReplacedModelEvenIfTheOldOneIsStillLoaded() = runTest {
        manager.loadModel().getOrThrow()
        install(GENERATIVE_2, installedSecondsAgo = 0)

        assertEquals(StoredRun("COMPLETED", listOf("2", "2", "2"), null), run())
    }

    @Test
    fun interruptedRunDoesNotResumeUnderAReplacedModelWithTheSameName() = runTest {
        assumeTrue("Evaluation Runs do not resume.", targetKind == TargetKind.SESSION)
        val runs = sessionRuns()
        val runId = interruptSessionRunAtUnit2(runs)
        replaceModel(GENERATIVE_2)

        val outcome = runs.execute(runId) as ClassificationOutcome.Failed

        assertTrue(outcome.errorMessage, "model.gguf was replaced" in outcome.errorMessage)
        assertEquals(StoredRun("FAILED", listOf("1"), outcome.errorMessage), storedSessionRun(runId))
        assertEquals(ClassificationOutcome.AlreadyEnded, runs.execute(runId))
    }

    @Test
    fun interruptedRunResumesUnderTheSameModelFile() = runTest {
        assumeTrue("Evaluation Runs do not resume.", targetKind == TargetKind.SESSION)
        val runs = sessionRuns()
        val runId = interruptSessionRunAtUnit2(runs)
        manager.unloadModel()

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))
        assertEquals(StoredRun("COMPLETED", listOf("1", "1", "1"), null), storedSessionRun(runId))
    }

    /** What the Model tab does when the researcher imports a model. */
    private suspend fun replaceModel(content: String) {
        manager.unloadModel()
        install(content, installedSecondsAgo = -60)
        manager.refreshStorage()
    }

    private fun install(content: String, installedSecondsAgo: Int) {
        modelStore.importStream(content.byteInputStream(), MODEL_NAME).file
            .setLastModified(System.currentTimeMillis() - installedSecondsAgo * 1_000L)
        modelStore.refresh()
    }

    private suspend fun run(): StoredRun = when (targetKind) {
        TargetKind.SESSION -> sessionRuns().let { runs ->
            val runId = requestSessionRun(runs)
            runs.execute(runId)
            storedSessionRun(runId)
        }
        TargetKind.EVALUATION_DATASET -> runEvaluation()
    }

    private fun sessionRuns() = ClassificationRuns(
        store = SessionRunStore(database.sessionClassificationDao(), ContentUnitRepository(database.contentUnitDao())),
        engines = ClassifierEngines(ClassifierManager(LocalModelStore(tempFolder.newFolder())), manager),
        queue = RecordingWorkQueue(),
    )

    private suspend fun requestSessionRun(runs: ClassificationRuns): Long {
        val session = SessionRepository(database.sessionDao()).startSession(startedAtMillis = 1_000L)
        ContentUnitRepository(database.contentUnitDao()).recordContentUnits(
            sessionId = session.id,
            units = UNITS.map { ParsedContentUnit(ContentType.FEED_POST, it, "author", false) },
            capturedAtMillis = 2_000L,
        )
        return runs.request(session.id, ClassifierConfiguration.LocalLlm(MODEL_NAME, createPrompt()))
    }

    private suspend fun interruptSessionRunAtUnit2(runs: ClassificationRuns): Long {
        val runId = requestSessionRun(runs)
        val reached = CompletableDeferred<Unit>()
        beforeAnswer = { unit ->
            if (unit == 2) {
                reached.complete(Unit)
                awaitCancellation()
            }
        }
        coroutineScope {
            val worker = launch { runs.execute(runId) }
            reached.await()
            worker.cancelAndJoin()
        }
        beforeAnswer = {}
        return runId
    }

    private suspend fun storedSessionRun(runId: Long): StoredRun {
        val repository = SessionClassificationRepository(database.sessionClassificationDao())
        val run = repository.getRun(runId)!!
        val outputs = repository.getLlmPredictionsForRun(runId).sortedBy { it.contentUnitId }.map { it.rawOutput }
        assertEquals(outputs.size, run.processedUnits)
        return StoredRun(run.status.name, outputs, run.lastError)
    }

    private suspend fun runEvaluation(): StoredRun {
        val repository = EvaluationDatasetRepository(database.evaluationDatasetDao())
        val csv = "text,labels\n" + UNITS.joinToString("\n") { "$it," }
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Dataset", "dataset.csv", parsed)
        val promptId = createPrompt().id
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ -> error("Not used") },
                promptRepository = ClassificationPromptRepository(database.classificationPromptDao()),
                prepareLlm = { manager.ensureModelLoaded() },
            )
        }
        TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
                    EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
                    EvaluationClassificationWorker.KEY_PROMPT_ID to promptId,
                ),
            )
            .build()
            .doWork()

        val run = repository.getRuns(datasetId).single()
        val outputs = repository.getLlmPredictionsForRun(run.id).sortedBy { it.unitId }.map { it.rawOutput }
        assertEquals(outputs.size, run.processedUnits)
        val dataset = repository.getDataset(datasetId)!!
        assertEquals(run.status, dataset.classificationStatus)
        return StoredRun(run.status.name, outputs, dataset.lastError)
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
            ),
        )

    /** Fails once closed, as the real engine does. */
    private inner class FakeEngine(
        override val modelName: String,
        override val contextSize: Int,
        override val kind: LocalLlmModelKind,
        private val code: String,
    ) : LocalLlmEngine {
        private var closed = false

        override suspend fun generate(
            input: LocalLlmPromptInput,
            gbnfGrammar: String?,
            options: LocalLlmGenerationOptions,
        ): LocalLlmGenerationResult {
            if (kind != LocalLlmModelKind.GENERATIVE) return LocalLlmGenerationResult.Failure("Wrong kind")
            return if (answers(input)) {
                LocalLlmGenerationResult.Success(code)
            } else {
                LocalLlmGenerationResult.Failure("Closed")
            }
        }

        override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult {
            if (kind != LocalLlmModelKind.DECISION) return LocalLlmDecisionResult.Failure("Wrong kind")
            if (!answers(input)) return LocalLlmDecisionResult.Failure("Closed")
            return LocalLlmDecisionResult.Success(if (code == "1") listOf(1f, 0f) else listOf(0f, 1f))
        }

        private suspend fun answers(input: LocalLlmPromptInput): Boolean {
            val unit = UNITS.indexOfFirst { it in input.fullPrompt } + 1
            beforeAnswer(unit)
            return (!closed).also { if (it) afterAnswer(unit) }
        }

        override fun close() {
            closed = true
        }
    }
}
