package com.screen.classifier.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.scores
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationDatasetSourceType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.export.EvaluationCsvExporter
import com.screen.classifier.session.SessionRunStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionBackedEvaluationDatasetsTest {

    private val viewModels = TestViewModels()
    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var sessionClassificationRepository: SessionClassificationRepository
    private lateinit var groundTruthRepository: GroundTruthRepository
    private lateinit var evaluationDatasetRepository: EvaluationDatasetRepository
    private lateinit var evaluationCsvExporter: EvaluationCsvExporter
    private lateinit var modelDir: File
    private lateinit var classifierManager: ClassifierManager
    private lateinit var fakeClock: FakeClock
    private lateinit var fakeScheduler: FakeEvaluationWorkScheduler

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(1_700_000_000_000L)
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        sessionClassificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
        groundTruthRepository = GroundTruthRepository(
            groundTruthDao = database.contentUnitGroundTruthDao(),
            contentUnitRepository = contentUnitRepository,
            clock = fakeClock,
        )
        evaluationDatasetRepository = EvaluationDatasetRepository(
            dao = database.evaluationDatasetDao(),
            clock = fakeClock,
        )
        evaluationCsvExporter = EvaluationCsvExporter(evaluationDatasetRepository)
        modelDir = File(context.cacheDir, "eval_session_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        classifierManager = ClassifierManager(LocalModelStore(modelDir))
        fakeScheduler = FakeEvaluationWorkScheduler()
    }

    @After
    fun tearDown() {
        viewModels.cancelAndJoinAll()
        database.close()
        modelDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun createsSessionBackedDatasetWithPreFilledLabelsAndExplicitSelectAll() = runBlocking {
        withTimeout(10_000L) {
            val s1 = sessionRepository.startSession(1_700_000_000_000L)
            val s2 = sessionRepository.startSession(1_700_000_100_000L)

            contentUnitRepository.recordContentUnits(
                sessionId = s1.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "news", false),
                    ParsedContentUnit(ContentType.REEL, "Cat video", "pets", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )
            contentUnitRepository.recordContentUnits(
                sessionId = s2.id,
                units = listOf(
                    ParsedContentUnit(ContentType.COMMENT, "Inflation rate rises", "econ", false),
                ),
                capturedAtMillis = 1_700_000_110_000L,
            )

            // Label one unit in s1 so labeledUnitCount is verified
            val s1Units = contentUnitRepository.getContentUnitsForSession(s1.id)
            groundTruthRepository.setLabels(s1.id, s1Units[0].id, listOf("politics"))

            // Latest classification runs on s1 and s2
            val sessionRunStore =
                SessionRunStore(database.sessionClassificationDao(), contentUnitRepository, fakeClock)
            sessionRunStore.createQueuedRun(
                targetId = s1.id,
                configuration = ClassifierConfiguration.ZeroShot(
                    modelName = "mdeberta",
                    candidateLabels = listOf("politics", "economy"),
                    hypothesisTemplate = "This text is about {}.",
                ),
                totalUnits = 2,
            )
            fakeClock.advanceBy(1_000L)
            sessionRunStore.createQueuedRun(
                targetId = s2.id,
                configuration = ClassifierConfiguration.ZeroShot(
                    modelName = "mdeberta",
                    candidateLabels = listOf("climate"),
                    hypothesisTemplate = "This text is about {}.",
                ),
                totalUnits = 1,
            )

            val vm = viewModels.track(EvaluationDatasetsViewModel(
                repository = evaluationDatasetRepository,
                sessionRepository = sessionRepository,
                sessionClassificationRepository = sessionClassificationRepository,
                workScheduler = fakeScheduler,
                classifierManager = classifierManager,
            ))

            // Wait until both sessions are visible
            vm.uiState.first { it.availableSessions.size == 2 }

            // Open Add Sessions dialog -> defaults to "politics"
            vm.openAddSessionsDialog()
            val opened = vm.uiState.first { it.addSessionsDialog != null }
            assertEquals("politics", opened.addSessionsDialog!!.candidateLabelsText)

            // Select All selects s1 and s2 and pre-fills candidate labels from latest runs
            vm.toggleSelectAllSessions()
            val afterSelectAll = vm.uiState.first {
                val dlg = it.addSessionsDialog
                dlg != null &&
                    dlg.selectedSessionIds == setOf(s1.id, s2.id) &&
                    dlg.candidateLabelsText.contains("climate") &&
                    dlg.candidateLabelsText.contains("politics") &&
                    dlg.candidateLabelsText.contains("economy")
            }
            assertEquals(setOf(s1.id, s2.id), afterSelectAll.addSessionsDialog!!.selectedSessionIds)

            // User edits candidate labels and names the dataset
            vm.updateAddSessionsDatasetName("All Current Sessions")
            vm.updateAddSessionsCandidateLabels("politics, economy")
            vm.confirmCreateSessionDataset()

            val afterCreate = vm.uiState.first {
                it.addSessionsDialog == null && it.datasets.size == 1
            }
            val created = afterCreate.datasets.single()
            assertEquals("All Current Sessions", created.name)
            assertEquals(EvaluationDatasetSourceType.SESSIONS, created.sourceType)
            assertEquals(2, created.sessionCount)
            assertEquals(3, created.unitCount)
            assertEquals(1, created.labeledUnitCount)
            assertEquals(listOf("politics", "economy"), created.candidateLabels)

            // Capturing a future Session s3 does NOT auto-add it to the "Select All" dataset
            val s3 = sessionRepository.startSession(1_700_000_200_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = s3.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Future session post", "future", false),
                ),
                capturedAtMillis = 1_700_000_210_000L,
            )
            vm.uiState.first { it.availableSessions.size == 3 }
            val stillExplicit = evaluationDatasetRepository.getDataset(created.id)!!
            assertEquals(2, stillExplicit.sessionCount)
            assertEquals(3, stillExplicit.unitCount)
            assertEquals(listOf(s1.id, s2.id), evaluationDatasetRepository.getDatasetSessionIds(created.id))
        }
    }

    @Test
    fun editSessionsAndSafeDeletionSemanticsForDatasetAndSessions() = runBlocking {
        withTimeout(10_000L) {
            val s1 = sessionRepository.startSession(1_700_000_000_000L)
            val s2 = sessionRepository.startSession(1_700_000_100_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = s1.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Session 1 unit A", "a", false),
                    ParsedContentUnit(ContentType.FEED_POST, "Session 1 unit B", "b", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )
            contentUnitRepository.recordContentUnits(
                sessionId = s2.id,
                units = listOf(
                    ParsedContentUnit(ContentType.REEL, "Session 2 unit C", "c", false),
                ),
                capturedAtMillis = 1_700_000_110_000L,
            )
            val s1Units = contentUnitRepository.getContentUnitsForSession(s1.id)
            groundTruthRepository.setLabels(s1.id, s1Units[0].id, listOf("politics"))

            // Create dataset initially with only s1
            val datasetId = evaluationDatasetRepository.createSessionDataset(
                name = "Editable Benchmark",
                sessionIds = listOf(s1.id),
                candidateLabels = listOf("politics"),
            )

            // Persist dataset-scoped score for s1Units[0]
            evaluationDatasetRepository.recordSessionUnitScores(
                datasetId = datasetId,
                contentUnitId = s1Units[0].id,
                scores = listOf(LabelScore("politics", 0.88f)),
                completedUnitsCount = 1,
            )

            val detailVm = viewModels.track(EvaluationDatasetDetailViewModel(
                datasetId = datasetId,
                repository = evaluationDatasetRepository,
                sessionRepository = sessionRepository,
                groundTruthRepository = groundTruthRepository,
                workScheduler = fakeScheduler,
                classifierManager = classifierManager,
                csvExporter = evaluationCsvExporter,
            ))

            val initial = detailVm.uiState.first {
                it.dataset != null && it.linkedSessionIds == setOf(s1.id) && it.availableSessions.size == 2
            }
            assertEquals(2, initial.dataset!!.unitCount)
            assertEquals(1, initial.dataset.labeledUnitCount)

            // Edit Sessions: add s2
            detailVm.openEditSessionsDialog()
            detailVm.toggleEditSessionSelection(s2.id)
            detailVm.confirmEditSessions()

            val afterAdd = detailVm.uiState.first {
                it.editSessionsDialog == null &&
                    it.linkedSessionIds == setOf(s1.id, s2.id) &&
                    it.dataset?.unitCount == 3
            }
            assertEquals(2, afterAdd.dataset!!.sessionCount)

            // Deleting Session s2 removes its unit from the dataset
            sessionRepository.deleteSession(s2.id)
            val afterDeleteS2 = detailVm.uiState.first {
                it.linkedSessionIds == setOf(s1.id) && it.dataset?.unitCount == 2
            }
            assertEquals(1, afterDeleteS2.dataset!!.sessionCount)

            // Deleting the last referenced Session s1 leaves the dataset visible at 0 units
            sessionRepository.deleteSession(s1.id)
            val afterDeleteS1 = detailVm.uiState.first {
                it.linkedSessionIds.isEmpty() && it.dataset?.unitCount == 0
            }
            assertNotNull(afterDeleteS1.dataset)
            assertEquals(0, afterDeleteS1.dataset!!.sessionCount)
            assertEquals(0, afterDeleteS1.dataset.labeledUnitCount)

            // Now create a new Session s3 with ground truth and a second dataset, then delete the dataset
            val s3 = sessionRepository.startSession(1_700_000_300_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = s3.id,
                units = listOf(ParsedContentUnit(ContentType.COMMENT, "Keep my label", "u", false)),
                capturedAtMillis = 1_700_000_310_000L,
            )
            val s3Unit = contentUnitRepository.getContentUnitsForSession(s3.id).single()
            groundTruthRepository.setLabels(s3.id, s3Unit.id, listOf("politics"))

            val dsToDeleteId = evaluationDatasetRepository.createSessionDataset(
                name = "Temporary Eval",
                sessionIds = listOf(s3.id),
                candidateLabels = listOf("politics"),
            )
            evaluationDatasetRepository.recordSessionUnitScores(
                datasetId = dsToDeleteId,
                contentUnitId = s3Unit.id,
                scores = listOf(LabelScore("politics", 0.95f)),
                completedUnitsCount = 1,
            )

            val listVm = viewModels.track(EvaluationDatasetsViewModel(
                repository = evaluationDatasetRepository,
                sessionRepository = sessionRepository,
                sessionClassificationRepository = sessionClassificationRepository,
                workScheduler = fakeScheduler,
                classifierManager = classifierManager,
            ))
            // uiState starts empty, so wait for the dataset to appear before waiting for it to go
            listVm.uiState.first { state -> state.datasets.any { it.id == dsToDeleteId } }
            listVm.deleteDataset(dsToDeleteId)
            listVm.uiState.first { state -> state.datasets.none { it.id == dsToDeleteId } }

            // Dataset and its scores are deleted; Session s3 and its shared ground truth are preserved
            assertNull(evaluationDatasetRepository.getDataset(dsToDeleteId))
            assertTrue(evaluationDatasetRepository.getSessionDatasetScores(dsToDeleteId).isEmpty())
            assertTrue(sessionRepository.getAllSessions().any { it.id == s3.id })
            assertEquals(listOf("politics"), groundTruthRepository.getForSession(s3.id)[s3Unit.id]?.labels)
            assertFalse(fakeScheduler.cancelledIds.isEmpty())
        }
    }

    private class FakeEvaluationWorkScheduler : EvaluationWorkScheduler {
        val enqueuedIds = mutableListOf<Long>()
        val cancelledIds = mutableListOf<Long>()

        override suspend fun enqueueClassification(datasetId: Long, hypothesisTemplate: String?) {
            enqueuedIds.add(datasetId)
        }

        override suspend fun cancelClassification(datasetId: Long) {
            cancelledIds.add(datasetId)
        }
    }

    private class FakeClock(private var currentMillis: Long) : Clock {
        override fun nowMillis(): Long = currentMillis
        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
