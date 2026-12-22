package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.domain.ThresholdEvaluator
import com.screen.classifier.export.SessionCsvExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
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
class SessionClassificationTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository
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
        classificationRepository = SessionClassificationRepository(
            dao = database.sessionClassificationDao(),
            clock = fakeClock,
        )
    }

    @After
    fun tearDown() {
        SessionClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun batchClassificationPersistsMetadataRawScoresAndSupportsInstantThresholdRecalculation() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(
                    contentType = ContentType.FEED_POST,
                    text = "Parliament passes new tax reform legislation.",
                    authorHandle = "news_desk",
                    isSponsored = false,
                ),
                ParsedContentUnit(
                    contentType = ContentType.REEL,
                    text = "Central bank inflation report.",
                    authorHandle = "econ_daily",
                    isSponsored = false,
                ),
                ParsedContentUnit(
                    contentType = ContentType.COMMENT,
                    text = "Love this pasta recipe!",
                    authorHandle = "foodie",
                    isSponsored = false,
                ),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )

        val runId = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8.onnx",
            hypothesisTemplate = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
            labels = listOf("political", "economy"),
            totalUnits = 3,
        )

        val fakeClassifier = CountingFakeZeroShotClassifier()
        val runner = SessionClassificationRunner(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            classifier = fakeClassifier,
            clock = fakeClock,
        )

        val progress = mutableListOf<Pair<Int, Int>>()
        fakeClock.advanceBy(2_000L)
        val outcome = runner.run(runId) { processed, total ->
            progress.add(processed to total)
        }

        assertTrue(outcome is SessionClassificationOutcome.Completed)
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3), progress)
        assertEquals(3, fakeClassifier.invocationCount)

        // Verify persisted run metadata.
        val storedRun = classificationRepository.getLatestRun(session.id)
        assertNotNull(storedRun)
        assertEquals(runId, storedRun!!.id)
        assertEquals("mdeberta-v3-int8.onnx", storedRun.modelName)
        assertEquals(SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE, storedRun.hypothesisTemplate)
        assertEquals(listOf("political", "economy"), storedRun.labels)
        assertEquals(SessionClassificationStatus.COMPLETED, storedRun.status)
        assertEquals(3, storedRun.processedUnits)
        assertEquals(3, storedRun.totalUnits)
        assertEquals(1_700_000_000_000L, storedRun.createdAtMillis)
        assertEquals(1_700_000_002_000L, storedRun.completedAtMillis)
        assertNull(storedRun.lastError)

        // Verify persisted raw scores (3 units x 2 labels = 6 scores).
        val units = contentUnitRepository.getContentUnitsForSession(session.id)
        val storedScores = classificationRepository.getLatestScoresForSession(session.id)
        assertEquals(6, storedScores.size)

        val scoresByUnit = storedScores.groupBy { it.contentUnitId }

        // Instant threshold tuning without re-invoking classifier:
        // Unit 0: political=0.92, economy=0.65
        // Unit 1: political=0.35, economy=0.80
        // Unit 2: political=0.05, economy=0.05
        assertEquals(
            listOf("political", "economy"),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[0].id]!!, threshold = 0.50f),
        )
        assertEquals(
            listOf("economy"),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[1].id]!!, threshold = 0.50f),
        )
        assertEquals(
            emptyList<String>(),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[2].id]!!, threshold = 0.50f),
        )

        // Raise threshold to 0.85 -> only unit 0 political survives.
        assertEquals(
            listOf("political"),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[0].id]!!, threshold = 0.85f),
        )
        assertEquals(
            emptyList<String>(),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[1].id]!!, threshold = 0.85f),
        )

        // Lower threshold to 0.30 -> unit 1 also predicts political.
        assertEquals(
            listOf("economy", "political"),
            ThresholdEvaluator.predictedLabels(scoresByUnit[units[1].id]!!, threshold = 0.30f),
        )

        // Classifier was NEVER re-invoked during threshold recalculation.
        assertEquals(3, fakeClassifier.invocationCount)

        // Verify CSV export populates predicted_labels at active threshold and raw scores.
        val exporter = SessionCsvExporter(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
        )
        val csvAt05 = exporter.exportSessionCsv(session.id, threshold = 0.50f)
        val csvAt085 = exporter.exportSessionCsv(session.id, threshold = 0.85f)

        assertTrue(csvAt05.contains("political;economy,economy=0.6500;political=0.9200"))
        assertTrue(csvAt05.contains("economy,economy=0.8000;political=0.3500"))
        assertTrue(csvAt085.contains("political,economy=0.6500;political=0.9200"))
        assertTrue(csvAt085.contains(",economy=0.8000;political=0.3500"))
        assertEquals(3, fakeClassifier.invocationCount)
    }

    @Test
    fun workManagerWorkerRunsSessionClassificationAndPersistsScores() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament election debate.", "user1", false),
                ParsedContentUnit(ContentType.COMMENT, "Cute cat video.", "user2", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )

        val runId = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8.onnx",
            hypothesisTemplate = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
            labels = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS,
            totalUnits = 2,
        )

        val fakeClassifier = CountingFakeZeroShotClassifier()
        SessionClassificationWorker.dependenciesProvider = {
            SessionWorkerDependencies(
                contentUnitRepository = contentUnitRepository,
                classificationRepository = classificationRepository,
                classifyUnit = { text, labels, template ->
                    runCatching { fakeClassifier.classify(text, labels, template) }
                },
                clock = fakeClock,
            )
        }

        val worker = TestListenableWorkerBuilder<SessionClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    SessionClassificationWorker.KEY_SESSION_ID to session.id,
                    SessionClassificationWorker.KEY_RUN_ID to runId,
                ),
            )
            .build()

        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val output = (result as ListenableWorker.Result.Success).outputData
        assertEquals(session.id, output.getLong(SessionClassificationWorker.KEY_SESSION_ID, -1L))
        assertEquals(runId, output.getLong(SessionClassificationWorker.KEY_RUN_ID, -1L))
        assertEquals(2, output.getInt(SessionClassificationWorker.KEY_PROCESSED_UNITS, -1))
        assertEquals(2, output.getInt(SessionClassificationWorker.KEY_TOTAL_UNITS, -1))

        val storedRun = classificationRepository.getLatestRun(session.id)!!
        assertEquals(SessionClassificationStatus.COMPLETED, storedRun.status)
        assertEquals(2, classificationRepository.getLatestScoresForSession(session.id).size)
    }

    @Test
    fun cancellationMarksRunCancelledAndPreservesPartialScores() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Unit 1", "a", false),
                ParsedContentUnit(ContentType.FEED_POST, "Unit 2", "b", false),
                ParsedContentUnit(ContentType.FEED_POST, "Unit 3", "c", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )

        val runId = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8.onnx",
            hypothesisTemplate = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
            labels = listOf("political"),
            totalUnits = 3,
        )

        val firstDone = CompletableDeferred<Unit>()
        val blockSecond = CompletableDeferred<Unit>()
        var calls = 0

        val runner = SessionClassificationRunner(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            classifyUnit = { text, labels, template ->
                calls++
                if (calls == 2) {
                    firstDone.complete(Unit)
                    blockSecond.await()
                }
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

        var caughtCancellation = false
        val job = launch {
            try {
                runner.run(runId)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        firstDone.await()
        job.cancel()
        job.join()

        assertTrue(caughtCancellation)
        val run = classificationRepository.getRun(runId)!!
        assertEquals(SessionClassificationStatus.CANCELLED, run.status)
        assertEquals(1, run.processedUnits)
        assertEquals(3, run.totalUnits)
        assertEquals(1, classificationRepository.getScoresForRun(runId).size)
    }

    @Test
    fun defaultCandidateLabelIsPoliticsAndRemovalUpdatesList() {
        assertEquals("politics", SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT)
        assertEquals(listOf("politics"), SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS)

        assertEquals(
            "politics, climate",
            SessionClassificationDefaults.removeCandidateLabel("politics, economy, climate", "economy"),
        )
        assertEquals(
            "",
            SessionClassificationDefaults.removeCandidateLabel("politics", "politics"),
        )
        assertEquals(
            "politics, economy",
            SessionClassificationDefaults.removeCandidateLabel(" politics ; economy , politics ", "sports"),
        )
    }

    private class CountingFakeZeroShotClassifier : ZeroShotClassifier {
        var invocationCount: Int = 0
            private set

        override suspend fun classify(
            text: String,
            candidateLabels: List<String>,
            hypothesisTemplate: String,
        ): ZeroShotClassificationResult {
            invocationCount++
            val lower = text.lowercase()
            val scores = candidateLabels.map { label ->
                val probability = when (label.lowercase()) {
                    "political" -> when {
                        lower.contains("parliament") || lower.contains("election") -> 0.92f
                        lower.contains("central bank") -> 0.35f
                        else -> 0.05f
                    }
                    "economy" -> when {
                        lower.contains("central bank") || lower.contains("inflation") -> 0.80f
                        lower.contains("tax") -> 0.65f
                        else -> 0.05f
                    }
                    else -> 0.50f
                }
                LabelScore(label = label, probability = probability)
            }
            return ZeroShotClassificationResult(
                text = text,
                hypothesisTemplate = hypothesisTemplate,
                scores = scores,
            )
        }

        override fun close() = Unit
    }

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis: Long = initialMillis

        override fun nowMillis(): Long = currentMillis

        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
