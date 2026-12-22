package com.screen.classifier.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.evaluation.EvaluationClassificationRunner
import com.screen.classifier.evaluation.EvaluationRunOutcome
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.evaluation.ParsedEvaluationDataset
import com.screen.classifier.evaluation.ParsedEvaluationUnit
import com.screen.classifier.export.EvaluationCsvExporter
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvaluationDatasetDetailViewModelTest {

    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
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
        modelDir = File(context.cacheDir, "eval_detail_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        classifierManager = ClassifierManager(LocalModelStore(modelDir))
        fakeScheduler = FakeEvaluationWorkScheduler()
    }

    @After
    fun tearDown() {
        database.close()
        modelDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun sessionBackedLabelingSharesGroundTruthAcrossOverlappingDatasetsAndSupportsFiltersAndToggle() = runBlocking {
        withTimeout(10_000L) {
            val s1 = sessionRepository.startSession(1_700_000_000_000L)
            val s2 = sessionRepository.startSession(1_700_000_100_000L)

            contentUnitRepository.recordContentUnits(
                sessionId = s1.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "dailynews", true),
                    ParsedContentUnit(ContentType.REEL, "Cute dog playing fetch", "petlover", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )
            contentUnitRepository.recordContentUnits(
                sessionId = s2.id,
                units = listOf(
                    ParsedContentUnit(ContentType.COMMENT, "Inflation affects everyone", "econwatch", false),
                ),
                capturedAtMillis = 1_700_000_110_000L,
            )

            val singleSessionDatasetId = evaluationDatasetRepository.createSessionDataset(
                name = "Session 1 Only",
                sessionIds = listOf(s1.id),
                candidateLabels = listOf("politics"),
            )
            val allSessionsDatasetId = evaluationDatasetRepository.createSessionDataset(
                name = "All Sessions",
                sessionIds = listOf(s1.id, s2.id),
                candidateLabels = listOf("politics", "economy"),
            )

            val s1Units = contentUnitRepository.getContentUnitsForSession(s1.id)
            evaluationDatasetRepository.recordSessionUnitScores(
                datasetId = singleSessionDatasetId,
                contentUnitId = s1Units[0].id,
                scores = listOf(LabelScore("politics", 0.92f)),
                completedUnitsCount = 1,
            )

            val vmSingle = createDetailViewModel(singleSessionDatasetId)
            val vmAll = createDetailViewModel(allSessionsDatasetId)

            val initialSingle = vmSingle.uiState.first { it.allLabelableUnits.size == 2 }
            assertEquals(EvaluationDetailTab.LABEL, initialSingle.selectedTab)
            assertFalse(initialSingle.showPredictionsOnLabelTab)
            assertEquals(0, initialSingle.labeledUnitCount)
            assertEquals(2, initialSingle.unlabeledUnitCount)
            assertEquals(1, initialSingle.scoredUnitCount)

            // Verify Session-backed Content Unit metadata is preserved
            val firstUnit = initialSingle.allLabelableUnits.first { it.id == s1Units[0].id }
            assertEquals(ContentType.FEED_POST, firstUnit.contentType)
            assertEquals("dailynews", firstUnit.authorHandle)
            assertTrue(firstUnit.isSponsored)
            assertEquals(s1.id, firstUnit.sessionId)
            assertTrue(firstUnit.isScored)

            val secondUnit = initialSingle.allLabelableUnits.first { it.id == s1Units[1].id }
            assertEquals(ContentType.REEL, secondUnit.contentType)
            assertEquals("petlover", secondUnit.authorHandle)
            assertFalse(secondUnit.isSponsored)

            // Label first unit positive and second unit explicit negative in vmSingle
            vmSingle.setUnitGroundTruthLabels(firstUnit, listOf("politics"))
            vmSingle.setUnitGroundTruthLabels(secondUnit, emptyList())

            val labeledSingle = vmSingle.uiState.first { it.labeledUnitCount == 2 }
            assertEquals(0, labeledSingle.unlabeledUnitCount)
            assertEquals(listOf("politics"), labeledSingle.allLabelableUnits.first { it.id == firstUnit.id }.groundTruthLabels)
            assertTrue(labeledSingle.allLabelableUnits.first { it.id == secondUnit.id }.isExplicitNegative)

            // Shared ground truth immediately reflected in overlapping dataset vmAll
            val reflectedInAll = vmAll.uiState.first { it.allLabelableUnits.size == 3 && it.labeledUnitCount == 2 }
            assertEquals(1, reflectedInAll.unlabeledUnitCount)
            val reflectedFirst = reflectedInAll.allLabelableUnits.first { it.id == firstUnit.id }
            val reflectedSecond = reflectedInAll.allLabelableUnits.first { it.id == secondUnit.id }
            val thirdUnit = reflectedInAll.allLabelableUnits.first { it.sessionId == s2.id }
            assertEquals(listOf("politics"), reflectedFirst.groundTruthLabels)
            assertTrue(reflectedSecond.isExplicitNegative)
            assertFalse(thirdUnit.isLabeled)

            // Toggle multi-label on shared unit in vmAll -> adds "economy"
            vmAll.toggleUnitGroundTruthLabel(reflectedFirst, "economy")
            val afterToggleAll = vmAll.uiState.first { state ->
                state.allLabelableUnits.first { it.id == firstUnit.id }.groundTruthLabels.size == 2
            }
            assertEquals(
                listOf("politics", "economy"),
                afterToggleAll.allLabelableUnits.first { it.id == firstUnit.id }.groundTruthLabels,
            )

            // Clear label in vmSingle -> returns to unlabeled in both datasets
            vmSingle.clearUnitGroundTruth(firstUnit)
            vmSingle.uiState.first { it.labeledUnitCount == 1 }
            val afterClearInAll = vmAll.uiState.first { it.labeledUnitCount == 1 }
            assertFalse(afterClearInAll.allLabelableUnits.first { it.id == firstUnit.id }.isLabeled)

            // Filter chips: Unlabeled vs Labeled vs All
            vmAll.selectLabelFilter(LabelFilter.UNLABELED)
            val unlabeledOnly = vmAll.uiState.first { it.labelFilter == LabelFilter.UNLABELED }
            assertEquals(2, unlabeledOnly.filteredLabelableUnits.size)
            assertTrue(unlabeledOnly.filteredLabelableUnits.none { it.isLabeled })

            vmAll.selectLabelFilter(LabelFilter.LABELED)
            val labeledOnly = vmAll.uiState.first { it.labelFilter == LabelFilter.LABELED }
            assertEquals(1, labeledOnly.filteredLabelableUnits.size)
            assertEquals(secondUnit.id, labeledOnly.filteredLabelableUnits.single().id)

            vmAll.selectLabelFilter(LabelFilter.ALL)
            vmAll.uiState.first { it.filteredLabelableUnits.size == 3 }

            // Search bar matches text and @author handle
            vmAll.updateLabelSearchQuery("@econwatch")
            val authorSearch = vmAll.uiState.first { it.labelSearchQuery == "@econwatch" }
            assertEquals(1, authorSearch.filteredLabelableUnits.size)
            assertEquals(thirdUnit.id, authorSearch.filteredLabelableUnits.single().id)

            vmAll.updateLabelSearchQuery("tax bill")
            val textSearch = vmAll.uiState.first { it.labelSearchQuery == "tax bill" }
            assertEquals(1, textSearch.filteredLabelableUnits.size)
            assertEquals(firstUnit.id, textSearch.filteredLabelableUnits.single().id)

            // Show/hide predictions toggle (defaults to hidden)
            assertFalse(vmSingle.uiState.value.showPredictionsOnLabelTab)
            vmSingle.setShowPredictionsOnLabelTab(true)
            val shown = vmSingle.uiState.first { it.showPredictionsOnLabelTab }
            assertTrue(shown.showPredictionsOnLabelTab)
            vmSingle.toggleShowPredictionsOnLabelTab()
            val hiddenAgain = vmSingle.uiState.first { !it.showPredictionsOnLabelTab }
            assertFalse(hiddenAgain.showPredictionsOnLabelTab)

            // Editable candidate labels persist to dataset
            vmSingle.openEditCandidateLabelsDialog()
            vmSingle.updateEditCandidateLabelsText("politics, climate")
            vmSingle.confirmEditCandidateLabels()
            val updatedLabels = vmSingle.uiState.first {
                it.editCandidateLabelsDialog == null && it.dataset?.candidateLabels == listOf("politics", "climate")
            }
            assertEquals(listOf("politics", "climate"), updatedLabels.dataset!!.candidateLabels)

            // Tab switching between Label and Metrics
            vmSingle.selectTab(EvaluationDetailTab.METRICS)
            assertEquals(EvaluationDetailTab.METRICS, vmSingle.uiState.first { it.selectedTab == EvaluationDetailTab.METRICS }.selectedTab)
            vmSingle.selectTab(EvaluationDetailTab.LABEL)
            assertEquals(EvaluationDetailTab.LABEL, vmSingle.uiState.first { it.selectedTab == EvaluationDetailTab.LABEL }.selectedTab)
        }
    }

    @Test
    fun csvDatasetSupportsThreeGroundTruthStatesFilteringSearchAndMetricsExclusion() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = evaluationDatasetRepository.importDataset(
                name = "Gold CSV",
                sourceFileName = "gold.csv",
                parsed = ParsedEvaluationDataset(
                    units = listOf(
                        ParsedEvaluationUnit(0, "Election debate tonight", listOf("politics")),
                        ParsedEvaluationUnit(1, "Sunny weather at the beach", emptyList()),
                        ParsedEvaluationUnit(2, "New central bank interest rate", listOf("economy")),
                    ),
                    candidateLabels = listOf("politics", "economy"),
                ),
            )

            val units = evaluationDatasetRepository.getUnits(datasetId)
            evaluationDatasetRepository.recordUnitScores(
                datasetId = datasetId,
                unitId = units[0].id,
                scores = listOf(LabelScore("politics", 0.90f), LabelScore("economy", 0.10f)),
                completedUnitsCount = 1,
            )
            evaluationDatasetRepository.recordUnitScores(
                datasetId = datasetId,
                unitId = units[1].id,
                scores = listOf(LabelScore("politics", 0.05f), LabelScore("economy", 0.05f)),
                completedUnitsCount = 2,
            )
            evaluationDatasetRepository.recordUnitScores(
                datasetId = datasetId,
                unitId = units[2].id,
                scores = listOf(LabelScore("politics", 0.20f), LabelScore("economy", 0.85f)),
                completedUnitsCount = 3,
            )

            val vm = createDetailViewModel(datasetId)
            val initial = vm.uiState.first { it.allLabelableUnits.size == 3 && it.scoredUnitCount == 3 }

            // Existing CSV rows: empty ground truth is explicit negative, all 3 are labeled
            assertEquals(3, initial.labeledUnitCount)
            assertEquals(0, initial.unlabeledUnitCount)
            assertFalse(initial.showPredictionsOnLabelTab)
            assertEquals(3, initial.summary?.evaluatedUnitCount)

            val row1 = initial.allLabelableUnits.first { it.rowIndex == 1 }
            assertTrue(row1.isLabeled)
            assertTrue(row1.isExplicitNegative)

            // Clear row 1 -> transitions to unlabeled and is excluded from metrics
            vm.clearUnitGroundTruth(row1)
            val afterClear = vm.uiState.first { it.labeledUnitCount == 2 && it.unlabeledUnitCount == 1 }
            val clearedRow1 = afterClear.allLabelableUnits.first { it.rowIndex == 1 }
            assertFalse(clearedRow1.isLabeled)
            assertFalse(clearedRow1.isExplicitNegative)
            assertEquals(2, afterClear.summary?.evaluatedUnitCount)

            // Filter to Unlabeled shows only row 1
            vm.selectLabelFilter(LabelFilter.UNLABELED)
            val unlabeledState = vm.uiState.first { it.labelFilter == LabelFilter.UNLABELED }
            assertEquals(listOf(row1.id), unlabeledState.filteredLabelableUnits.map { it.id })

            // Toggle label on unlabeled row 1 -> marks it labeled with "politics"
            vm.toggleUnitGroundTruthLabel(clearedRow1, "politics")
            val afterToggle = vm.uiState.first { it.labeledUnitCount == 3 }
            assertEquals(listOf("politics"), afterToggle.allLabelableUnits.first { it.rowIndex == 1 }.groundTruthLabels)
            assertEquals(3, afterToggle.summary?.evaluatedUnitCount)

            // Search text on CSV dataset
            vm.selectLabelFilter(LabelFilter.ALL)
            vm.updateLabelSearchQuery("central bank")
            val searched = vm.uiState.first { it.labelFilter == LabelFilter.ALL && it.labelSearchQuery == "central bank" }
            assertEquals(1, searched.filteredLabelableUnits.size)
            assertEquals(2, searched.filteredLabelableUnits.single().rowIndex)
        }
    }

    @Test
    fun sessionBackedMetricsAndDrillDownUpdateLiveOnLabelingAndThresholdChanges() = runBlocking {
        withTimeout(10_000L) {
            val session = sessionRepository.startSession(1_700_000_000_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = session.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "news", false),
                    ParsedContentUnit(ContentType.REEL, "Beach sunset vlog", "travel", false),
                    ParsedContentUnit(ContentType.COMMENT, "Election poll update", "polls", false),
                    ParsedContentUnit(ContentType.FEED_POST, "Coffee shop review", "foodie", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )

            val datasetId = evaluationDatasetRepository.createSessionDataset(
                name = "Live Metrics Session",
                sessionIds = listOf(session.id),
                candidateLabels = listOf("politics", "economy"),
            )

            val runner = EvaluationClassificationRunner(
                repository = evaluationDatasetRepository,
                classifyUnit = { text, labels, template ->
                    val scoreMap = when {
                        text.contains("Parliament") -> mapOf("politics" to 0.90f, "economy" to 0.40f)
                        text.contains("Beach") -> mapOf("politics" to 0.70f, "economy" to 0.10f)
                        text.contains("Election") -> mapOf("politics" to 0.65f, "economy" to 0.20f)
                        else -> mapOf("politics" to 0.10f, "economy" to 0.10f)
                    }
                    Result.success(
                        ZeroShotClassificationResult(
                            text = text,
                            hypothesisTemplate = template,
                            scores = labels.map { LabelScore(it, scoreMap[it] ?: 0.05f) },
                        ),
                    )
                },
                clock = fakeClock,
            )
            assertTrue(runner.run(datasetId) is EvaluationRunOutcome.Completed)

            val vm = createDetailViewModel(datasetId)

            // All 4 units are scored, 0 are labeled -> no evaluated units yet
            val initial = vm.uiState.first { it.allLabelableUnits.size == 4 && it.scoredUnitCount == 4 }
            assertFalse(initial.hasScores)
            assertEquals(0, initial.summary?.evaluatedUnitCount)

            val u0 = initial.allLabelableUnits[0]
            val u1 = initial.allLabelableUnits[1]
            val u2 = initial.allLabelableUnits[2]

            // Label u0 positive (politics, economy) and u1 explicit negative (empty)
            // Leave u2 and u3 unlabeled -> strictly 2 evaluated units
            vm.setUnitGroundTruthLabels(u0, listOf("politics", "economy"))
            vm.setUnitGroundTruthLabels(u1, emptyList())

            val twoEvaluated = vm.uiState.first { it.summary?.evaluatedUnitCount == 2 }
            assertTrue(twoEvaluated.hasScores)
            val summaryAt05 = twoEvaluated.summary!!
            assertEquals(2, summaryAt05.perLabel.size)

            val politics05 = summaryAt05.perLabel.first { it.label == "politics" }
            val economy05 = summaryAt05.perLabel.first { it.label == "economy" }
            // politics @ 0.50: u0=TP(0.90), u1=FP(0.70)
            assertEquals(1, politics05.tp)
            assertEquals(1, politics05.fp)
            assertEquals(0, politics05.tn)
            assertEquals(0, politics05.fn)
            assertEquals(0.5, politics05.precision, 1e-6)
            assertEquals(1.0, politics05.recall, 1e-6)
            assertEquals(1, politics05.support)
            assertEquals(2, politics05.predictedPositiveCount)

            // economy @ 0.50: u0=FN(0.40), u1=TN(0.10)
            assertEquals(0, economy05.tp)
            assertEquals(0, economy05.fp)
            assertEquals(1, economy05.tn)
            assertEquals(1, economy05.fn)

            // Open FP drill-down for politics -> strictly u1 (u2 is unlabeled so excluded)
            vm.openErrorDrillDown(ConfusionOutcome.FALSE_POSITIVE, "politics")
            val drillDown05 = vm.uiState.first { it.drillDown != null && it.drillDownUnits.size == 1 }
            assertEquals(u1.id, drillDown05.drillDownUnits.single().unitId)
            assertEquals(1, drillDown05.drillDownFpCount)
            assertEquals(0, drillDown05.drillDownFnCount)

            // Move confidence threshold slider to 0.80 -> recomputes instantaneously without inference
            // politics @ 0.80: u0=TP(0.90), u1=TN(0.70) -> 0 FPs!
            vm.updateConfidenceThreshold(0.80f)
            val at08 = vm.uiState.first { it.confidenceThreshold == 0.80f }
            val politics08 = at08.summary!!.perLabel.first { it.label == "politics" }
            assertEquals(1, politics08.tp)
            assertEquals(0, politics08.fp)
            assertEquals(1, politics08.tn)
            assertEquals(0, politics08.fn)
            assertEquals(1.0, politics08.precision, 1e-6)
            assertEquals(1.0, politics08.recall, 1e-6)
            assertEquals(0, at08.drillDownUnits.size)
            assertEquals(0, at08.drillDownFpCount)

            // Label u2 as positive ("politics", score 0.65) -> live update at 0.80 produces 1 FN for politics!
            vm.setUnitGroundTruthLabels(u2, listOf("politics"))
            val threeEvaluated = vm.uiState.first { it.summary?.evaluatedUnitCount == 3 }
            val politicsAfterU2 = threeEvaluated.summary!!.perLabel.first { it.label == "politics" }
            assertEquals(1, politicsAfterU2.tp)
            assertEquals(0, politicsAfterU2.fp)
            assertEquals(1, politicsAfterU2.tn)
            assertEquals(1, politicsAfterU2.fn)
            assertEquals(1, threeEvaluated.drillDownFnCount)
        }
    }

    private fun createDetailViewModel(datasetId: Long): EvaluationDatasetDetailViewModel =
        EvaluationDatasetDetailViewModel(
            datasetId = datasetId,
            repository = evaluationDatasetRepository,
            sessionRepository = sessionRepository,
            groundTruthRepository = groundTruthRepository,
            workScheduler = fakeScheduler,
            classifierManager = classifierManager,
            csvExporter = evaluationCsvExporter,
        )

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
    }
}
