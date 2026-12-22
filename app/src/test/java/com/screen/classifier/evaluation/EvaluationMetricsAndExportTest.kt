package com.screen.classifier.evaluation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.export.EvaluationCsvExporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvaluationMetricsAndExportTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var repository: EvaluationDatasetRepository
    private lateinit var exporter: EvaluationCsvExporter
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(1_700_000_000_000L)
        repository = EvaluationDatasetRepository(
            dao = database.evaluationDatasetDao(),
            clock = fakeClock,
        )
        exporter = EvaluationCsvExporter(repository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun computesBinaryMetricsAndRecalculatesInstantaneouslyAcrossThresholds() = runTest {
        val csv = """
            text,labels
            "Parliament passes bill.",1
            "Election debate tonight.",1
            "Mayor visits local school.",1
            "Best pasta recipe ever.",0
            "New movie trailer out now.",0
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Binary Eval", "binary.csv", parsed)
        val units = repository.observeUnits(datasetId).first()

        // Raw scores:
        // Unit 0 (GT: political): 0.90
        // Unit 1 (GT: political): 0.60
        // Unit 2 (GT: political): 0.30
        // Unit 3 (GT: none):      0.75
        // Unit 4 (GT: none):      0.10
        val rawScores = listOf(0.90f, 0.60f, 0.30f, 0.75f, 0.10f)
        repository.beginClassificationRun(datasetId)
        units.forEachIndexed { idx, unit ->
            repository.recordUnitScores(
                datasetId = datasetId,
                unitId = unit.id,
                scores = listOf(LabelScore("political", rawScores[idx])),
                completedUnitsCount = idx + 1,
            )
        }
        repository.markCompleted(datasetId, units.size)

        val dataset = repository.getDataset(datasetId)!!
        val storedScores = repository.getScores(datasetId)

        // At threshold 0.50:
        // Pred+: Unit 0 (TP), Unit 1 (TP), Unit 3 (FP)
        // Pred-: Unit 2 (FN), Unit 4 (TN)
        // TP=2, FP=1, TN=1, FN=1 -> P = 2/3, R = 2/3, F1 = 2/3
        val at05 = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = storedScores,
            threshold = 0.50f,
        )
        assertEquals(5, at05.summary.evaluatedUnitCount)
        val m05 = at05.summary.perLabel.single()
        assertEquals("political", m05.label)
        assertEquals(2, m05.tp)
        assertEquals(1, m05.fp)
        assertEquals(1, m05.tn)
        assertEquals(1, m05.fn)
        assertEquals(2.0 / 3.0, m05.precision, 1e-6)
        assertEquals(2.0 / 3.0, m05.recall, 1e-6)
        assertEquals(2.0 / 3.0, m05.f1, 1e-6)

        // Recompute at threshold 0.80 from the exact same stored raw scores:
        // Pred+: Unit 0 (TP)
        // Pred-: Unit 1 (FN), Unit 2 (FN), Unit 3 (TN), Unit 4 (TN)
        // TP=1, FP=0, TN=2, FN=2 -> P = 1.0, R = 1/3, F1 = 0.5
        val at08 = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = storedScores,
            threshold = 0.80f,
        )
        val m08 = at08.summary.perLabel.single()
        assertEquals(1, m08.tp)
        assertEquals(0, m08.fp)
        assertEquals(2, m08.tn)
        assertEquals(2, m08.fn)
        assertEquals(1.0, m08.precision, 1e-6)
        assertEquals(1.0 / 3.0, m08.recall, 1e-6)
        assertEquals(0.5, m08.f1, 1e-6)

        // Recompute at threshold 0.95 (edge case: zero predicted positives -> no NaN):
        // TP=0, FP=0, TN=2, FN=3 -> P = 0.0, R = 0.0, F1 = 0.0
        val at095 = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = storedScores,
            threshold = 0.95f,
        )
        val m095 = at095.summary.perLabel.single()
        assertEquals(0, m095.tp)
        assertEquals(0, m095.fp)
        assertEquals(2, m095.tn)
        assertEquals(3, m095.fn)
        assertEquals(0.0, m095.precision, 1e-6)
        assertEquals(0.0, m095.recall, 1e-6)
        assertEquals(0.0, m095.f1, 1e-6)
        assertFalse(m095.precision.isNaN())
        assertFalse(m095.f1.isNaN())
    }

    @Test
    fun handlesZeroGroundTruthPositivesEdgeCaseWithoutNaN() = runTest {
        val csv = """
            text,labels
            "Sunny beach day.",0
            "Morning coffee walk.",0
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("All Negatives", "neg.csv", parsed)
        val units = repository.getUnits(datasetId)

        repository.beginClassificationRun(datasetId)
        repository.recordUnitScores(
            datasetId = datasetId,
            unitId = units[0].id,
            scores = listOf(LabelScore("political", 0.80f)),
            completedUnitsCount = 1,
        )
        repository.recordUnitScores(
            datasetId = datasetId,
            unitId = units[1].id,
            scores = listOf(LabelScore("political", 0.15f)),
            completedUnitsCount = 2,
        )
        repository.markCompleted(datasetId, 2)

        val dataset = repository.getDataset(datasetId)!!
        val result = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = repository.getScores(datasetId),
            threshold = 0.50f,
        )

        val m = result.summary.perLabel.single()
        assertEquals(0, m.tp)
        assertEquals(1, m.fp)
        assertEquals(1, m.tn)
        assertEquals(0, m.fn)
        assertEquals(0, m.support)
        assertEquals(0.0, m.precision, 1e-6)
        assertEquals(0.0, m.recall, 1e-6)
        assertEquals(0.0, m.f1, 1e-6)
    }

    @Test
    fun computesMultiLabelMetricsAndFiltersFpFnDrillDown() = runTest {
        val csv = """
            text,labels
            "Parliament passes tax reform.",political;economy
            "Central bank raises interest rates.",economy
            "Election poll shows tight race.",political
            "Homemade sourdough bread recipe.",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Multi-Label Bench", "multi.csv", parsed)
        val units = repository.getUnits(datasetId)

        repository.beginClassificationRun(datasetId)
        // Unit 0 (GT: political, economy): political=0.90 (TP), economy=0.40 (FN)
        repository.recordUnitScores(
            datasetId,
            units[0].id,
            listOf(LabelScore("political", 0.90f), LabelScore("economy", 0.40f)),
            1,
        )
        // Unit 1 (GT: economy): political=0.70 (FP), economy=0.85 (TP)
        repository.recordUnitScores(
            datasetId,
            units[1].id,
            listOf(LabelScore("political", 0.70f), LabelScore("economy", 0.85f)),
            2,
        )
        // Unit 2 (GT: political): political=0.35 (FN), economy=0.60 (FP)
        repository.recordUnitScores(
            datasetId,
            units[2].id,
            listOf(LabelScore("political", 0.35f), LabelScore("economy", 0.60f)),
            3,
        )
        // Unit 3 (GT: none): political=0.10 (TN), economy=0.15 (TN)
        repository.recordUnitScores(
            datasetId,
            units[3].id,
            listOf(LabelScore("political", 0.10f), LabelScore("economy", 0.15f)),
            4,
        )
        repository.markCompleted(datasetId, 4)

        val dataset = repository.getDataset(datasetId)!!
        val computed = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = repository.getScores(datasetId),
            threshold = 0.50f,
        )

        assertEquals(2, computed.summary.perLabel.size)
        val political = computed.summary.perLabel.first { it.label == "political" }
        val economy = computed.summary.perLabel.first { it.label == "economy" }

        // political: TP=1 (u0), FP=1 (u1), TN=1 (u3), FN=1 (u2) -> P=0.5, R=0.5, F1=0.5
        assertEquals(1, political.tp)
        assertEquals(1, political.fp)
        assertEquals(1, political.tn)
        assertEquals(1, political.fn)
        assertEquals(0.5, political.precision, 1e-6)
        assertEquals(0.5, political.recall, 1e-6)
        assertEquals(0.5, political.f1, 1e-6)

        // economy: TP=1 (u1), FP=1 (u2), TN=1 (u3), FN=1 (u0) -> P=0.5, R=0.5, F1=0.5
        assertEquals(1, economy.tp)
        assertEquals(1, economy.fp)
        assertEquals(1, economy.tn)
        assertEquals(1, economy.fn)
        assertEquals(0.5, economy.precision, 1e-6)
        assertEquals(0.5, economy.recall, 1e-6)
        assertEquals(0.5, economy.f1, 1e-6)

        // Micro & Macro
        assertEquals(2, computed.summary.microTp)
        assertEquals(2, computed.summary.microFp)
        assertEquals(2, computed.summary.microTn)
        assertEquals(2, computed.summary.microFn)
        assertEquals(0.5, computed.summary.microF1, 1e-6)
        assertEquals(0.5, computed.summary.macroF1, 1e-6)

        // Drill-down: False Positives for political -> Unit 1
        val politicalFps = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = computed.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_POSITIVE,
            label = "political",
        )
        assertEquals(1, politicalFps.size)
        assertEquals(units[1].id, politicalFps.single().unitId)
        assertEquals("Central bank raises interest rates.", politicalFps.single().text)
        assertEquals(listOf("economy"), politicalFps.single().groundTruthLabels)
        assertEquals(0.70f, politicalFps.single().scoresByLabel["political"]!!, 1e-4f)
        assertEquals(0.85f, politicalFps.single().scoresByLabel["economy"]!!, 1e-4f)

        // Drill-down: False Negatives for economy -> Unit 0
        val economyFns = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = computed.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_NEGATIVE,
            label = "economy",
        )
        assertEquals(1, economyFns.size)
        assertEquals(units[0].id, economyFns.single().unitId)

        // Drill-down across all labels for FN -> Unit 0 and Unit 2
        val allFns = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = computed.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_NEGATIVE,
            label = null,
        )
        assertEquals(listOf(units[0].id, units[2].id), allFns.map { it.unitId })

        // Drill-down search filter
        val searchFiltered = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = computed.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_NEGATIVE,
            label = null,
            searchQuery = "election",
        )
        assertEquals(listOf(units[2].id), searchFiltered.map { it.unitId })
    }

    @Test
    fun exportsPredictionsAndSummaryMetricsCsvWithRfc4180Escaping() = runTest {
        val csv = """
            text,labels
            "Budget, ""taxes"", and parliament",political;economy
            "Baking bread at home",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Export, \"Test\"", "export.csv", parsed)
        val units = repository.getUnits(datasetId)

        repository.beginClassificationRun(datasetId)
        repository.recordUnitScores(
            datasetId,
            units[0].id,
            listOf(LabelScore("political", 0.92f), LabelScore("economy", 0.45f)),
            1,
        )
        repository.recordUnitScores(
            datasetId,
            units[1].id,
            listOf(LabelScore("political", 0.12f), LabelScore("economy", 0.08f)),
            2,
        )
        repository.markCompleted(datasetId, 2)

        val predictionsOut = ByteArrayOutputStream()
        val predictionRows = exporter.writePredictionsCsv(datasetId, predictionsOut, threshold = 0.50f)
        assertEquals(2, predictionRows)
        val predictionsCsv = predictionsOut.toString(Charsets.UTF_8.name())
        val predLines = predictionsCsv.trim().lines()
        assertEquals(3, predLines.size)
        assertEquals(EvaluationCsvExporter.PREDICTIONS_COLUMNS.joinToString(","), predLines[0])
        assertTrue(predLines[1].contains("\"Budget, \"\"taxes\"\", and parliament\""))
        assertTrue(predLines[1].contains("political;economy"))
        assertTrue(predLines[1].contains("economy=0.4500;political=0.9200"))
        assertTrue(predLines[1].contains("economy=FN;political=TP"))
        assertTrue(predLines[1].endsWith(",0.50"))

        val summaryOut = ByteArrayOutputStream()
        val labelRows = exporter.writeSummaryMetricsCsv(datasetId, summaryOut, threshold = 0.50f)
        assertEquals(2, labelRows)
        val summaryCsv = summaryOut.toString(Charsets.UTF_8.name())
        val summaryLines = summaryCsv.trim().lines()
        // Header + 2 per-label rows + MICRO_AVG + MACRO_AVG = 5 lines
        assertEquals(5, summaryLines.size)
        assertEquals(EvaluationCsvExporter.SUMMARY_COLUMNS.joinToString(","), summaryLines[0])
        assertTrue(summaryLines[1].contains("\"Export, \"\"Test\"\"\""))
        assertTrue(summaryLines[1].contains(",0.50,political,1,0,1,0,1.0000,1.0000,1.0000,1,1,2"))
        assertTrue(summaryLines[2].contains(",0.50,economy,0,0,1,1,0.0000,0.0000,0.0000,1,0,2"))
        assertTrue(summaryLines[3].contains(",MICRO_AVG,1,0,2,1,1.0000,0.5000,0.6667,2,1,2"))
        assertTrue(summaryLines[4].contains(",MACRO_AVG,,,,,0.5000,0.5000,0.5000,,,2"))
    }

    @Test
    fun exportsSessionBackedDatasetEncodingUnlabeledBlankAndExplicitNegativeNone() = runTest {
        val sessionRepo = SessionRepository(database.sessionDao())
        val contentUnitRepo = ContentUnitRepository(database.contentUnitDao())
        val groundTruthRepo = GroundTruthRepository(
            groundTruthDao = database.contentUnitGroundTruthDao(),
            contentUnitRepository = contentUnitRepo,
            clock = fakeClock,
        )

        val session = sessionRepo.startSession(1_700_000_000_000L)
        contentUnitRepo.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax reform", "news", false),
                ParsedContentUnit(ContentType.REEL, "Sunny beach vacation", "travel", false),
                ParsedContentUnit(ContentType.COMMENT, "Unlabeled scored post", "user1", false),
                ParsedContentUnit(ContentType.FEED_POST, "Labeled unscored post", "user2", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val units = contentUnitRepo.getContentUnitsForSession(session.id)

        // Unit 0: positive multi-label (politics;economy), scored
        groundTruthRepo.setLabels(session.id, units[0].id, listOf("politics", "economy"))
        // Unit 1: explicit negative (empty list), scored
        groundTruthRepo.setLabels(session.id, units[1].id, emptyList())
        // Unit 2: unlabeled, scored
        // Unit 3: positive label (politics), unscored
        groundTruthRepo.setLabels(session.id, units[3].id, listOf("politics"))

        val datasetId = repository.createSessionDataset(
            name = "Session Eval",
            sessionIds = listOf(session.id),
            candidateLabels = listOf("politics", "economy"),
        )
        repository.beginClassificationRun(datasetId)
        repository.recordSessionUnitScores(
            datasetId = datasetId,
            contentUnitId = units[0].id,
            scores = listOf(LabelScore("politics", 0.90f), LabelScore("economy", 0.40f)),
            completedUnitsCount = 1,
        )
        repository.recordSessionUnitScores(
            datasetId = datasetId,
            contentUnitId = units[1].id,
            scores = listOf(LabelScore("politics", 0.70f), LabelScore("economy", 0.10f)),
            completedUnitsCount = 2,
        )
        repository.recordSessionUnitScores(
            datasetId = datasetId,
            contentUnitId = units[2].id,
            scores = listOf(LabelScore("politics", 0.85f), LabelScore("economy", 0.20f)),
            completedUnitsCount = 3,
        )
        repository.markCompleted(datasetId, 3)

        val predictionsCsv = exporter.exportPredictionsCsv(datasetId, threshold = 0.50f)
        val predLines = predictionsCsv.trim().lines()
        // Header + 4 units
        assertEquals(5, predLines.size)
        assertEquals(EvaluationCsvExporter.PREDICTIONS_COLUMNS.joinToString(","), predLines[0])
        // Unit 0: positive semicolon-separated, scored -> outcomes present
        assertEquals(
            "${units[0].id},0,Parliament passes tax reform,politics;economy,politics,economy=0.4000;politics=0.9000,economy=FN;politics=TP,0.50",
            predLines[1],
        )
        // Unit 1: explicit negative encoded as "none", scored -> outcomes present
        assertEquals(
            "${units[1].id},1,Sunny beach vacation,none,politics,economy=0.1000;politics=0.7000,economy=TN;politics=FP,0.50",
            predLines[2],
        )
        // Unit 2: unlabeled encoded as blank, scored -> predictions & scores present, outcomes blank
        assertEquals(
            "${units[2].id},2,Unlabeled scored post,,politics,economy=0.2000;politics=0.8500,,0.50",
            predLines[3],
        )
        // Unit 3: labeled, unscored -> ground truth present, predictions/scores/outcomes blank
        assertEquals(
            "${units[3].id},3,Labeled unscored post,politics,,,,0.50",
            predLines[4],
        )

        // Summary metrics strictly over evaluated units (Units 0 & 1 only -> evaluated_units = 2)
        // politics: TP=1 (u0), FP=1 (u1), TN=0, FN=0 -> P=0.5, R=1.0, F1=2/3
        // economy: TP=0, FP=0, TN=1 (u1), FN=1 (u0) -> P=0.0, R=0.0, F1=0.0
        val summaryCsv = exporter.exportSummaryMetricsCsv(datasetId, threshold = 0.50f)
        val summaryLines = summaryCsv.trim().lines()
        assertEquals(5, summaryLines.size)
        assertTrue(summaryLines[1].endsWith(",0.50,politics,1,1,0,0,0.5000,1.0000,0.6667,1,2,2"))
        assertTrue(summaryLines[2].endsWith(",0.50,economy,0,0,1,1,0.0000,0.0000,0.0000,1,0,2"))
        assertTrue(summaryLines[3].endsWith(",MICRO_AVG,1,1,1,1,0.5000,0.5000,0.5000,2,2,2"))
        assertTrue(summaryLines[4].endsWith(",MACRO_AVG,,,,,0.2500,0.5000,0.3333,,,2"))
    }

    @Test
    fun exportsPartiallyLabeledCsvDatasetEncodingUnlabeledBlankAndExplicitNegativeNone() = runTest {
        val csv = """
            text,labels
            "Election debate tonight",political
            "Best pasta recipe",
            "City council meeting",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Partial CSV", "partial.csv", parsed)
        val units = repository.getUnits(datasetId)

        // Clear row 2 to unlabeled
        repository.clearCsvUnitGroundTruth(units[2].id)

        repository.beginClassificationRun(datasetId)
        repository.recordUnitScores(datasetId, units[0].id, listOf(LabelScore("political", 0.90f)), 1)
        repository.recordUnitScores(datasetId, units[1].id, listOf(LabelScore("political", 0.15f)), 2)
        repository.recordUnitScores(datasetId, units[2].id, listOf(LabelScore("political", 0.80f)), 3)
        repository.markCompleted(datasetId, 3)

        val predictionsCsv = exporter.exportPredictionsCsv(datasetId, threshold = 0.50f)
        val predLines = predictionsCsv.trim().lines()
        assertEquals(4, predLines.size)
        assertEquals(
            "${units[0].id},0,Election debate tonight,political,political,political=0.9000,political=TP,0.50",
            predLines[1],
        )
        assertEquals(
            "${units[1].id},1,Best pasta recipe,none,,political=0.1500,political=TN,0.50",
            predLines[2],
        )
        assertEquals(
            "${units[2].id},2,City council meeting,,political,political=0.8000,,0.50",
            predLines[3],
        )

        val summaryCsv = exporter.exportSummaryMetricsCsv(datasetId, threshold = 0.50f)
        val summaryLines = summaryCsv.trim().lines()
        // Header + 1 label row (strictly 2 evaluated units: row 0 TP and row 1 TN)
        assertEquals(2, summaryLines.size)
        assertTrue(summaryLines[1].endsWith(",0.50,political,1,0,1,0,1.0000,1.0000,1.0000,1,1,2"))
    }

    private class FakeClock(private var currentMillis: Long) : Clock {
        override fun nowMillis(): Long = currentMillis
    }
}
