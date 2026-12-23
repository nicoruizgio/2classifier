package com.screen.classifier.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.LlmParseStatus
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
import org.junit.Assert.assertNull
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

    private val viewModels = TestViewModels()
    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var groundTruthRepository: GroundTruthRepository
    private lateinit var evaluationDatasetRepository: EvaluationDatasetRepository
    private lateinit var evaluationCsvExporter: EvaluationCsvExporter
    private lateinit var promptRepository: ClassificationPromptRepository
    private lateinit var modelDir: File
    private lateinit var llmModelDir: File
    private lateinit var classifierManager: ClassifierManager
    private lateinit var localLlmManager: LocalLlmManager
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
        promptRepository = ClassificationPromptRepository(
            dao = database.classificationPromptDao(),
            clock = fakeClock,
        )
        modelDir = File(context.cacheDir, "eval_detail_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        llmModelDir = File(context.cacheDir, "eval_detail_llm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        classifierManager = ClassifierManager(LocalModelStore(modelDir))
        localLlmManager = LocalLlmManager(LocalLlmModelStore(llmModelDir))
        fakeScheduler = FakeEvaluationWorkScheduler()
    }

    @After
    fun tearDown() {
        viewModels.cancelAndJoinAll()
        database.close()
        modelDir.deleteRecursively()
        llmModelDir.deleteRecursively()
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

    @Test
    fun launchesOnnxVsLocalLlmRunsAndSwitchesOrDeletesEvaluationRuns() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = evaluationDatasetRepository.importDataset(
                name = "Political Benchmark",
                sourceFileName = "bench.csv",
                parsed = ParsedEvaluationDataset(
                    units = listOf(
                        ParsedEvaluationUnit(0, "Parliament passes tax bill", listOf("politics")),
                        ParsedEvaluationUnit(1, "Sunny beach vacation", emptyList()),
                    ),
                    candidateLabels = listOf("politics"),
                ),
            )
            val units = evaluationDatasetRepository.getUnits(datasetId)

            val createdPrompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Politics Binary",
                    instructions = "Classify whether the post is political.",
                    classes = listOf(
                        ClassificationPromptClass("politics", "1"),
                        ClassificationPromptClass("non-political", "2"),
                    ),
                    negativeClassLabel = "non-political",
                ),
            )
            val promptId = createdPrompt.id

            // Configure both ONNX and GGUF models on disk
            File(modelDir, "model.onnx").writeBytes(byteArrayOf(1, 2, 3))
            File(modelDir, "spm.model").writeBytes(byteArrayOf(4, 5, 6))
            classifierManager.refreshStorage()

            val vm = createDetailViewModel(datasetId)
            val initial = vm.uiState.first { it.dataset != null && it.availablePrompts.size == 1 }
            assertEquals(ClassifierBackendType.ONNX, initial.selectedBackend)
            assertTrue(initial.isModelConfigured)
            assertFalse(initial.isLocalLlmConfigured)

            // Launch ONNX run
            vm.runClassification()
            fakeScheduler.enqueuedIdsFlow.first { it.isNotEmpty() }
            assertEquals(listOf(datasetId), fakeScheduler.enqueuedIds)
            assertEquals(null, vm.uiState.value.actionError)

            // Switch to Local LLM before GGUF model is configured -> shows error and does not enqueue
            vm.selectBackend(ClassifierBackendType.LOCAL_LLM)
            vm.uiState.first { it.selectedBackend == ClassifierBackendType.LOCAL_LLM }
            vm.runClassification()
            val missingGgufState = vm.uiState.first { it.actionError != null }
            assertTrue(missingGgufState.actionError!!.contains(".gguf", ignoreCase = true))
            assertTrue(fakeScheduler.enqueuedLlmCalls.isEmpty())

            // Configure GGUF model -> launch Local LLM run with selected prompt
            File(llmModelDir, "qwen3-1.7b-q4.gguf").writeBytes(byteArrayOf(7, 8, 9))
            localLlmManager.refreshStorage()
            vm.uiState.first { it.isLocalLlmConfigured }
            vm.selectPrompt(promptId)
            vm.runClassification()
            fakeScheduler.enqueuedLlmCallsFlow.first { it.isNotEmpty() }
            assertEquals(1, fakeScheduler.enqueuedLlmCalls.size)
            assertEquals(datasetId, fakeScheduler.enqueuedLlmCalls[0].datasetId)
            assertEquals(promptId, fakeScheduler.enqueuedLlmCalls[0].promptId)
            assertEquals("qwen3-1.7b-q4.gguf", fakeScheduler.enqueuedLlmCalls[0].modelName)

            // Record an ONNX Evaluation Run followed by a Local LLM Evaluation Run
            val onnxRunId = evaluationDatasetRepository.createOnnxRun(
                datasetId = datasetId,
                modelName = "mdeberta-v3",
                candidateLabels = listOf("politics"),
                hypothesisTemplate = "This text is about {}.",
                totalUnits = units.size,
                status = EvaluationClassificationStatus.COMPLETED,
                createdAtMillis = 1_700_000_010_000L,
            )
            evaluationDatasetRepository.recordRunUnitScores(
                runId = onnxRunId,
                datasetId = datasetId,
                unitId = units[0].id,
                scores = listOf(LabelScore("politics", 0.90f)),
                processedUnits = 1,
            )
            evaluationDatasetRepository.recordRunUnitScores(
                runId = onnxRunId,
                datasetId = datasetId,
                unitId = units[1].id,
                scores = listOf(LabelScore("politics", 0.10f)),
                processedUnits = 2,
            )
            evaluationDatasetRepository.markRunCompleted(onnxRunId, datasetId, units.size)

            val prompt = promptRepository.getPrompt(promptId)!!
            val llmRunId = evaluationDatasetRepository.createLlmRun(
                datasetId = datasetId,
                modelName = "qwen3-1.7b-q4.gguf",
                prompt = prompt,
                totalUnits = units.size,
                status = EvaluationClassificationStatus.COMPLETED,
                createdAtMillis = 1_700_000_020_000L,
            )
            evaluationDatasetRepository.recordRunLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                unitId = units[0].id,
                predictedCode = "1",
                predictedLabel = "politics",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 1,
            )
            evaluationDatasetRepository.recordRunLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                unitId = units[1].id,
                predictedCode = "2",
                predictedLabel = "non-political",
                rawOutput = "2",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 2,
            )
            evaluationDatasetRepository.markRunCompleted(llmRunId, datasetId, units.size)

            // Defaults to latest run (LLM)
            val withRuns = vm.uiState.first { it.runs.size == 2 && it.selectedRun?.id == llmRunId }
            assertTrue(withRuns.selectedRun!!.isLlm)
            assertTrue(withRuns.summary!!.isDiscrete)

            // Switch to ONNX run -> metrics switch to continuous probability mode
            vm.selectRun(onnxRunId)
            val onOnnx = vm.uiState.first { it.selectedRun?.id == onnxRunId && it.summary?.isDiscrete == false }
            assertTrue(onOnnx.selectedRun!!.isOnnx)
            assertFalse(onOnnx.summary!!.isDiscrete)

            // Delete ONNX run -> falls back to remaining LLM run
            vm.deleteRun(onnxRunId)
            val afterDelete = vm.uiState.first { it.runs.size == 1 && it.selectedRun?.id == llmRunId }
            assertEquals(llmRunId, afterDelete.selectedRun!!.id)
        }
    }

    @Test
    fun llmRunDiscreteMetricsBypassThresholdAlignNegativeBaselineAndFilterInvalidRawOutputs() = runBlocking {
        withTimeout(10_000L) {
            val session = sessionRepository.startSession(1_700_000_000_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = session.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Senate passes healthcare reform", "news", false),
                    ParsedContentUnit(ContentType.REEL, "Homemade pasta recipe", "chef", false),
                    ParsedContentUnit(ContentType.COMMENT, "Central bank raises rates", "econ", false),
                    ParsedContentUnit(ContentType.FEED_POST, "Mystery broken post", "anon", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )
            val units = contentUnitRepository.getContentUnitsForSession(session.id)

            val datasetId = evaluationDatasetRepository.createSessionDataset(
                name = "Multi-Class LLM Eval",
                sessionIds = listOf(session.id),
                candidateLabels = listOf("politics"),
            )

            // Label units: u0=politics, u1=explicit negative (None / Negative), u2=economy, u3=politics
            groundTruthRepository.setLabels(session.id, units[0].id, listOf("politics"))
            groundTruthRepository.setLabels(session.id, units[1].id, emptyList())
            groundTruthRepository.setLabels(session.id, units[2].id, listOf("economy"))
            groundTruthRepository.setLabels(session.id, units[3].id, listOf("politics"))

            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Topic 3-Class",
                    instructions = "Classify topic.",
                    classes = listOf(
                        ClassificationPromptClass("politics", "1"),
                        ClassificationPromptClass("economy", "2"),
                        ClassificationPromptClass("other", "3"),
                    ),
                    negativeClassLabel = "other",
                ),
            )

            val llmRunId = evaluationDatasetRepository.createLlmRun(
                datasetId = datasetId,
                modelName = "qwen3-1.7b-q4.gguf",
                prompt = prompt,
                totalUnits = units.size,
                status = EvaluationClassificationStatus.COMPLETED,
                createdAtMillis = 1_700_000_050_000L,
            )
            // u0: TP politics (code 1)
            evaluationDatasetRepository.recordRunSessionLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                contentUnitId = units[0].id,
                predictedCode = "1",
                predictedLabel = "politics",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 1,
            )
            // u1: explicit negative aligned to "other" -> TP other, TN politics
            evaluationDatasetRepository.recordRunSessionLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                contentUnitId = units[1].id,
                predictedCode = "3",
                predictedLabel = "other",
                rawOutput = "3",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 2,
            )
            // u2: ground truth economy, predicted politics -> FP politics, FN economy
            evaluationDatasetRepository.recordRunSessionLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                contentUnitId = units[2].id,
                predictedCode = "1",
                predictedLabel = "politics",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 3,
                classProbabilities = listOf(ClassProbability("politics", "1", 0.6f)),
            )
            // u3: INVALID_OUTPUT with raw LLM text
            evaluationDatasetRepository.recordRunSessionLlmPrediction(
                runId = llmRunId,
                datasetId = datasetId,
                contentUnitId = units[3].id,
                predictedCode = null,
                predictedLabel = null,
                rawOutput = "I think it might be political?",
                parseStatus = LlmParseStatus.INVALID_OUTPUT,
                processedUnits = 4,
            )
            evaluationDatasetRepository.markRunCompleted(llmRunId, datasetId, units.size)

            val vm = createDetailViewModel(datasetId)
            val state = vm.uiState.first {
                it.selectedRun?.id == llmRunId && it.summary?.evaluatedUnitCount == 3
            }

            assertTrue(state.isSelectedRunDiscrete)
            val summary = state.summary!!
            assertTrue(summary.isDiscrete)
            assertEquals(1, summary.invalidOutputCount)
            assertEquals(1, summary.totalInvalidCount)
            // taggingLabels merges dataset candidate labels + prompt classes + ground truth labels
            assertTrue(state.taggingLabels.containsAll(listOf("politics", "economy", "other")))

            val politicsMetric = summary.perLabel.first { it.label == "politics" }
            val otherMetric = summary.perLabel.first { it.label == "other" }
            // politics: u0=TP, u1=TN, u2=FP (u3 excluded as invalid)
            assertEquals(1, politicsMetric.tp)
            assertEquals(1, politicsMetric.fp)
            assertEquals(1, politicsMetric.tn)
            assertEquals(0, politicsMetric.fn)
            // other (negative baseline): u1=TP (aligned from explicit negative!)
            assertEquals(1, otherMetric.tp)
            assertEquals(0, otherMetric.fp)

            // Changing threshold slider does NOT alter discrete LLM metrics
            vm.updateConfidenceThreshold(0.95f)
            val afterThresholdChange = vm.uiState.first { it.confidenceThreshold == 0.95f }
            assertEquals(politicsMetric, afterThresholdChange.summary!!.perLabel.first { it.label == "politics" })

            // Open FP drill-down for politics -> u2 with predictedCode="1", rawOutput="1", parseStatus=VALID
            vm.openErrorDrillDown(ConfusionOutcome.FALSE_POSITIVE, "politics")
            val fpDrill = vm.uiState.first { it.drillDown?.showInvalidOutputs == false }
            assertEquals(1, fpDrill.drillDownUnits.size)
            assertEquals(units[2].id, fpDrill.drillDownUnits.single().unitId)
            assertEquals("1", fpDrill.drillDownUnits.single().predictedCode)
            assertEquals("1", fpDrill.drillDownUnits.single().rawOutput)
            assertEquals(
                listOf(ClassProbability("politics", "1", 0.6f)),
                fpDrill.drillDownUnits.single().classProbabilities,
            )
            assertEquals(LlmParseStatus.VALID, fpDrill.drillDownUnits.single().parseStatus)
            assertEquals(1, fpDrill.drillDownInvalidCount)

            // Switch to Invalid Outputs bucket -> shows strictly u3 with raw LLM output
            vm.openInvalidOutputsDrillDown()
            val invalidDrill = vm.uiState.first { it.drillDown?.showInvalidOutputs == true }
            assertEquals(1, invalidDrill.drillDownUnits.size)
            assertEquals(units[3].id, invalidDrill.drillDownUnits.single().unitId)
            assertEquals("I think it might be political?", invalidDrill.drillDownUnits.single().rawOutput)
            assertTrue(invalidDrill.drillDownUnits.single().classProbabilities.isEmpty())
            assertEquals(LlmParseStatus.INVALID_OUTPUT, invalidDrill.drillDownUnits.single().parseStatus)

            // Search inside invalid drill-down matches raw LLM output
            vm.updateDrillDownSearchQuery("might be political")
            val searchedInvalid = vm.uiState.first { it.drillDown?.searchQuery == "might be political" }
            assertEquals(1, searchedInvalid.drillDownUnits.size)
        }
    }

    @Test
    fun launchingNewEvaluationRunClearsPinnedSelectedRunIdForBothBackends() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = evaluationDatasetRepository.importDataset(
                name = "Run Pin Reset Benchmark",
                sourceFileName = "pin_reset.csv",
                parsed = ParsedEvaluationDataset(
                    units = listOf(
                        ParsedEvaluationUnit(0, "Parliament votes on budget", listOf("politics")),
                    ),
                    candidateLabels = listOf("politics"),
                ),
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Politics Binary",
                    instructions = "Classify political content.",
                    classes = listOf(
                        ClassificationPromptClass("politics", "1"),
                        ClassificationPromptClass("non-political", "2"),
                    ),
                    negativeClassLabel = "non-political",
                ),
            )

            File(modelDir, "model.onnx").writeBytes(byteArrayOf(1, 2, 3))
            File(modelDir, "spm.model").writeBytes(byteArrayOf(4, 5, 6))
            classifierManager.refreshStorage()
            File(llmModelDir, "qwen3-1.7b-q4.gguf").writeBytes(byteArrayOf(7, 8, 9))
            localLlmManager.refreshStorage()

            val olderRunId = evaluationDatasetRepository.createOnnxRun(
                datasetId = datasetId,
                modelName = "mdeberta-v3",
                candidateLabels = listOf("politics"),
                hypothesisTemplate = "This text is about {}.",
                totalUnits = 1,
                status = EvaluationClassificationStatus.COMPLETED,
                createdAtMillis = 1_700_000_010_000L,
            )
            val newerRunId = evaluationDatasetRepository.createLlmRun(
                datasetId = datasetId,
                modelName = "qwen3-1.7b-q4.gguf",
                prompt = prompt,
                totalUnits = 1,
                status = EvaluationClassificationStatus.COMPLETED,
                createdAtMillis = 1_700_000_020_000L,
            )

            val vm = createDetailViewModel(datasetId)
            vm.uiState.first {
                it.runs.size == 2 &&
                    it.selectedRun?.id == newerRunId &&
                    it.isModelConfigured &&
                    it.isLocalLlmConfigured &&
                    it.availablePrompts.size == 1
            }

            // Pin older run, then launch ONNX run -> selectedRunId resets to null so latest run is active
            vm.selectRun(olderRunId)
            assertEquals(olderRunId, vm.uiState.first { it.selectedRun?.id == olderRunId }.selectedRun?.id)

            vm.selectBackend(ClassifierBackendType.ONNX)
            vm.runClassification()
            fakeScheduler.enqueuedIdsFlow.first { it.size == 1 }
            val afterOnnxLaunch = vm.uiState.first { it.selectedRun?.id == newerRunId }
            assertEquals(newerRunId, afterOnnxLaunch.selectedRun?.id)

            // Pin older run again, then launch Local LLM run -> selectedRunId resets to null again
            vm.selectRun(olderRunId)
            assertEquals(olderRunId, vm.uiState.first { it.selectedRun?.id == olderRunId }.selectedRun?.id)

            vm.selectBackend(ClassifierBackendType.LOCAL_LLM)
            vm.selectPrompt(prompt.id)
            vm.uiState.first { it.selectedBackend == ClassifierBackendType.LOCAL_LLM }
            vm.runClassification()
            fakeScheduler.enqueuedLlmCallsFlow.first { it.size == 1 }
            val afterLlmLaunch = vm.uiState.first { it.selectedRun?.id == newerRunId }
            assertEquals(newerRunId, afterLlmLaunch.selectedRun?.id)
        }
    }

    @Test
    fun noticeSaysResultsAreFromAnEarlierRunWhenTheRerunNeverCreatedOne() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = importSingleUnitDataset()
            val runId = createScoredRun(datasetId, createdAtMillis = 1_700_000_010_000L)
            evaluationDatasetRepository.markRunCompleted(runId, datasetId, 1)
            val vm = createDetailViewModel(datasetId)
            assertNull(vm.uiState.first { it.scoredUnitCount == 1 }.unfinishedEvaluationNotice)

            evaluationDatasetRepository.markQueued(datasetId)
            evaluationDatasetRepository.markFailed(datasetId, 0, "Failed to load model.")
            assertEquals(
                UnfinishedEvaluationNotice(
                    message = "Latest evaluation failed: Failed to load model.",
                    isError = true,
                    earlierResultsNote = "The results shown are from an earlier run.",
                ),
                vm.uiState.first {
                    it.dataset?.classificationStatus == EvaluationClassificationStatus.FAILED
                }.unfinishedEvaluationNotice,
            )

            // Queueing a new evaluation removes the notice, and cancelling it brings one back.
            evaluationDatasetRepository.markQueued(datasetId)
            assertNull(
                vm.uiState.first {
                    it.dataset?.classificationStatus == EvaluationClassificationStatus.QUEUED
                }.unfinishedEvaluationNotice,
            )
            evaluationDatasetRepository.markCancelled(datasetId, 0)
            assertEquals(
                UnfinishedEvaluationNotice(
                    message = "Latest evaluation was cancelled.",
                    isError = false,
                    earlierResultsNote = "The results shown are from an earlier run.",
                ),
                vm.uiState.first {
                    it.dataset?.classificationStatus == EvaluationClassificationStatus.CANCELLED
                }.unfinishedEvaluationNotice,
            )

            val newRunId = createScoredRun(datasetId, createdAtMillis = 1_700_000_020_000L)
            evaluationDatasetRepository.markRunCompleted(newRunId, datasetId, 1)
            assertNull(
                vm.uiState.first {
                    it.dataset?.classificationStatus == EvaluationClassificationStatus.COMPLETED
                }.unfinishedEvaluationNotice,
            )
        }
    }

    @Test
    fun noticeFollowsWhetherTheSelectedRunIsTheUnfinishedOne() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = importSingleUnitDataset()
            val earlierRunId = createScoredRun(datasetId, createdAtMillis = 1_700_000_010_000L)
            evaluationDatasetRepository.markRunCompleted(earlierRunId, datasetId, 1)
            val failedRunId = createScoredRun(datasetId, createdAtMillis = 1_700_000_020_000L)
            evaluationDatasetRepository.markRunFailed(failedRunId, datasetId, 1, "Inference failed.")
            val vm = createDetailViewModel(datasetId)

            // The partial results shown belong to the failed run itself.
            val ownResults = vm.uiState.first { it.selectedRun?.id == failedRunId && it.scoredUnitCount == 1 }
            assertEquals(
                UnfinishedEvaluationNotice("Latest evaluation failed: Inference failed.", isError = true),
                ownResults.unfinishedEvaluationNotice,
            )

            vm.selectRun(earlierRunId)
            val pinned = vm.uiState.first {
                it.selectedRun?.id == earlierRunId && it.unfinishedEvaluationNotice?.earlierResultsNote != null
            }
            assertEquals(
                "The results shown are from an earlier run.",
                pinned.unfinishedEvaluationNotice?.earlierResultsNote,
            )

            // Deleting the failed run leaves the completed one as the latest evaluation.
            vm.deleteRun(failedRunId)
            assertNull(vm.uiState.first { it.runs.size == 1 && it.dataset?.classificationStatus == EvaluationClassificationStatus.COMPLETED }.unfinishedEvaluationNotice)
        }
    }

    @Test
    fun noticeTreatsAnEarlierUnfinishedRunAsEarlierWhenTheRerunNeverStarted() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = importSingleUnitDataset()
            val runId = createScoredRun(datasetId, createdAtMillis = 1_700_000_010_000L)
            evaluationDatasetRepository.markRunCancelled(runId, datasetId, 1)
            evaluationDatasetRepository.markQueued(datasetId)
            evaluationDatasetRepository.markCancelled(datasetId, 0)

            val state = createDetailViewModel(datasetId).uiState.first { it.scoredUnitCount == 1 }
            assertEquals(
                "The results shown are from an earlier run.",
                state.unfinishedEvaluationNotice?.earlierResultsNote,
            )
        }
    }

    @Test
    fun noticeDoesNotMentionResultsWhenNoneAreShown() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = importSingleUnitDataset()
            evaluationDatasetRepository.markQueued(datasetId)
            evaluationDatasetRepository.markFailed(datasetId, 0, " ")
            val vm = createDetailViewModel(datasetId)
            assertEquals(
                UnfinishedEvaluationNotice("Latest evaluation failed.", isError = true),
                vm.uiState.first { it.allLabelableUnits.size == 1 }.unfinishedEvaluationNotice,
            )

            // An earlier run without results has nothing to show either.
            val emptyRunId = evaluationDatasetRepository.beginClassificationRun(datasetId)
            evaluationDatasetRepository.markRunFailed(emptyRunId, datasetId, 0, "Inference failed.")
            evaluationDatasetRepository.markQueued(datasetId)
            evaluationDatasetRepository.markCancelled(datasetId, 0)
            assertEquals(
                UnfinishedEvaluationNotice("Latest evaluation was cancelled.", isError = false),
                vm.uiState.first {
                    it.runs.size == 1 &&
                        it.dataset?.classificationStatus == EvaluationClassificationStatus.CANCELLED
                }.unfinishedEvaluationNotice,
            )
        }
    }

    @Test
    fun showsEarlierResultsWhenTheUnfinishedRunHasNone() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = importSingleUnitDataset()
            val earlierRunId = createScoredRun(datasetId, createdAtMillis = 1_700_000_010_000L)
            evaluationDatasetRepository.markRunCompleted(earlierRunId, datasetId, 1)
            val emptyRunId = evaluationDatasetRepository.createOnnxRun(
                datasetId = datasetId,
                candidateLabels = listOf("politics"),
                hypothesisTemplate = "This text is about {}.",
                totalUnits = 1,
                createdAtMillis = 1_700_000_020_000L,
            )
            val vm = createDetailViewModel(datasetId)

            // A run in progress is followed even before its first result.
            assertEquals(emptyRunId, vm.uiState.first { it.runs.size == 2 }.selectedRun?.id)

            evaluationDatasetRepository.markRunFailed(emptyRunId, datasetId, 0, "Inference failed.")
            val failed = vm.uiState.first {
                it.dataset?.classificationStatus == EvaluationClassificationStatus.FAILED &&
                    it.selectedRun?.id == earlierRunId &&
                    it.scoredUnitCount == 1
            }
            assertEquals(
                "The results shown are from an earlier run.",
                failed.unfinishedEvaluationNotice?.earlierResultsNote,
            )

            // The empty run can still be selected, for example to delete it.
            vm.selectRun(emptyRunId)
            vm.uiState.first { it.selectedRun?.id == emptyRunId }
            Unit
        }
    }

    @Test
    fun drillDownShowsClassProbabilitiesAndMetricsUseTheMostProbableClass() = runBlocking {
        withTimeout(10_000L) {
            val datasetId = evaluationDatasetRepository.importDataset(
                name = "Topics",
                sourceFileName = "topics.csv",
                parsed = ParsedEvaluationDataset(
                    units = listOf(ParsedEvaluationUnit(0, "Match postponed after vote", listOf("sports"))),
                    candidateLabels = listOf("politics", "sports"),
                ),
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Topics",
                    instructions = "Choose the topic.",
                    classes = listOf(
                        ClassificationPromptClass("politics", "1"),
                        ClassificationPromptClass("sports", "2"),
                        ClassificationPromptClass("other", "3"),
                    ),
                ),
            )
            val runId = evaluationDatasetRepository.createLlmRun(datasetId, "d1-2B-Q4_0.gguf", prompt, totalUnits = 1)
            // The most probable class is below the 0.95 threshold set below
            val probabilities = listOf(
                ClassProbability("politics", "1", 0.4f),
                ClassProbability("sports", "2", 0.35f),
                ClassProbability("other", "3", 0.25f),
            )
            evaluationDatasetRepository.recordRunLlmPrediction(
                runId = runId,
                datasetId = datasetId,
                unitId = evaluationDatasetRepository.getUnits(datasetId).single().id,
                predictedCode = "1",
                predictedLabel = "politics",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
                processedUnits = 1,
                classProbabilities = probabilities,
            )
            evaluationDatasetRepository.markRunCompleted(runId, datasetId, 1)

            val vm = createDetailViewModel(datasetId)
            vm.updateConfidenceThreshold(0.95f)
            vm.openErrorDrillDown(ConfusionOutcome.FALSE_POSITIVE, "politics")
            val state = vm.uiState.first {
                it.confidenceThreshold == 0.95f && it.drillDown != null && it.summary?.evaluatedUnitCount == 1
            }

            assertEquals(1, state.summary!!.perLabel.first { it.label == "politics" }.fp)
            assertEquals(1, state.summary.perLabel.first { it.label == "sports" }.fn)
            assertEquals(probabilities, state.drillDownUnits.single().classProbabilities)
        }
    }

    private suspend fun importSingleUnitDataset(): Long = evaluationDatasetRepository.importDataset(
        name = "Notice Benchmark",
        sourceFileName = "notice.csv",
        parsed = ParsedEvaluationDataset(
            units = listOf(ParsedEvaluationUnit(0, "Parliament votes on budget", listOf("politics"))),
            candidateLabels = listOf("politics"),
        ),
    )

    private suspend fun createScoredRun(datasetId: Long, createdAtMillis: Long): Long {
        val runId = evaluationDatasetRepository.createOnnxRun(
            datasetId = datasetId,
            candidateLabels = listOf("politics"),
            hypothesisTemplate = "This text is about {}.",
            totalUnits = 1,
            createdAtMillis = createdAtMillis,
        )
        evaluationDatasetRepository.recordRunUnitScores(
            runId = runId,
            datasetId = datasetId,
            unitId = evaluationDatasetRepository.getUnits(datasetId).single().id,
            scores = listOf(LabelScore("politics", 0.9f)),
            processedUnits = 1,
        )
        return runId
    }

    private fun createDetailViewModel(datasetId: Long): EvaluationDatasetDetailViewModel =
        viewModels.track(EvaluationDatasetDetailViewModel(
            datasetId = datasetId,
            repository = evaluationDatasetRepository,
            sessionRepository = sessionRepository,
            groundTruthRepository = groundTruthRepository,
            workScheduler = fakeScheduler,
            classifierManager = classifierManager,
            csvExporter = evaluationCsvExporter,
            localLlmManager = localLlmManager,
            promptRepository = promptRepository,
        ))

    private data class EnqueuedLlmCall(
        val datasetId: Long,
        val promptId: Long,
        val modelName: String?,
    )

    private class FakeEvaluationWorkScheduler : EvaluationWorkScheduler {
        val enqueuedIdsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<Long>>(emptyList())
        val enqueuedLlmCallsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<EnqueuedLlmCall>>(emptyList())
        val enqueuedIds: List<Long> get() = enqueuedIdsFlow.value
        val enqueuedLlmCalls: List<EnqueuedLlmCall> get() = enqueuedLlmCallsFlow.value
        val cancelledIds = mutableListOf<Long>()

        override suspend fun enqueueClassification(datasetId: Long, hypothesisTemplate: String?) {
            enqueuedIdsFlow.value = enqueuedIdsFlow.value + datasetId
        }

        override suspend fun enqueueLlmClassification(
            datasetId: Long,
            promptId: Long,
            modelName: String?,
        ) {
            enqueuedLlmCallsFlow.value = enqueuedLlmCallsFlow.value + EnqueuedLlmCall(datasetId, promptId, modelName)
        }

        override suspend fun cancelClassification(datasetId: Long) {
            cancelledIds.add(datasetId)
        }
    }

    private class FakeClock(private var currentMillis: Long) : Clock {
        override fun nowMillis(): Long = currentMillis
    }
}
