package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classification.ClassificationOutcome
import com.screen.classifier.classification.ClassificationRuns
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.RecordingWorkQueue
import com.screen.classifier.classification.fakeEngines
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmPromptInput
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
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

    private fun runs(engine: LocalLlmEngine) = ClassificationRuns(
        store = SessionRunStore(database.sessionClassificationDao(), contentUnitRepository, fakeClock),
        engines = fakeEngines(
            loadLocalLlm = { Result.success(LocalLlmStatus.Loaded(engine.modelName, engine.contextSize)) },
            generateLocalLlm = { input, grammar, options -> engine.generate(input, grammar, options) },
        ),
        queue = RecordingWorkQueue(),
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
