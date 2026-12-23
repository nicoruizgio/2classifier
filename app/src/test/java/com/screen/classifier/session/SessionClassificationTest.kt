package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.screen.classifier.classification.ClassificationOutcome
import com.screen.classifier.classification.ClassificationRuns
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.RecordingWorkQueue
import com.screen.classifier.classification.WorkManagerClassificationQueue
import com.screen.classifier.classification.fakeEngines
import com.screen.classifier.classification.scores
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
import com.screen.classifier.session.SessionRunStore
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
        classificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
    }

    @After
    fun tearDown() {
        SessionClassificationWorker.resetRunsProvider()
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

        val fakeClassifier = CountingFakeZeroShotClassifier()
        val runs = runs(fakeClassifier)
        val runId = runs.request(session.id, configuration(listOf("political", "economy")))
        fakeClock.advanceBy(2_000L)

        assertEquals(ClassificationOutcome.Completed, runs.execute(runId))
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
    fun workerExecutesItsRunAndReportsFailure() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(ParsedContentUnit(ContentType.FEED_POST, "Parliament election debate.", "user1", false)),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val runs = runs(CountingFakeZeroShotClassifier())
        SessionClassificationWorker.runsProvider = { runs }

        val runId = runs.request(session.id, configuration(listOf("political")))
        assertTrue(worker(runId).doWork() is ListenableWorker.Result.Success)
        assertEquals(SessionClassificationStatus.COMPLETED, classificationRepository.getRun(runId)!!.status)

        val failingRunId = runs.request(session.id, configuration(emptyList()))
        val failure = worker(failingRunId).doWork() as ListenableWorker.Result.Failure
        assertEquals(
            classificationRepository.getRun(failingRunId)!!.lastError,
            failure.outputData.getString(SessionClassificationWorker.KEY_ERROR_MESSAGE),
        )
    }

    @Test
    fun workManagerKeepsOneJobPerSessionAndCancelsIt() {
        // An executor that never runs its tasks, so an enqueued worker never starts.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor { }.build(),
        )
        val queue = WorkManagerClassificationQueue(
            context = context,
            workName = SessionClassificationWorker.WORK_NAME,
            workerClass = SessionClassificationWorker::class.java,
        )
        fun workState() = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(queue.uniqueWorkName(7L))
            .get()
            .single()
            .state

        queue.enqueue(targetId = 7L, runId = 1L)
        queue.enqueue(targetId = 7L, runId = 2L)
        assertFalse(workState().isFinished)

        queue.cancel(7L)
        assertEquals(WorkInfo.State.CANCELLED, workState())
    }

    private fun runs(classifier: ZeroShotClassifier) = ClassificationRuns(
        store = SessionRunStore(database.sessionClassificationDao(), contentUnitRepository, fakeClock),
        engines = fakeEngines(
            classifyZeroShot = { text, labels, template ->
                runCatching { classifier.classify(text, labels, template) }
            },
        ),
        queue = RecordingWorkQueue(),
    )

    private fun configuration(labels: List<String>) = ClassifierConfiguration.ZeroShot(
        modelName = "mdeberta-v3-int8.onnx",
        candidateLabels = labels,
        hypothesisTemplate = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
    )

    private fun worker(runId: Long) = TestListenableWorkerBuilder<SessionClassificationWorker>(context)
        .setInputData(workDataOf(WorkManagerClassificationQueue.KEY_RUN_ID to runId))
        .build()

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
