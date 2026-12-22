package com.screen.classifier.evaluation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ParsedContentUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvaluationRunsRepositoryTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var evalRepo: EvaluationDatasetRepository
    private lateinit var sessionRepo: SessionRepository
    private lateinit var contentUnitRepo: ContentUnitRepository
    private lateinit var groundTruthRepo: GroundTruthRepository
    private lateinit var promptRepo: ClassificationPromptRepository
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(1_700_000_000_000L)
        evalRepo = EvaluationDatasetRepository(database.evaluationDatasetDao(), fakeClock)
        sessionRepo = SessionRepository(database.sessionDao())
        contentUnitRepo = ContentUnitRepository(database.contentUnitDao())
        groundTruthRepo = GroundTruthRepository(database.contentUnitGroundTruthDao(), contentUnitRepo, fakeClock)
        promptRepo = ClassificationPromptRepository(database.classificationPromptDao(), fakeClock)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun retainsMultipleOnnxAndLlmRunsOnSameCsvDatasetWithoutOverwriting() = runTest {
        val csv = """
            text,labels
            "Parliament passes bill.",political
            "Best sourdough recipe.",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = evalRepo.importDataset("Political Eval", "pol.csv", parsed)
        val units = evalRepo.getUnits(datasetId)

        // Run 1: ONNX
        fakeClock.now = 1_700_000_010_000L
        val onnxRunId = evalRepo.createOnnxRun(
            datasetId = datasetId,
            modelName = "mdeberta-v3.onnx",
            candidateLabels = listOf("political"),
            hypothesisTemplate = "This text is about {}.",
            totalUnits = units.size,
        )
        evalRepo.recordRunUnitScores(
            runId = onnxRunId,
            datasetId = datasetId,
            unitId = units[0].id,
            scores = listOf(LabelScore("political", 0.91f)),
            processedUnits = 1,
        )
        evalRepo.recordRunUnitScores(
            runId = onnxRunId,
            datasetId = datasetId,
            unitId = units[1].id,
            scores = listOf(LabelScore("political", 0.12f)),
            processedUnits = 2,
        )
        evalRepo.markRunCompleted(onnxRunId, datasetId, units.size, completedAtMillis = 1_700_000_020_000L)

        // Run 2: Local LLM with a Classification Prompt
        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary v1",
                instructions = "Classify political vs non-political Instagram posts.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        fakeClock.now = 1_700_000_030_000L
        val llmRunId = evalRepo.createLlmRun(
            datasetId = datasetId,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            prompt = prompt,
            totalUnits = units.size,
        )
        evalRepo.recordRunLlmPrediction(
            runId = llmRunId,
            datasetId = datasetId,
            unitId = units[0].id,
            predictedCode = "1",
            predictedLabel = "political",
            rawOutput = "1",
            parseStatus = LlmParseStatus.VALID,
            processedUnits = 1,
        )
        evalRepo.recordRunLlmPrediction(
            runId = llmRunId,
            datasetId = datasetId,
            unitId = units[1].id,
            predictedCode = null,
            predictedLabel = null,
            rawOutput = "uncertain",
            parseStatus = LlmParseStatus.INVALID_OUTPUT,
            processedUnits = 2,
        )
        evalRepo.markRunCompleted(llmRunId, datasetId, units.size, completedAtMillis = 1_700_000_040_000L)

        // Deleting the source ClassificationPrompt does NOT affect the saved EvaluationRun snapshot
        promptRepo.deletePrompt(prompt.id)

        val runs = evalRepo.observeRuns(datasetId).first()
        assertEquals(2, runs.size)
        // Newest run first
        assertEquals(llmRunId, runs[0].id)
        assertEquals(ClassifierBackendType.LOCAL_LLM, runs[0].backendType)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", runs[0].modelName)
        assertEquals("Political Binary v1", runs[0].promptName)
        assertEquals("non-political", runs[0].negativeClassLabel)
        assertEquals(2, runs[0].promptClasses.size)
        assertEquals(EvaluationClassificationStatus.COMPLETED, runs[0].status)

        assertEquals(onnxRunId, runs[1].id)
        assertEquals(ClassifierBackendType.ONNX, runs[1].backendType)
        assertEquals("mdeberta-v3.onnx", runs[1].modelName)
        assertEquals(listOf("political"), runs[1].candidateLabels)
        assertEquals("This text is about {}.", runs[1].hypothesisTemplate)

        // Both runs' predictions remain intact
        val onnxScores = evalRepo.getScoresForRun(onnxRunId)
        assertEquals(2, onnxScores.size)
        assertEquals(0.91f, onnxScores.first { it.unitId == units[0].id }.probability, 1e-4f)

        val llmPredictions = evalRepo.getLlmPredictionsForRun(llmRunId)
        assertEquals(2, llmPredictions.size)
        assertEquals(LlmParseStatus.VALID, llmPredictions.first { it.unitId == units[0].id }.parseStatus)
        assertEquals("1", llmPredictions.first { it.unitId == units[0].id }.predictedCode)
        assertEquals("political", llmPredictions.first { it.unitId == units[0].id }.predictedLabel)
        assertEquals(LlmParseStatus.INVALID_OUTPUT, llmPredictions.first { it.unitId == units[1].id }.parseStatus)
        assertEquals("uncertain", llmPredictions.first { it.unitId == units[1].id }.rawOutput)
        assertNull(llmPredictions.first { it.unitId == units[1].id }.predictedLabel)

        // Delete the LLM run; ONNX run remains untouched
        evalRepo.deleteRun(llmRunId)
        val remainingRuns = evalRepo.getRuns(datasetId)
        assertEquals(1, remainingRuns.size)
        assertEquals(onnxRunId, remainingRuns.single().id)
        assertTrue(evalRepo.getLlmPredictionsForRun(llmRunId).isEmpty())
        assertEquals(2, evalRepo.getScoresForRun(onnxRunId).size)
    }

    @Test
    fun sessionBackedLlmRunRespectsAdr0002AndCascadesCleanly() = runTest {
        val s1 = sessionRepo.startSession(1_700_000_000_000L)
        contentUnitRepo.recordContentUnits(
            sessionId = s1.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "City council passes zoning bill", "news", false),
                ParsedContentUnit(ContentType.REEL, "Summer vacation vlog", "travel", false),
            ),
            capturedAtMillis = 1_700_000_001_000L,
        )
        val cuList = contentUnitRepo.getContentUnitsForSession(s1.id)
        groundTruthRepo.setLabels(s1.id, cuList[0].id, listOf("political"))
        groundTruthRepo.setLabels(s1.id, cuList[1].id, emptyList())

        val datasetId = evalRepo.createSessionDataset(
            name = "Session Eval",
            sessionIds = listOf(s1.id),
            candidateLabels = listOf("political"),
        )
        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify political content.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )

        val runId = evalRepo.createLlmRun(
            datasetId = datasetId,
            modelName = "Qwen3-1.7B.gguf",
            prompt = prompt,
            totalUnits = cuList.size,
        )
        evalRepo.recordRunSessionLlmPrediction(
            runId = runId,
            datasetId = datasetId,
            contentUnitId = cuList[0].id,
            predictedCode = "1",
            predictedLabel = "political",
            rawOutput = "1",
            parseStatus = LlmParseStatus.VALID,
            processedUnits = 1,
        )
        evalRepo.recordRunSessionLlmPrediction(
            runId = runId,
            datasetId = datasetId,
            contentUnitId = cuList[1].id,
            predictedCode = null,
            predictedLabel = null,
            rawOutput = "inference timeout",
            parseStatus = LlmParseStatus.INFERENCE_ERROR,
            processedUnits = 2,
        )
        evalRepo.markRunCompleted(runId, datasetId, cuList.size)

        val stored = evalRepo.observeSessionLlmPredictionsForRun(runId).first()
        assertEquals(2, stored.size)
        assertEquals(LlmParseStatus.INFERENCE_ERROR, stored.first { it.unitId == cuList[1].id }.parseStatus)

        // Deleting dataset removes run and predictions, while preserving Session & shared ground truth (ADR-0002)
        evalRepo.deleteDataset(datasetId)
        assertNull(evalRepo.getRun(runId))
        assertTrue(evalRepo.getSessionLlmPredictionsForRun(runId).isEmpty())
        assertNotNull(sessionRepo.getAllSessions().firstOrNull { it.id == s1.id })
        assertEquals(2, contentUnitRepo.getContentUnitsForSession(s1.id).size)
        assertEquals(listOf("political"), groundTruthRepo.getForSession(s1.id)[cuList[0].id]?.labels)
    }

    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }
}
