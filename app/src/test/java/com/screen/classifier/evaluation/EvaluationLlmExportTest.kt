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
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.export.EvaluationCsvExporter
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvaluationLlmExportTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var evalRepo: EvaluationDatasetRepository
    private lateinit var sessionRepo: SessionRepository
    private lateinit var contentUnitRepo: ContentUnitRepository
    private lateinit var groundTruthRepo: GroundTruthRepository
    private lateinit var promptRepo: ClassificationPromptRepository
    private lateinit var exporter: EvaluationCsvExporter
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
        exporter = EvaluationCsvExporter(evalRepo)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun exportsLlmPredictionsCsvWithCodeLabelRawOutputParseStatusAndOutcomes() = runTest {
        val csv = """
            text,labels
            "Parliament passes tax law.",1
            "Pasta recipe with basil.",0
            "Ambiguous post.",1
            "Error post.",0
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = evalRepo.importDataset("Binary Eval", "binary.csv", parsed)
        val units = evalRepo.getUnits(datasetId)

        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify political vs non-political.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        val runId = evalRepo.createLlmRun(
            datasetId = datasetId,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            prompt = prompt,
            totalUnits = units.size,
        )
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[0].id, "1", "political", "1", LlmParseStatus.VALID, 1)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[1].id, "2", "non-political", "2", LlmParseStatus.VALID, 2)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[2].id, null, null, "not sure, maybe 1", LlmParseStatus.INVALID_OUTPUT, 3)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[3].id, null, null, "context error", LlmParseStatus.INFERENCE_ERROR, 4)
        evalRepo.markRunCompleted(runId, datasetId, units.size)

        val exported = exporter.exportRunPredictionsCsv(datasetId = datasetId, runId = runId)
        val lines = exported.trimEnd('\n').lines()
        assertEquals(5, lines.size)
        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability,probability_political,probability_non-political",
            lines[0],
        )
        // A generative model gives no probabilities
        assertTrue(lines.drop(1).all { it.endsWith(",,,") })

        // Row 0: TP for political, TN for non-political
        assertTrue(lines[1].contains(",political,1,political,1,VALID,"))
        assertTrue(lines[1].contains("non-political=TN;political=TP"))

        // Row 1: legacy explicit negative ("none") aligned to non-political -> TP for non-political, TN for political
        assertTrue(lines[2].contains(",none,2,non-political,2,VALID,"))
        assertTrue(lines[2].contains("non-political=TP;political=TN"))

        // Row 2: INVALID_OUTPUT preserves quoted raw output and has blank outcomes
        assertTrue(lines[3].contains(",political,,,\"not sure, maybe 1\",INVALID_OUTPUT,"))

        // Row 3: INFERENCE_ERROR preserves raw error text and has blank outcomes
        assertTrue(lines[4].contains(",none,,,context error,INFERENCE_ERROR,"))
    }

    @Test
    fun exportsLlmSummaryMetricsCsvWithInvalidCountsAndAggregates() = runTest {
        val csv = """
            text,labels
            "Senate votes on budget.",political
            "Flash sale 50% off.",commercial
            "Weekend hike with friends.",personal
            "Unclear post.",commercial
            "Crash post.",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = evalRepo.importDataset("MultiClass Eval", "multi.csv", parsed)
        val units = evalRepo.getUnits(datasetId)

        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Three Class Scheme",
                instructions = "Classify into political, commercial, or personal.",
                classes = listOf(
                    ClassificationPromptClass("political", "A"),
                    ClassificationPromptClass("commercial", "B"),
                    ClassificationPromptClass("personal", "C"),
                ),
                negativeClassLabel = null,
            ),
        )
        val runId = evalRepo.createLlmRun(
            datasetId = datasetId,
            modelName = "Qwen3-1.7B.gguf",
            prompt = prompt,
            totalUnits = units.size,
        )
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[0].id, "A", "political", "A", LlmParseStatus.VALID, 1)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[1].id, "C", "personal", "C", LlmParseStatus.VALID, 2)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[2].id, "C", "personal", "C", LlmParseStatus.VALID, 3)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[3].id, null, null, "Z", LlmParseStatus.INVALID_OUTPUT, 4)
        evalRepo.recordRunLlmPrediction(runId, datasetId, units[4].id, null, null, "OOM", LlmParseStatus.INFERENCE_ERROR, 5)
        evalRepo.markRunCompleted(runId, datasetId, units.size)

        val exported = exporter.exportRunSummaryMetricsCsv(datasetId = datasetId, runId = runId)
        val lines = exported.trimEnd('\n').lines()
        // Header + 3 classes + MICRO_AVG + MACRO_AVG = 6 lines
        assertEquals(6, lines.size)
        assertEquals(EvaluationCsvExporter.LLM_SUMMARY_COLUMNS.joinToString(","), lines[0])
        assertTrue(lines[1].contains("$runId,LOCAL_LLM,Qwen3-1.7B.gguf,Three Class Scheme,political,1,0,2,0,1.0000,1.0000,1.0000,1,1,3,1,1"))
        assertTrue(lines[2].contains(",commercial,0,0,2,1,0.0000,0.0000,0.0000,1,0,3,1,1"))
        assertTrue(lines[3].contains(",personal,1,1,1,0,0.5000,1.0000,0.6667,1,2,3,1,1"))
        assertTrue(lines[4].contains(",MICRO_AVG,2,1,5,1,0.6667,0.6667,0.6667,3,3,3,1,1"))
        assertTrue(lines[5].contains(",MACRO_AVG,,,,,0.5000,0.6667,0.5556,,,3,1,1"))
    }

    @Test
    fun exportsSessionBackedLlmRunAndRetainsOnnxRunExportSeparately() = runTest {
        val s1 = sessionRepo.startSession(1_700_000_000_000L)
        contentUnitRepo.recordContentUnits(
            sessionId = s1.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "City council passes bill", "news", false),
                ParsedContentUnit(ContentType.REEL, "Unlabeled cooking video", "chef", false),
            ),
            capturedAtMillis = 1_700_000_001_000L,
        )
        val cuList = contentUnitRepo.getContentUnitsForSession(s1.id)
        // Only label unit 0; leave unit 1 unlabeled
        groundTruthRepo.setLabels(s1.id, cuList[0].id, listOf("political"))

        val datasetId = evalRepo.createSessionDataset(
            name = "Session Dual Run",
            sessionIds = listOf(s1.id),
            candidateLabels = listOf("political"),
        )

        // ONNX run
        fakeClock.now = 1_700_000_010_000L
        val onnxRunId = evalRepo.createOnnxRun(
            datasetId = datasetId,
            modelName = "mdeberta.onnx",
            candidateLabels = listOf("political"),
            hypothesisTemplate = "This text is about {}.",
            totalUnits = 2,
        )
        evalRepo.recordRunSessionUnitScores(onnxRunId, datasetId, cuList[0].id, listOf(LabelScore("political", 0.90f)), 1)
        evalRepo.recordRunSessionUnitScores(onnxRunId, datasetId, cuList[1].id, listOf(LabelScore("political", 0.20f)), 2)
        evalRepo.markRunCompleted(onnxRunId, datasetId, 2)

        // LLM run
        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify political posts.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        fakeClock.now = 1_700_000_020_000L
        val llmRunId = evalRepo.createLlmRun(
            datasetId = datasetId,
            modelName = "Qwen3-1.7B.gguf",
            prompt = prompt,
            totalUnits = 2,
        )
        evalRepo.recordRunSessionLlmPrediction(llmRunId, datasetId, cuList[0].id, "1", "political", "1", LlmParseStatus.VALID, 1)
        evalRepo.recordRunSessionLlmPrediction(llmRunId, datasetId, cuList[1].id, "2", "non-political", "2", LlmParseStatus.VALID, 2)
        evalRepo.markRunCompleted(llmRunId, datasetId, 2)

        val onnxCsv = exporter.exportRunPredictionsCsv(datasetId, onnxRunId, threshold = 0.50f)
        assertEquals(EvaluationCsvExporter.PREDICTIONS_COLUMNS.joinToString(","), onnxCsv.lines().first())
        assertTrue(onnxCsv.contains("political=0.9000"))

        val llmCsv = exporter.exportRunPredictionsCsv(datasetId, llmRunId)
        val llmLines = llmCsv.trimEnd('\n').lines()
        assertEquals(3, llmLines.size)
        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability,probability_political,probability_non-political",
            llmLines[0],
        )
        assertTrue(llmLines[1].contains(",political,1,political,1,VALID,non-political=TN;political=TP"))
        // Unlabeled unit 1 has blank ground truth and blank outcomes
        assertTrue(llmLines[2].endsWith(",,2,non-political,2,VALID,,,,"))
    }

    @Test
    fun predictionsCsvOfADecisionModelRunEndsWithUnroundedProbabilityColumns() = runTest {
        val classes = listOf(
            ClassificationPromptClass("politics", "A"),
            ClassificationPromptClass("sports", "B"),
            ClassificationPromptClass("other", "C"),
        )
        val (datasetId, runId) = createCsvBackedRun(listOf("Vote today.", "Unread post.", "Not reached."), classes)
        val units = evalRepo.getUnits(datasetId)
        evalRepo.recordRunLlmPrediction(
            runId, datasetId, units[0].id, "A", "politics", "A", LlmParseStatus.VALID, 1,
            classProbabilities = listOf(
                ClassProbability("politics", "A", 0.93456787f),
                ClassProbability("sports", "B", 0.06541213f),
                ClassProbability("other", "C", 0.00002f),
            ),
        )
        evalRepo.recordRunLlmPrediction(
            runId, datasetId, units[1].id, null, null, "context error", LlmParseStatus.INFERENCE_ERROR, 2,
        )

        val lines = withDefaultLocale(Locale.GERMANY) { exporter.exportRunPredictionsCsv(datasetId, runId) }
            .trimEnd('\n').lines()

        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability,probability_politics,probability_sports,probability_other",
            lines[0],
        )
        assertTrue(lines[1], lines[1].endsWith(",A,politics,A,VALID,other=TN;politics=FP;sports=TN,0.93456787,0.93456787,0.06541213,0.00002"))
        assertTrue(lines[2], lines[2].endsWith(",,,context error,INFERENCE_ERROR,,,,,"))
        assertTrue(lines[3], lines[3].endsWith(",Not reached.,none,,,,,,,,,"))
    }

    @Test
    fun predictionsCsvOfASessionBackedRunHasProbabilityColumns() = runTest {
        val session = sessionRepo.startSession(1_700_000_000_000L)
        contentUnitRepo.recordContentUnits(
            sessionId = session.id,
            units = listOf(ParsedContentUnit(ContentType.FEED_POST, "Guitar tutorial", "music", false)),
            capturedAtMillis = 1_700_000_001_000L,
        )
        val datasetId = evalRepo.createSessionDataset("Session d1", listOf(session.id), listOf("political"))
        val runId = createRun(datasetId, BINARY_CLASSES, totalUnits = 1)
        evalRepo.recordRunSessionLlmPrediction(
            runId, datasetId, contentUnitRepo.getContentUnitsForSession(session.id).single().id,
            "2", "non-political", "2", LlmParseStatus.VALID, 1,
            classProbabilities = listOf(
                ClassProbability("political", "1", 0.25f),
                ClassProbability("non-political", "2", 0.75f),
            ),
        )

        val lines = exporter.exportRunPredictionsCsv(datasetId, runId).trimEnd('\n').lines()

        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability,probability_political,probability_non-political",
            lines[0],
        )
        assertTrue(lines[1], lines[1].endsWith(",2,non-political,2,VALID,,0.75,0.25,0.75"))
    }

    @Test
    fun probabilityColumnHeadersAreEscapedWhenLabelsContainCommasOrQuotes() = runTest {
        val (datasetId, runId) = createCsvBackedRun(
            listOf("Vote today."),
            listOf(
                ClassificationPromptClass("news, politics", "1"),
                ClassificationPromptClass("so-called \"other\"", "2"),
            ),
        )

        val header = exporter.exportRunPredictionsCsv(datasetId, runId).lines().first()

        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability," +
                "\"probability_news, politics\",\"probability_so-called \"\"other\"\"\"",
            header,
        )
    }

    @Test
    fun probabilityColumnHeadersNameTheCodeWhenLabelsAreTheSame() = runTest {
        // Control characters in labels are stored as spaces, so two labels can become the same.
        val (datasetId, runId) = createCsvBackedRun(listOf("Vote today."), BINARY_CLASSES)
        evalRepo.recordRunLlmPrediction(
            runId, datasetId, evalRepo.getUnits(datasetId).single().id, "2", "Party politics", "2",
            LlmParseStatus.VALID, 1,
            classProbabilities = listOf(
                ClassProbability("party politics", "1", 0.25f),
                ClassProbability("Party politics", "2", 0.75f),
            ),
        )

        val lines = exporter.exportRunPredictionsCsv(datasetId, runId).trimEnd('\n').lines()

        assertEquals(
            "$EXISTING_COLUMNS,predicted_probability," +
                "probability_party politics (code: 1),probability_Party politics (code: 2)",
            lines[0],
        )
        assertTrue(lines[1], lines[1].endsWith(",0.75,0.25,0.75"))
    }

    private suspend fun createCsvBackedRun(
        texts: List<String>,
        classes: List<ClassificationPromptClass>,
    ): Pair<Long, Long> {
        val csv = "text,labels\n" + texts.joinToString("\n") { "$it," }
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = evalRepo.importDataset("Probabilities", "probabilities.csv", parsed)
        return datasetId to createRun(datasetId, classes, texts.size)
    }

    private suspend fun createRun(
        datasetId: Long,
        classes: List<ClassificationPromptClass>,
        totalUnits: Int,
    ): Long {
        val prompt = promptRepo.createPrompt(ClassificationPromptDraft("Topics", "Choose the topic.", classes))
        return evalRepo.createLlmRun(datasetId, "d1-2B-Q4_0.gguf", prompt, totalUnits)
    }

    private inline fun <T> withDefaultLocale(locale: Locale, block: () -> T): T {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return block()
        } finally {
            Locale.setDefault(previous)
        }
    }

    private companion object {
        const val EXISTING_COLUMNS = "unit_id,row_index,text,ground_truth_labels,predicted_code," +
            "predicted_label,raw_output,parse_status,outcomes"

        val BINARY_CLASSES = listOf(
            ClassificationPromptClass("political", "1"),
            ClassificationPromptClass("non-political", "2"),
        )
    }

    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }
}
