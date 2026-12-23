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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun datasetHasResultsWhileAnyRunHasPredictions() = runTest {
        val parsed = (
            EvaluationCsvParser.parse("text,labels\nParliament passes bill.,political") as
                EvaluationCsvParseResult.Success
            ).dataset
        val datasetId = evalRepo.importDataset("CSV Eval", "pol.csv", parsed)
        val otherDatasetId = evalRepo.importDataset("Never run", "other.csv", parsed)
        val unitId = evalRepo.getUnits(datasetId).single().id
        suspend fun listed(id: Long) = evalRepo.observeDatasets().first().single { it.id == id }

        assertFalse(listed(datasetId).hasResults)

        val runId = evalRepo.beginClassificationRun(datasetId)
        assertFalse(listed(datasetId).hasResults)

        evalRepo.recordRunUnitScores(runId, datasetId, unitId, listOf(LabelScore("political", 0.9f)), 1)
        evalRepo.markRunCompleted(runId, datasetId, 1)
        assertTrue(listed(datasetId).hasResults)

        // A re-run that fails before creating its run resets the dataset's count, not the results.
        evalRepo.markQueued(datasetId)
        evalRepo.markFailed(datasetId, 0, "Failed to load model.")
        assertEquals(0, listed(datasetId).classifiedUnitCount)
        assertTrue(listed(datasetId).hasResults)

        // A later run without results does not hide the earlier ones.
        val emptyRunId = evalRepo.beginClassificationRun(datasetId)
        evalRepo.markRunFailed(emptyRunId, datasetId, 0, "Inference failed.")
        assertTrue(listed(datasetId).hasResults)
        assertTrue(evalRepo.getDataset(datasetId)!!.hasResults)
        assertTrue(evalRepo.observeDataset(datasetId).first()!!.hasResults)

        assertFalse(listed(otherDatasetId).hasResults)

        evalRepo.deleteRun(runId)
        assertFalse(listed(datasetId).hasResults)
    }

    @Test
    fun datasetHasResultsForEveryPredictionKind() = runTest {
        val session = sessionRepo.startSession(1_700_000_000_000L)
        contentUnitRepo.recordContentUnits(
            sessionId = session.id,
            units = listOf(ParsedContentUnit(ContentType.FEED_POST, "Council passes bill", "news", false)),
            capturedAtMillis = 1_700_000_001_000L,
        )
        val contentUnitId = contentUnitRepo.getContentUnitsForSession(session.id).single().id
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
        val parsed = (
            EvaluationCsvParser.parse("text,labels\nParliament passes bill.,political") as
                EvaluationCsvParseResult.Success
            ).dataset

        val sessionOnnx = evalRepo.createSessionDataset("Session ONNX", listOf(session.id), listOf("political"))
        evalRepo.recordSessionUnitScores(sessionOnnx, contentUnitId, listOf(LabelScore("political", 0.9f)), 1)

        val sessionLlm = evalRepo.createSessionDataset("Session LLM", listOf(session.id), listOf("political"))
        evalRepo.recordRunSessionLlmPrediction(
            runId = evalRepo.createLlmRun(sessionLlm, "Qwen3.gguf", prompt, totalUnits = 1),
            datasetId = sessionLlm,
            contentUnitId = contentUnitId,
            predictedCode = "1",
            predictedLabel = "political",
            rawOutput = "1",
            parseStatus = LlmParseStatus.VALID,
            processedUnits = 1,
        )

        val csvLlm = evalRepo.importDataset("CSV LLM", "pol.csv", parsed)
        evalRepo.recordRunLlmPrediction(
            runId = evalRepo.createLlmRun(csvLlm, "Qwen3.gguf", prompt, totalUnits = 1),
            datasetId = csvLlm,
            unitId = evalRepo.getUnits(csvLlm).single().id,
            predictedCode = "1",
            predictedLabel = "political",
            rawOutput = "1",
            parseStatus = LlmParseStatus.VALID,
            processedUnits = 1,
        )

        val withResults = evalRepo.observeDatasets().first().filter { it.hasResults }.map { it.id }.toSet()
        assertEquals(setOf(sessionOnnx, sessionLlm, csvLlm), withResults)
    }

    @Test
    fun observedDatasetListUpdatesWhenTheRunWithResultsIsDeleted() = runBlocking {
        withTimeout(10_000L) {
            val parsed = (
                EvaluationCsvParser.parse("text,labels\nParliament passes bill.,political") as
                    EvaluationCsvParseResult.Success
                ).dataset
            val datasetId = evalRepo.importDataset("CSV Eval", "pol.csv", parsed)
            val unitId = evalRepo.getUnits(datasetId).single().id
            val hasResults = Channel<Boolean>(Channel.UNLIMITED)
            val collector = launch(Dispatchers.Default) {
                evalRepo.observeDatasets()
                    .map { it.single().hasResults }
                    .distinctUntilChanged()
                    .collect { hasResults.send(it) }
            }
            assertFalse(hasResults.receive())

            val runId = evalRepo.beginClassificationRun(datasetId)
            evalRepo.recordRunUnitScores(runId, datasetId, unitId, listOf(LabelScore("political", 0.9f)), 1)
            assertTrue(hasResults.receive())

            evalRepo.deleteRun(runId)
            assertFalse(hasResults.receive())
            collector.cancelAndJoin()
        }
    }

    @Test
    fun deletingAnEarlierRunKeepsTheStatusOfAnEvaluationThatNeverCreatedOne() = runTest {
        val datasetId = importScoredDataset(completedRuns = 2)
        val runs = evalRepo.getRuns(datasetId)
        evalRepo.markQueued(datasetId)

        evalRepo.deleteRun(runs.last().id)
        assertEquals(
            EvaluationClassificationStatus.QUEUED,
            evalRepo.getDataset(datasetId)!!.classificationStatus,
        )

        evalRepo.markFailed(datasetId, 0, "Failed to load model.")
        evalRepo.deleteRun(runs.first().id)
        val dataset = evalRepo.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.FAILED, dataset.classificationStatus)
        assertEquals("Failed to load model.", dataset.lastError)
    }

    @Test
    fun deletingTheLatestEvaluationsRunRestoresTheStatusOfTheOneBefore() = runTest {
        val datasetId = importScoredDataset(completedRuns = 1)
        val failedRunId = evalRepo.beginClassificationRun(datasetId)
        evalRepo.markRunFailed(failedRunId, datasetId, 0, "Inference failed.")

        evalRepo.deleteRun(failedRunId)
        val restored = evalRepo.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.COMPLETED, restored.classificationStatus)
        assertEquals(1, restored.classifiedUnitCount)
        assertNull(restored.lastError)

        evalRepo.deleteRun(evalRepo.getRuns(datasetId).single().id)
        assertEquals(
            EvaluationClassificationStatus.NOT_CLASSIFIED,
            evalRepo.getDataset(datasetId)!!.classificationStatus,
        )
    }

    private suspend fun importScoredDataset(completedRuns: Int): Long {
        val parsed = (
            EvaluationCsvParser.parse("text,labels\nParliament passes bill.,political") as
                EvaluationCsvParseResult.Success
            ).dataset
        val datasetId = evalRepo.importDataset("CSV Eval", "pol.csv", parsed)
        val unitId = evalRepo.getUnits(datasetId).single().id
        repeat(completedRuns) {
            val runId = evalRepo.beginClassificationRun(datasetId)
            evalRepo.recordRunUnitScores(runId, datasetId, unitId, listOf(LabelScore("political", 0.9f)), 1)
            evalRepo.markRunCompleted(runId, datasetId, 1)
        }
        return datasetId
    }

    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }
}
