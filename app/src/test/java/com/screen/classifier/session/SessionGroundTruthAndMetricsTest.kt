package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.domain.ScoredGroundTruthUnit
import com.screen.classifier.export.SessionCsvExporter
import com.screen.classifier.export.SessionLabelCsvImporter
import com.screen.classifier.export.SessionLabelCsvParseResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
class SessionGroundTruthAndMetricsTest {

    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository
    private lateinit var groundTruthRepository: GroundTruthRepository
    private lateinit var csvExporter: SessionCsvExporter
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(1_700_000_000_000L)
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        classificationRepository = SessionClassificationRepository(
            dao = database.sessionClassificationDao(),
            clock = fakeClock,
        )
        groundTruthRepository = GroundTruthRepository(
            groundTruthDao = database.contentUnitGroundTruthDao(),
            contentUnitRepository = contentUnitRepository,
            clock = fakeClock,
        )
        csvExporter = SessionCsvExporter(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            groundTruthRepository = groundTruthRepository,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun manualTaggingPersistsSeparatelyAndSurvivesClassificationReruns() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "news", false),
                ParsedContentUnit(ContentType.REEL, "Sourdough bread tutorial", "baker", false),
                ParsedContentUnit(ContentType.COMMENT, "Interesting policy shift", "reader", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val units = contentUnitRepository.getContentUnitsForSession(session.id)

        // Single-label positive, explicit negative, and multi-label toggle
        groundTruthRepository.setLabels(session.id, units[0].id, listOf("political"))
        groundTruthRepository.setLabels(session.id, units[1].id, emptyList())
        groundTruthRepository.toggleLabel(session.id, units[2].id, "political")
        groundTruthRepository.toggleLabel(session.id, units[2].id, "economy")

        val beforeRun = groundTruthRepository.observeForSession(session.id).first()
        assertEquals(3, beforeRun.size)
        assertEquals(listOf("political"), beforeRun[units[0].id]!!.labels)
        assertEquals(emptyList<String>(), beforeRun[units[1].id]!!.labels)
        assertEquals(listOf("political", "economy"), beforeRun[units[2].id]!!.labels)

        // Toggle off a label and clear another
        groundTruthRepository.toggleLabel(session.id, units[2].id, "political")
        assertEquals(listOf("economy"), groundTruthRepository.getForSession(session.id)[units[2].id]!!.labels)

        // Run classification TWICE to ensure re-running never overwrites manual ground truth
        val runner = SessionClassificationRunner(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            classifyUnit = { text, labels, template ->
                Result.success(
                    ZeroShotClassificationResult(
                        text = text,
                        hypothesisTemplate = template,
                        scores = labels.map { LabelScore(it, 0.77f) },
                    ),
                )
            },
            clock = fakeClock,
        )

        val run1 = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8",
            hypothesisTemplate = "This text is about {}.",
            labels = listOf("political"),
            totalUnits = units.size,
        )
        assertTrue(runner.run(run1) is SessionClassificationOutcome.Completed)

        val run2 = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8",
            hypothesisTemplate = "This text is about {}.",
            labels = listOf("political", "economy"),
            totalUnits = units.size,
        )
        assertTrue(runner.run(run2) is SessionClassificationOutcome.Completed)

        // Ground truth annotations remain completely intact
        val afterReruns = groundTruthRepository.getForSession(session.id)
        assertEquals(listOf("political"), afterReruns[units[0].id]!!.labels)
        assertEquals(emptyList<String>(), afterReruns[units[1].id]!!.labels)
        assertEquals(listOf("economy"), afterReruns[units[2].id]!!.labels)

        // Clearing returns a unit to unlabeled
        groundTruthRepository.clearAnnotation(units[2].id)
        assertNull(groundTruthRepository.getForSession(session.id)[units[2].id])
    }

    @Test
    fun roundTripSessionCsvExportAndExternalLabelReimportMatchesByUnitId() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Election debate \"highlights\", live", "news", false),
                ParsedContentUnit(ContentType.REEL, "Pasta recipe", "chef", false),
                ParsedContentUnit(ContentType.COMMENT, "Tax policy matters", "user1", false),
                ParsedContentUnit(ContentType.COMMENT, "Unlabeled comment", "user2", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val units = contentUnitRepository.getContentUnitsForSession(session.id)

        // Export initial Session CSV (ground_truth_labels column is blank)
        val exportedCsv = csvExporter.exportSessionCsv(session.id)
        assertTrue(exportedCsv.lines().first().endsWith(",ground_truth_labels"))

        // Simulate external annotation in a spreadsheet:
        // - unit 0 -> 1 (binary positive -> political)
        // - unit 1 -> 0 (explicit negative -> emptyList)
        // - unit 2 -> political;economy (multi-label)
        // - unit 3 -> blank (skipped, stays unlabeled)
        // - unit 999999 -> political (unmatched ID)
        val externallyLabeledCsv = """
            unit_id,session_id,text,ground_truth_labels
            ${units[0].id},${session.id},"Election debate ""highlights"", live",1
            ${units[1].id},${session.id},Pasta recipe,0
            ${units[2].id},${session.id},Tax policy matters,political;economy
            ${units[3].id},${session.id},Unlabeled comment,
            999999,${session.id},Non-existent unit,political
        """.trimIndent()

        val parseResult = SessionLabelCsvImporter.parse(externallyLabeledCsv)
        assertTrue(parseResult is SessionLabelCsvParseResult.Success)
        val parsed = (parseResult as SessionLabelCsvParseResult.Success).parsed
        assertEquals(4, parsed.entries.size)
        assertEquals(1, parsed.skippedBlankCount)

        val summary = groundTruthRepository.importLabels(
            entries = parsed.entries,
            skippedBlankCount = parsed.skippedBlankCount,
            sessionId = session.id,
        )
        assertEquals(3, summary.updatedCount)
        assertEquals(1, summary.skippedBlankCount)
        assertEquals(listOf(999999L), summary.unmatchedUnitIds)

        val stored = groundTruthRepository.getForSession(session.id)
        assertEquals(3, stored.size)
        assertEquals(listOf("political"), stored[units[0].id]!!.labels)
        assertEquals(emptyList<String>(), stored[units[1].id]!!.labels)
        assertEquals(listOf("political", "economy"), stored[units[2].id]!!.labels)
        assertNull(stored[units[3].id])

        // Re-exporting Session CSV now includes the ground-truth labels (and "none" for explicit negative)
        val reExportedCsv = csvExporter.exportSessionCsv(session.id)
        val lines = reExportedCsv.trim().lines()
        assertTrue(lines[1].endsWith(",political"))
        assertTrue(lines[2].endsWith(",none"))
        assertTrue(lines[3].endsWith(",political;economy"))
        assertTrue(lines[4].endsWith(","))

        // Re-importing our own re-exported CSV round-trips cleanly
        val roundTripParse = SessionLabelCsvImporter.parse(reExportedCsv)
        assertTrue(roundTripParse is SessionLabelCsvParseResult.Success)
        val roundTripSummary = groundTruthRepository.importLabels(
            entries = (roundTripParse as SessionLabelCsvParseResult.Success).parsed.entries,
            skippedBlankCount = roundTripParse.parsed.skippedBlankCount,
            sessionId = session.id,
        )
        assertEquals(3, roundTripSummary.updatedCount)
        assertEquals(1, roundTripSummary.skippedBlankCount)
        assertTrue(roundTripSummary.unmatchedUnitIds.isEmpty())
    }

    @Test
    fun computesSessionEvaluationMetricsThresholdTuningAndDrillDownExcludingUnlabeledUnits() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Senate votes on healthcare", "news", false),
                ParsedContentUnit(ContentType.FEED_POST, "City council housing vote", "local", false),
                ParsedContentUnit(ContentType.REEL, "Viral cat video", "pets", false),
                ParsedContentUnit(ContentType.COMMENT, "Nice sunset!", "travel", false),
                ParsedContentUnit(ContentType.COMMENT, "Unlabeled unit should be ignored", "anon", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val units = contentUnitRepository.getContentUnitsForSession(session.id)

        // Manually label the first 4 units; leave unit 4 unlabeled
        groundTruthRepository.setLabels(session.id, units[0].id, listOf("political"))
        groundTruthRepository.setLabels(session.id, units[1].id, listOf("political"))
        groundTruthRepository.setLabels(session.id, units[2].id, emptyList())
        groundTruthRepository.setLabels(session.id, units[3].id, emptyList())

        // Persist raw classification scores for all 5 units
        val scoresByUnitIndex = listOf(0.91f, 0.42f, 0.68f, 0.12f, 0.99f)
        val runId = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8",
            hypothesisTemplate = "This text is about {}.",
            labels = listOf("political"),
            totalUnits = units.size,
        )
        classificationRepository.markRunRunning(runId, units.size)
        units.forEachIndexed { idx, unit ->
            classificationRepository.recordUnitScores(
                runId = runId,
                sessionId = session.id,
                contentUnitId = unit.id,
                scores = listOf(LabelScore("political", scoresByUnitIndex[idx])),
                processedUnitsCount = idx + 1,
            )
        }
        classificationRepository.markRunCompleted(runId, units.size, units.size)

        val storedScoresByUnit = classificationRepository.getLatestScoresForSession(session.id)
            .groupBy { it.contentUnitId }
        val storedGt = groundTruthRepository.getForSession(session.id)

        val evaluatedInputs = units.mapIndexedNotNull { idx, unit ->
            val gt = storedGt[unit.id] ?: return@mapIndexedNotNull null
            val scores = storedScoresByUnit[unit.id].orEmpty()
            if (scores.isEmpty()) return@mapIndexedNotNull null
            ScoredGroundTruthUnit(
                unitId = unit.id,
                rowIndex = idx,
                text = unit.text,
                groundTruthLabels = gt.labels,
                scoresByLabel = scores.associate { it.label to it.probability },
            )
        }

        // Only the 4 labeled units are evaluated (unit 4 is excluded)
        assertEquals(4, evaluatedInputs.size)

        // At threshold 0.50:
        // unit 0 (GT+, 0.91) -> TP
        // unit 1 (GT+, 0.42) -> FN
        // unit 2 (GT-, 0.68) -> FP
        // unit 3 (GT-, 0.12) -> TN
        val at05 = EvaluationMetricsCalculator.evaluateScoredUnits(
            candidateLabels = listOf("political"),
            units = evaluatedInputs,
            threshold = 0.50f,
        )
        val m05 = at05.summary.perLabel.single()
        assertEquals(1, m05.tp)
        assertEquals(1, m05.fp)
        assertEquals(1, m05.tn)
        assertEquals(1, m05.fn)
        assertEquals(0.5, m05.precision, 1e-6)
        assertEquals(0.5, m05.recall, 1e-6)
        assertEquals(0.5, m05.f1, 1e-6)

        // FP drill-down -> unit 2 ("Viral cat video")
        val fps = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = at05.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_POSITIVE,
            label = "political",
        )
        assertEquals(1, fps.size)
        assertEquals(units[2].id, fps.single().unitId)

        // FN drill-down -> unit 1 ("City council housing vote")
        val fns = EvaluationMetricsCalculator.filterDrillDown(
            unitOutcomes = at05.unitOutcomes,
            outcome = ConfusionOutcome.FALSE_NEGATIVE,
            label = "political",
        )
        assertEquals(1, fns.size)
        assertEquals(units[1].id, fns.single().unitId)

        // Lower threshold to 0.40 -> unit 1 flips from FN to TP (TP=2, FP=1, TN=1, FN=0)
        val at04 = EvaluationMetricsCalculator.evaluateScoredUnits(
            candidateLabels = listOf("political"),
            units = evaluatedInputs,
            threshold = 0.40f,
        )
        val m04 = at04.summary.perLabel.single()
        assertEquals(2, m04.tp)
        assertEquals(1, m04.fp)
        assertEquals(1, m04.tn)
        assertEquals(0, m04.fn)
        assertEquals(2.0 / 3.0, m04.precision, 1e-6)
        assertEquals(1.0, m04.recall, 1e-6)
        assertEquals(0.8, m04.f1, 1e-6)
    }

    @Test
    fun rejectsInvalidSessionLabelCsvWithActionableError() {
        val missingUnitId = """
            text,ground_truth_labels
            "Hello",political
        """.trimIndent()
        val result = SessionLabelCsvImporter.parse(missingUnitId)
        assertTrue(result is SessionLabelCsvParseResult.Failure)
        assertTrue((result as SessionLabelCsvParseResult.Failure).message.contains("unit_id"))

        val badNumeric = """
            unit_id,ground_truth_labels
            1,42
        """.trimIndent()
        val badResult = SessionLabelCsvImporter.parse(badNumeric)
        assertTrue(badResult is SessionLabelCsvParseResult.Failure)
        assertNotNull((badResult as SessionLabelCsvParseResult.Failure).formattedMessage())
        assertFalse(badResult.details.isEmpty())
    }

    private class FakeClock(private var currentMillis: Long) : Clock {
        override fun nowMillis(): Long = currentMillis
    }
}
