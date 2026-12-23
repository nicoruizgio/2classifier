package com.screen.classifier.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classification.ClassificationRuns
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.RecordingWorkQueue
import com.screen.classifier.classification.fakeEngines
import com.screen.classifier.classification.insertCompletedRun
import com.screen.classifier.classification.prediction
import com.screen.classifier.classification.scores
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.export.SessionCsvExporter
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionDetailViewModelTest {

    private val viewModels = TestViewModels()
    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository
    private lateinit var csvExporter: SessionCsvExporter
    private lateinit var promptRepository: ClassificationPromptRepository
    private lateinit var classificationRuns: ClassificationRuns
    private val workQueue = RecordingWorkQueue()
    private lateinit var modelDir: File
    private lateinit var llmModelDir: File
    private lateinit var classifierManager: ClassifierManager
    private lateinit var localLlmManager: LocalLlmManager

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        classificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
        promptRepository = ClassificationPromptRepository(database.classificationPromptDao())
        classificationRuns = ClassificationRuns(sessionRunStore(), fakeEngines(), workQueue)
        csvExporter = SessionCsvExporter(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
        )
        modelDir = File(context.cacheDir, "session_detail_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        llmModelDir = File(context.cacheDir, "session_detail_llm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        classifierManager = ClassifierManager(LocalModelStore(modelDir))
        localLlmManager = LocalLlmManager(LocalLlmModelStore(llmModelDir))
    }

    @After
    fun tearDown() {
        viewModels.cancelAndJoinAll()
        database.close()
        modelDir.deleteRecursively()
        llmModelDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun sessionRunStore() = SessionRunStore(database.sessionClassificationDao(), contentUnitRepository)

    @Test
    fun runsOnnxClassificationUnderTheModelFileName() = runBlocking {
        withTimeout(10_000L) {
            val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
            File(modelDir, "mdeberta.onnx").writeBytes(byteArrayOf(1))
            File(modelDir, "spm.model").writeBytes(byteArrayOf(1))
            classifierManager.refreshStorage()
            val viewModel = viewModels.track(SessionDetailViewModel(
                sessionId = session.id,
                sessionRepository = sessionRepository,
                contentUnitRepository = contentUnitRepository,
                classificationRepository = classificationRepository,
                classificationRuns = classificationRuns,
                classifierManager = classifierManager,
                csvExporter = csvExporter,
            ))

            viewModel.runClassification()

            val runId = workQueue.enqueuedRunIds.first { it.isNotEmpty() }.single()
            val run = classificationRepository.getRun(runId)!!
            assertEquals("mdeberta.onnx", run.modelName)
            assertEquals(listOf("politics"), run.labels)

            viewModel.cancelClassification()
            assertEquals(session.id, workQueue.cancelledTargetIds.first { it.isNotEmpty() }.single())
        }
    }

    @Test
    fun exposesSessionUnitsThresholdFilteringAndSearchWithoutLabeling() = runBlocking {
        withTimeout(10_000L) {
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

        sessionRunStore().insertCompletedRun(
            targetId = session.id,
            configuration = ClassifierConfiguration.ZeroShot(
                modelName = "mdeberta-v3-int8",
                candidateLabels = listOf("politics"),
                hypothesisTemplate = "This text is about {}.",
            ),
            results = mapOf(
                units[0].id to scores("politics" to 0.90f),
                units[1].id to scores("politics" to 0.15f),
                units[2].id to scores("politics" to 0.60f),
            ),
        )

        val viewModel = viewModels.track(SessionDetailViewModel(
            sessionId = session.id,
            sessionRepository = sessionRepository,
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            classificationRuns = classificationRuns,
            classifierManager = classifierManager,
            csvExporter = csvExporter,
        ))

        val initial = viewModel.uiState.first { it.session != null && it.scoredUnitCount == 3 }
        assertNotNull(initial.session)
        assertEquals(3, initial.allUnits.size)
        assertEquals(2, initial.positiveUnitCount)
        assertEquals(1, initial.negativeUnitCount)

        // Raise threshold to 0.75 -> only unit 0 remains positive
        viewModel.updateConfidenceThreshold(0.75f)
        viewModel.selectResultFilter(ClassificationResultFilter.PredictedPositive)
        val filtered = viewModel.uiState.first {
            it.confidenceThreshold == 0.75f &&
                it.resultFilter == ClassificationResultFilter.PredictedPositive &&
                it.filteredUnits.size == 1
        }
        assertEquals(1, filtered.positiveUnitCount)
        assertEquals(2, filtered.negativeUnitCount)
        assertEquals(units[0].id, filtered.filteredUnits.single().unit.id)

        // Type filter + search
        viewModel.selectResultFilter(ClassificationResultFilter.All)
        viewModel.selectType(ContentType.REEL)
        val reelFiltered = viewModel.uiState.first {
            it.selectedType == ContentType.REEL && it.filteredUnits.size == 1
        }
        assertEquals(units[1].id, reelFiltered.filteredUnits.single().unit.id)
        }
    }

    @Test
    fun supportsLocalLlmBackendPromptSelectionAndDiscretePredictionDisplay() = runBlocking {
        withTimeout(10_000L) {
            val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
            contentUnitRepository.recordContentUnits(
                sessionId = session.id,
                units = listOf(
                    ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "news", false),
                    ParsedContentUnit(ContentType.REEL, "Sourdough bread tutorial", "baker", false),
                    ParsedContentUnit(ContentType.COMMENT, "Weird garbled output", "anon", false),
                ),
                capturedAtMillis = 1_700_000_010_000L,
            )
            val units = contentUnitRepository.getContentUnitsForSession(session.id)

            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Politics Binary",
                    instructions = "Classify political vs non-political.",
                    classes = listOf(
                        ClassificationPromptClass("politics", "1"),
                        ClassificationPromptClass("non-political", "2"),
                    ),
                    negativeClassLabel = "non-political",
                ),
            )

            val viewModel = viewModels.track(SessionDetailViewModel(
                sessionId = session.id,
                sessionRepository = sessionRepository,
                contentUnitRepository = contentUnitRepository,
                classificationRepository = classificationRepository,
                classificationRuns = classificationRuns,
                classifierManager = classifierManager,
                csvExporter = csvExporter,
                localLlmManager = localLlmManager,
                promptRepository = promptRepository,
            ))

            val initial = viewModel.uiState.first { it.session != null && it.availablePrompts.size == 1 }
            assertEquals(ClassifierBackendType.ONNX, initial.selectedBackend)
            assertFalse(initial.isLocalLlmConfigured)

            // Switch to Local LLM without GGUF model -> shows error
            viewModel.selectBackend(ClassifierBackendType.LOCAL_LLM)
            viewModel.uiState.first { it.selectedBackend == ClassifierBackendType.LOCAL_LLM }
            viewModel.runClassification()
            val missingGguf = viewModel.uiState.first { it.classificationError != null }
            assertTrue(missingGguf.classificationError!!.contains(".gguf", ignoreCase = true))
            assertTrue(workQueue.enqueuedRunIds.value.isEmpty())

            // Configure GGUF model -> launch Local LLM run
            File(llmModelDir, "qwen3-1.7b-q4.gguf").writeBytes(byteArrayOf(1, 2, 3))
            localLlmManager.refreshStorage()
            viewModel.uiState.first { it.isLocalLlmConfigured }
            viewModel.selectPrompt(prompt.id)
            viewModel.runClassification()
            val requestedRunId = workQueue.enqueuedRunIds.first { it.isNotEmpty() }.single()
            val requestedRun = classificationRepository.getRun(requestedRunId)!!
            assertEquals(session.id, requestedRun.sessionId)
            assertEquals("qwen3-1.7b-q4.gguf", requestedRun.modelName)
            assertEquals(prompt.id, requestedRun.promptId)

            // Persist a completed Local LLM session run with valid + invalid predictions
            val runId = sessionRunStore().insertCompletedRun(
                targetId = session.id,
                configuration = ClassifierConfiguration.LocalLlm("qwen3-1.7b-q4.gguf", prompt),
                results = mapOf(
                    units[0].id to prediction("1", "politics"),
                    units[1].id to prediction("2", "non-political"),
                    units[2].id to prediction(null, null, rawOutput = "uncertain"),
                ),
            )

            val llmState = viewModel.uiState.first { it.latestRun?.id == runId && it.scoredUnitCount == 3 }
            assertTrue(llmState.isLatestRunLlm)
            assertEquals(1, llmState.positiveCountsByLabel["politics"])
            assertEquals(1, llmState.positiveCountsByLabel["non-political"])
            assertEquals(1, llmState.invalidUnitCount)

            val firstUnit = llmState.filteredUnits.first { it.unit.id == units[0].id }
            assertEquals("1", firstUnit.llmPrediction?.predictedCode)
            assertEquals("politics", firstUnit.llmPrediction?.predictedLabel)
            assertEquals("1", firstUnit.llmPrediction?.rawOutput)
            assertEquals(LlmParseStatus.VALID, firstUnit.llmPrediction?.parseStatus)

            // Filter by PredictedLabel("politics")
            viewModel.selectResultFilter(ClassificationResultFilter.PredictedLabel("politics"))
            val politicsOnly = viewModel.uiState.first {
                it.resultFilter == ClassificationResultFilter.PredictedLabel("politics") && it.filteredUnits.size == 1
            }
            assertEquals(units[0].id, politicsOnly.filteredUnits.single().unit.id)

            // Filter by InvalidOutput -> shows strictly unit 2 with rawOutput="uncertain"
            viewModel.selectResultFilter(ClassificationResultFilter.InvalidOutput)
            val invalidOnly = viewModel.uiState.first {
                it.resultFilter == ClassificationResultFilter.InvalidOutput && it.filteredUnits.size == 1
            }
            assertEquals(units[2].id, invalidOnly.filteredUnits.single().unit.id)
            assertEquals("uncertain", invalidOnly.filteredUnits.single().llmPrediction?.rawOutput)
        }
    }
}
