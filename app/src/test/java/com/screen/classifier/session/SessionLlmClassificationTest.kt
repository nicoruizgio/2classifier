package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classification.ClassificationOutcome
import com.screen.classifier.classification.ClassificationRuns
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.RecordingWorkQueue
import com.screen.classifier.classification.fakeEngines
import com.screen.classifier.classifier.FakeDecisionEngine
import com.screen.classifier.classifier.LocalLlmDecisionResult
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmPromptInput
import com.screen.classifier.classifier.decided
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.session.SessionRunStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionLlmClassificationTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository
    private lateinit var promptRepository: ClassificationPromptRepository
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(initialMillis = 1_700_000_000_000L)
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        classificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
        promptRepository = ClassificationPromptRepository(
            dao = database.classificationPromptDao(),
            clock = fakeClock,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sessionLlmRunCompletesPersistsDiscretePredictionsAndReusesPromptPrefix() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament passes new tax law.", "news", false),
                ParsedContentUnit(ContentType.REEL, "Sourdough starter guide.", "baker", false),
                ParsedContentUnit(ContentType.COMMENT, "Vote in local elections!", "civic", false),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )
        val prompt = createBinaryPoliticalPrompt()
        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            responder = { input, _ ->
                if (input.unitSuffix.contains("Parliament") || input.unitSuffix.contains("Vote")) {
                    LocalLlmGenerationResult.Success("1")
                } else {
                    LocalLlmGenerationResult.Success("2")
                }
            },
        )

        val runs = runs(fakeEngine)
        val runId = runs.request(session.id, ClassifierConfiguration.LocalLlm(fakeEngine.modelName, prompt))
        fakeClock.advanceBy(4_000L)

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

        // KV-cache prefix reuse across all 3 Content Units.
        assertEquals(3, fakeEngine.recordedInputs.size)
        assertEquals(1, fakeEngine.recordedInputs.map { it.promptPrefix }.distinct().size)
        assertEquals(1, fakeEngine.recordedGrammars.distinct().size)

        val storedRun = classificationRepository.getRun(runId)!!
        assertEquals(ClassifierBackendType.LOCAL_LLM, storedRun.backendType)
        assertEquals(SessionClassificationStatus.COMPLETED, storedRun.status)
        assertEquals(3, storedRun.processedUnits)
        assertEquals(3, storedRun.totalUnits)
        assertEquals(prompt.name, storedRun.promptName)
        assertEquals(1_700_000_004_000L, storedRun.completedAtMillis)

        val units = contentUnitRepository.getContentUnitsForSession(session.id)
        val preds = classificationRepository.getLlmPredictionsForRun(runId).associateBy { it.contentUnitId }
        assertEquals(3, preds.size)
        assertEquals("political", preds[units[0].id]!!.predictedLabel)
        assertEquals("1", preds[units[0].id]!!.predictedCode)
        assertEquals(LlmParseStatus.VALID, preds[units[0].id]!!.parseStatus)
        assertEquals("non-political", preds[units[1].id]!!.predictedLabel)
        assertEquals("2", preds[units[1].id]!!.predictedCode)
        assertEquals("political", preds[units[2].id]!!.predictedLabel)
    }

    @Test
    fun sessionLlmRunHandlesPerUnitErrorsInvalidOutputAndOversizedUnitsResiliently() = runTest {
        val hugeText = "Oversized reel caption " + "z".repeat(8_000)
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Unit 1 valid", "u1", false),
                ParsedContentUnit(ContentType.FEED_POST, "Unit 2 invalid", "u2", false),
                ParsedContentUnit(ContentType.REEL, "Unit 3 failure", "u3", false),
                ParsedContentUnit(ContentType.COMMENT, "Unit 4 throws", "u4", false),
                ParsedContentUnit(ContentType.REEL, hugeText, "u5", false),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )
        val prompt = createBinaryPoliticalPrompt()
        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 256,
            responder = { input, _ ->
                when {
                    input.unitSuffix.contains("Unit 1") -> LocalLlmGenerationResult.Success("1")
                    input.unitSuffix.contains("Unit 2") -> LocalLlmGenerationResult.Success("invalid_code")
                    input.unitSuffix.contains("Unit 3") -> LocalLlmGenerationResult.Failure("ctx overflow")
                    input.unitSuffix.contains("Unit 4") -> throw RuntimeException("unexpected JNI error")
                    else -> LocalLlmGenerationResult.Success("2")
                }
            },
        )

        val runs = runs(fakeEngine)
        val runId = runs.request(session.id, ClassifierConfiguration.LocalLlm(fakeEngine.modelName, prompt))

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))
        val storedRun = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.COMPLETED, storedRun.status)
        assertEquals(5, storedRun.processedUnits)

        val units = contentUnitRepository.getContentUnitsForSession(session.id)
        val preds = classificationRepository.getLlmPredictionsForRun(runId).associateBy { it.contentUnitId }
        assertEquals(5, preds.size)

        assertEquals(LlmParseStatus.VALID, preds[units[0].id]!!.parseStatus)
        assertEquals("political", preds[units[0].id]!!.predictedLabel)

        assertEquals(LlmParseStatus.INVALID_OUTPUT, preds[units[1].id]!!.parseStatus)
        assertNull(preds[units[1].id]!!.predictedLabel)
        assertEquals("invalid_code", preds[units[1].id]!!.rawOutput)

        assertEquals(LlmParseStatus.INFERENCE_ERROR, preds[units[2].id]!!.parseStatus)
        assertEquals("ctx overflow", preds[units[2].id]!!.rawOutput)

        assertEquals(LlmParseStatus.INFERENCE_ERROR, preds[units[3].id]!!.parseStatus)
        assertEquals("unexpected JNI error", preds[units[3].id]!!.rawOutput)

        assertEquals(LlmParseStatus.VALID, preds[units[4].id]!!.parseStatus)
        assertEquals("non-political", preds[units[4].id]!!.predictedLabel)
        assertTrue(fakeEngine.recordedInputs[4].unitSuffix.length < hugeText.length)
    }

    @Test
    fun decisionModelRunStoresTheMostProbableClassOfTwo() = runTest {
        val session = recordSession("Parliament passes new tax law.", "Sourdough starter guide.")
        val engine = FakeDecisionEngine { input, _ ->
            if ("Parliament" in input.fullPrompt) decided(0.9f, 0.1f) else decided(0.2f, 0.8f)
        }
        val runs = runs(engine)
        val runId = runs.request(
            session,
            ClassifierConfiguration.LocalLlm(engine.modelName, createBinaryPoliticalPrompt()),
        )

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

        assertEquals(
            listOf(StoredPrediction("1", "political", "1"), StoredPrediction("2", "non-political", "2")),
            storedPredictions(session, runId),
        )
    }

    @Test
    fun decisionModelRunStoresTheMostProbableClassOfMoreThanTwo() = runTest {
        val session = recordSession("Match report", "Train trip to Vienna")
        val prompt = promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Topics",
                instructions = "Choose the main topic.",
                classes = listOf(
                    ClassificationPromptClass("politics", "pol"),
                    ClassificationPromptClass("sports", "7"),
                    ClassificationPromptClass("travel", "A"),
                ),
            ),
        )
        val engine = FakeDecisionEngine { input, _ ->
            if ("Match" in input.fullPrompt) decided(0.3f, 0.4f, 0.3f) else decided(0.1f, 0.2f, 0.7f)
        }
        val runs = runs(engine)
        val runId = runs.request(session, ClassifierConfiguration.LocalLlm(engine.modelName, prompt))

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

        assertEquals(
            listOf(StoredPrediction("7", "sports", "7"), StoredPrediction("A", "travel", "A")),
            storedPredictions(session, runId),
        )
    }

    @Test
    fun decisionModelRunKeepsEveryClassProbabilityInOrderAfterThePromptIsDeleted() = runTest {
        val session = recordSession("Match report")
        val prompt = promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Topics",
                instructions = "Choose the main topic.",
                classes = listOf(
                    ClassificationPromptClass("travel, abroad", "t"),
                    ClassificationPromptClass("sports: all", "7"),
                    ClassificationPromptClass("política", "p|1"),
                ),
            ),
        )
        val engine = FakeDecisionEngine { _, _ -> decided(0.0000123f, 0.7999877f, 0.2f) }
        val runs = runs(engine)
        val runId = runs.request(session, ClassifierConfiguration.LocalLlm(engine.modelName, prompt))
        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

        promptRepository.deletePrompt(prompt.id)

        assertEquals(
            listOf(
                ClassProbability("travel, abroad", "t", 0.0000123f),
                ClassProbability("sports: all", "7", 0.7999877f),
                ClassProbability("política", "p|1", 0.2f),
            ),
            classificationRepository.getLlmPredictionsForRun(runId).single().classProbabilities,
        )
    }

    @Test
    fun unitsWithoutADecisionHaveNoClassProbabilities() = runTest {
        val session = recordSession("Unit 1")
        val generative = RecordingFakeLocalLlmEngine("Qwen3-1.7B-Q8_0.gguf") { _, _ ->
            LocalLlmGenerationResult.Success("1")
        }
        val failing = FakeDecisionEngine { _, _ -> LocalLlmDecisionResult.Failure("The prompt does not fit.") }

        for (engine in listOf(generative, failing)) {
            val runs = runs(engine)
            val runId = runs.request(
                session,
                ClassifierConfiguration.LocalLlm(engine.modelName, createBinaryPoliticalPrompt()),
            )
            assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

            assertEquals(
                emptyList<ClassProbability>(),
                classificationRepository.getLlmPredictionsForRun(runId).single().classProbabilities,
            )
        }
    }

    @Test
    fun decisionModelRunRecordsAFailedUnitAndContinues() = runTest {
        val session = recordSession("Unit 1", "Unit 2 fails", "Unit 3 throws", "Unit 4")
        val engine = FakeDecisionEngine { input, _ ->
            when {
                "fails" in input.fullPrompt -> LocalLlmDecisionResult.Failure("The prompt does not fit.")
                "throws" in input.fullPrompt -> throw IllegalStateException("JNI fault")
                else -> decided(0.9f, 0.1f)
            }
        }
        val runs = runs(engine)
        val runId = runs.request(
            session,
            ClassifierConfiguration.LocalLlm(engine.modelName, createBinaryPoliticalPrompt()),
        )

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))

        val error = LlmParseStatus.INFERENCE_ERROR
        assertEquals(
            listOf(
                StoredPrediction("1", "political", "1"),
                StoredPrediction(null, null, "The prompt does not fit.", error),
                StoredPrediction(null, null, "JNI fault", error),
                StoredPrediction("1", "political", "1"),
            ),
            storedPredictions(session, runId),
        )
    }

    @Test
    fun decisionModelRunWithMoreThan26ClassesFailsWithoutClassifyingAnyUnit() = runTest {
        val session = recordSession("Unit 1", "Unit 2")
        val prompt = createPromptWithClasses(27)
        val engine = FakeDecisionEngine { _, options -> decided(*FloatArray(options.size) { 1f / options.size }) }
        val runs = runs(engine)
        val runId = runs.request(session, ClassifierConfiguration.LocalLlm(engine.modelName, prompt))

        val message = "A decision model can choose between at most 26 classes, not 27."
        assertEquals(ClassificationOutcome.Failed(message), runs.execute(runId))

        val run = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.FAILED, run.status)
        assertEquals(message, run.lastError)
        assertEquals(emptyList<StoredPrediction>(), storedPredictions(session, runId))
        assertEquals(emptyList<String>(), engine.prompts)
    }

    @Test
    fun decisionModelRunAccepts26Classes() = runTest {
        val session = recordSession("Unit 1")
        val prompt = createPromptWithClasses(26)
        val engine = FakeDecisionEngine { _, options ->
            decided(*FloatArray(options.size) { if (options[it] == "Z") 1f else 0f })
        }
        val runs = runs(engine)
        val runId = runs.request(session, ClassifierConfiguration.LocalLlm(engine.modelName, prompt))

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))
        assertEquals(listOf(StoredPrediction("26", "class 26", "26")), storedPredictions(session, runId))
    }

    @Test
    fun generativeModelRunAcceptsMoreThan26Classes() = runTest {
        val session = recordSession("Unit 1")
        val prompt = createPromptWithClasses(27)
        val engine = RecordingFakeLocalLlmEngine("Qwen3-1.7B-Q8_0.gguf") { _, _ -> LocalLlmGenerationResult.Success("27") }
        val runs = runs(engine)
        val runId = runs.request(session, ClassifierConfiguration.LocalLlm(engine.modelName, prompt))

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))
        assertEquals(listOf(StoredPrediction("27", "class 27", "27")), storedPredictions(session, runId))
    }

    @Test
    fun runInterruptedUnderAGenerativeModelDoesNotResumeUnderADecisionModel() = runTest {
        val session = recordSession("Unit 1", "Unit 2")
        val qwen = RecordingFakeLocalLlmEngine("Qwen3-1.7B-Q8_0.gguf") { input, _ ->
            if ("Unit 2" in input.unitSuffix) throw CancellationException("Worker stopped")
            LocalLlmGenerationResult.Success("1")
        }
        val runId = runs(qwen).request(
            session,
            ClassifierConfiguration.LocalLlm(qwen.modelName, createBinaryPoliticalPrompt()),
        )
        assertTrue(runCatching { runs(qwen).execute(runId) }.exceptionOrNull() is CancellationException)

        val d1 = FakeDecisionEngine { _, _ -> decided(0.9f, 0.1f) }
        val outcome = runs(d1).execute(runId) as ClassificationOutcome.Failed

        assertTrue(outcome.errorMessage, "Qwen3-1.7B-Q8_0.gguf to d1-2B-Q4_0.gguf" in outcome.errorMessage)
        assertEquals(emptyList<String>(), d1.prompts)
        assertEquals(listOf(StoredPrediction("1", "political", "1")), storedPredictions(session, runId))
    }

    @Test
    fun cancelledDecisionModelRunKeepsItsResultsAndDoesNotContinue() = runTest {
        val session = recordSession("Unit 1", "Unit 2", "Unit 3")
        val reachedUnit2 = CompletableDeferred<Unit>()
        val engine = FakeDecisionEngine { input, _ ->
            if ("Unit 2" in input.fullPrompt) {
                reachedUnit2.complete(Unit)
                awaitCancellation()
            }
            decided(0.9f, 0.1f)
        }
        val runs = runs(engine)
        val runId = runs.request(
            session,
            ClassifierConfiguration.LocalLlm(engine.modelName, createBinaryPoliticalPrompt()),
        )
        val worker = launch { runs.execute(runId) }
        reachedUnit2.await()

        runs.cancel(session)
        worker.cancelAndJoin()

        val run = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.CANCELLED, run.status)
        assertEquals(1, run.processedUnits)
        assertEquals(ClassificationOutcome.AlreadyEnded, runs.execute(runId))
        assertEquals(listOf(StoredPrediction("1", "political", "1")), storedPredictions(session, runId))
    }

    @Test
    fun interruptedDecisionModelRunResumesWithTheFirstUnitWithoutAResult() = runTest {
        val session = recordSession("Unit 1", "Unit 2", "Unit 3")
        val reachedUnit2 = CompletableDeferred<Unit>()
        val stopped = FakeDecisionEngine { input, _ ->
            if ("Unit 2" in input.fullPrompt) {
                reachedUnit2.complete(Unit)
                awaitCancellation()
            }
            decided(0.9f, 0.1f)
        }
        val runId = runs(stopped).request(
            session,
            ClassifierConfiguration.LocalLlm(stopped.modelName, createBinaryPoliticalPrompt()),
        )
        val worker = launch { runs(stopped).execute(runId) }
        reachedUnit2.await()
        worker.cancelAndJoin()
        assertEquals(SessionClassificationStatus.QUEUED, classificationRepository.getRun(runId)!!.status)

        val restarted = FakeDecisionEngine { _, _ -> decided(0.2f, 0.8f) }
        assertEquals(ClassificationOutcome.Completed, runs(restarted).execute(runId))

        assertEquals(2, restarted.prompts.size)
        assertEquals(
            listOf(listOf(0.9f, 0.1f), listOf(0.2f, 0.8f), listOf(0.2f, 0.8f)),
            classificationRepository.getLlmPredictionsForRun(runId).sortedBy { it.contentUnitId }
                .map { prediction -> prediction.classProbabilities.map { it.probability } },
        )
    }

    private data class StoredPrediction(
        val code: String?,
        val label: String?,
        val rawOutput: String,
        val status: LlmParseStatus = LlmParseStatus.VALID,
    )

    /** In the order of the Session's Content Units. */
    private suspend fun storedPredictions(sessionId: Long, runId: Long): List<StoredPrediction> {
        val predictions = classificationRepository.getLlmPredictionsForRun(runId).associateBy { it.contentUnitId }
        return contentUnitRepository.getContentUnitsForSession(sessionId).mapNotNull { predictions[it.id] }
            .map { StoredPrediction(it.predictedCode, it.predictedLabel, it.rawOutput, it.parseStatus) }
    }

    private suspend fun recordSession(vararg texts: String): Long {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = texts.map { ParsedContentUnit(ContentType.FEED_POST, it, "author", false) },
            capturedAtMillis = 1_700_000_005_000L,
        )
        return session.id
    }

    private fun runs(engine: LocalLlmEngine) = ClassificationRuns(
        store = SessionRunStore(database.sessionClassificationDao(), contentUnitRepository, fakeClock),
        engines = fakeEngines(loadLocalLlm = { Result.success(engine) }),
        queue = RecordingWorkQueue(),
    )

    private suspend fun createPromptWithClasses(count: Int): ClassificationPrompt = promptRepository.createPrompt(
        ClassificationPromptDraft(
            name = "Many classes",
            instructions = "Choose one.",
            classes = List(count) { ClassificationPromptClass("class ${it + 1}", "${it + 1}") },
        ),
    )

    private suspend fun createBinaryPoliticalPrompt(): ClassificationPrompt =
        promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify whether the Instagram post is political.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )

    private class RecordingFakeLocalLlmEngine(
        override val modelName: String,
        override val contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
        private val responder: (LocalLlmPromptInput, String?) -> LocalLlmGenerationResult,
    ) : LocalLlmEngine {
        override val kind = LocalLlmModelKind.GENERATIVE
        val recordedInputs = mutableListOf<LocalLlmPromptInput>()
        val recordedGrammars = mutableListOf<String?>()

        override suspend fun generate(
            input: LocalLlmPromptInput,
            gbnfGrammar: String?,
            options: LocalLlmGenerationOptions,
        ): LocalLlmGenerationResult {
            recordedInputs += input
            recordedGrammars += gbnfGrammar
            return responder(input, gbnfGrammar)
        }

        override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
            error("Not used")

        override fun close() = Unit
    }

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis = initialMillis
        override fun nowMillis(): Long = currentMillis
        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
