package com.screen.classifier.evaluation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.FakeDecisionEngine
import com.screen.classifier.classifier.LocalLlmDecisionResult
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmPromptInput
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.classifier.decided
import com.screen.classifier.classifier.generativeLlm
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ParsedContentUnit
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
class EvaluationLlmRunnerAndWorkerTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var repository: EvaluationDatasetRepository
    private lateinit var promptRepository: ClassificationPromptRepository
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(initialMillis = 1_700_000_000_000L)
        repository = EvaluationDatasetRepository(database.evaluationDatasetDao(), fakeClock)
        promptRepository = ClassificationPromptRepository(database.classificationPromptDao(), fakeClock)
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
    }

    @After
    fun tearDown() {
        EvaluationClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun csvBackedLlmRunCompletesPersistsDiscretePredictionsAndReusesPromptPrefix() = runTest {
        val csv = """
            text,labels
            "Parliament passes new election law.",political
            "Homemade sourdough bread recipe.",
            "Senate debates climate budget.",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("CSV LLM Eval", "csv_llm.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()

        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            responder = { input, _ ->
                val text = input.unitSuffix
                if (text.contains("Parliament") || text.contains("Senate")) {
                    LocalLlmGenerationResult.Success("1")
                } else {
                    LocalLlmGenerationResult.Success("2")
                }
            },
        )

        val runner = EvaluationClassificationRunner(
            repository = repository,
            localLlmEngine = fakeEngine,
            clock = fakeClock,
        )

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        fakeClock.advanceBy(3_000L)
        val outcome = runner.runLlm(
            datasetId = datasetId,
            prompt = prompt,
            modelName = fakeEngine.modelName,
        ) { completed, total ->
            progressEvents += completed to total
        }

        assertTrue(outcome is EvaluationRunOutcome.Completed)
        val completed = outcome as EvaluationRunOutcome.Completed
        assertEquals(3, completed.completedUnits)
        assertEquals(3, completed.totalUnits)
        assertNotNull(completed.runId)
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3), progressEvents)

        // KV-cache prefix reuse: all 3 units received the exact same promptPrefix and GBNF grammar.
        assertEquals(3, fakeEngine.recordedInputs.size)
        assertEquals(1, fakeEngine.recordedInputs.map { it.promptPrefix }.distinct().size)
        assertEquals(1, fakeEngine.recordedGrammars.distinct().size)
        assertTrue(fakeEngine.recordedGrammars.first()!!.contains("\"1\""))
        assertTrue(fakeEngine.recordedGrammars.first()!!.contains("\"2\""))

        val run = repository.getRun(completed.runId!!)!!
        assertEquals(ClassifierBackendType.LOCAL_LLM, run.backendType)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", run.modelName)
        assertEquals(prompt.id, run.promptId)
        assertEquals(prompt.name, run.promptName)
        assertEquals(EvaluationClassificationStatus.COMPLETED, run.status)
        assertEquals(3, run.processedUnits)
        assertEquals(3, run.totalUnits)

        val units = repository.getUnits(datasetId)
        val predictions = repository.getLlmPredictionsForRun(run.id).associateBy { it.unitId }
        assertEquals(3, predictions.size)
        assertTrue(predictions.values.all { it.classProbabilities.isEmpty() })
        assertEquals("political", predictions[units[0].id]!!.predictedLabel)
        assertEquals("1", predictions[units[0].id]!!.predictedCode)
        assertEquals(LlmParseStatus.VALID, predictions[units[0].id]!!.parseStatus)
        assertEquals("non-political", predictions[units[1].id]!!.predictedLabel)
        assertEquals("2", predictions[units[1].id]!!.predictedCode)
        assertEquals("political", predictions[units[2].id]!!.predictedLabel)
    }

    @Test
    fun sessionBackedLlmRunPersistsSessionPredictionsWithoutTouchingSharedGroundTruth() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Election turnout rises.", "news", false),
                ParsedContentUnit(ContentType.REEL, "Guitar tutorial for beginners.", "music", false),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )
        val datasetId = repository.createSessionDataset(
            name = "Session LLM Eval",
            sessionIds = listOf(session.id),
            candidateLabels = listOf("political"),
        )
        val prompt = createBinaryPoliticalPrompt()

        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            responder = { input, _ ->
                if (input.unitSuffix.contains("Election")) {
                    LocalLlmGenerationResult.Success("1")
                } else {
                    LocalLlmGenerationResult.Success("2")
                }
            },
        )

        val runner = EvaluationClassificationRunner(
            repository = repository,
            localLlmEngine = fakeEngine,
            clock = fakeClock,
        )

        val outcome = runner.runLlm(datasetId, prompt, fakeEngine.modelName)
        assertTrue(outcome is EvaluationRunOutcome.Completed)
        val runId = (outcome as EvaluationRunOutcome.Completed).runId!!

        val contentUnits = repository.getSessionContentUnits(datasetId)
        val predictions = repository.getSessionLlmPredictionsForRun(runId).associateBy { it.unitId }
        assertEquals(2, predictions.size)
        assertTrue(predictions.values.all { it.classProbabilities.isEmpty() })
        assertEquals("political", predictions[contentUnits[0].id]!!.predictedLabel)
        assertEquals("non-political", predictions[contentUnits[1].id]!!.predictedLabel)
    }

    @Test
    fun mixedOnnxAndLocalLlmRunsCoexistOnSameDatasetWithoutOverwritingEachOther() = runTest {
        val csv = """
            text,labels
            "Parliament passes bill.",political
            "Cat sleeping on sofa.",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Mixed Backend Eval", "mixed.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()

        val fakeOnnx = object : ZeroShotClassifier {
            override suspend fun classify(
                text: String,
                candidateLabels: List<String>,
                hypothesisTemplate: String,
            ): ZeroShotClassificationResult = ZeroShotClassificationResult(
                text = text,
                hypothesisTemplate = hypothesisTemplate,
                scores = candidateLabels.map { label ->
                    LabelScore(label, if (text.contains("Parliament")) 0.94f else 0.06f)
                },
            )

            override fun close() = Unit
        }
        val fakeLlm = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            responder = { input, _ ->
                if (input.unitSuffix.contains("Parliament")) {
                    LocalLlmGenerationResult.Success("1")
                } else {
                    LocalLlmGenerationResult.Success("2")
                }
            },
        )

        val runner = EvaluationClassificationRunner(
            repository = repository,
            classifyUnit = { text, labels, template ->
                runCatching { fakeOnnx.classify(text, labels, template) }
            },
            localLlm = fakeLlm,
            clock = fakeClock,
        )

        val onnxOutcome = runner.run(datasetId)
        assertTrue(onnxOutcome is EvaluationRunOutcome.Completed)
        fakeClock.advanceBy(5_000L)
        val llmOutcome = runner.runLlm(datasetId, prompt, fakeLlm.modelName)
        assertTrue(llmOutcome is EvaluationRunOutcome.Completed)

        val runs = repository.getRuns(datasetId)
        assertEquals(2, runs.size)
        val onnxRun = runs.first { it.isOnnx }
        val llmRun = runs.first { it.isLlm }

        assertEquals(2, repository.getScoresForRun(onnxRun.id).size)
        assertEquals(2, repository.getLlmPredictionsForRun(llmRun.id).size)
        assertTrue(repository.getScoresForRun(llmRun.id).isEmpty())
        assertTrue(repository.getLlmPredictionsForRun(onnxRun.id).isEmpty())
    }

    @Test
    fun perUnitInferenceErrorInvalidOutputAndOversizedUnitDoNotAbortBatch() = runTest {
        val hugeText = "Oversized political post " + "x".repeat(8_000)
        val csv = """
            text,labels
            "Unit 1 valid.",political
            "Unit 2 invalid output.",political
            "Unit 3 returns failure.",political
            "Unit 4 throws exception.",political
            "$hugeText",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Resilience Eval", "resilience.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()

        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 256,
            responder = { input, _ ->
                when {
                    input.unitSuffix.contains("Unit 1") -> LocalLlmGenerationResult.Success("1")
                    input.unitSuffix.contains("Unit 2") -> LocalLlmGenerationResult.Success("unknown_token")
                    input.unitSuffix.contains("Unit 3") -> LocalLlmGenerationResult.Failure("decode error -1")
                    input.unitSuffix.contains("Unit 4") -> throw IllegalStateException("native crash")
                    else -> LocalLlmGenerationResult.Success("1")
                }
            },
        )

        val runner = EvaluationClassificationRunner(
            repository = repository,
            localLlmEngine = fakeEngine,
            clock = fakeClock,
        )

        val outcome = runner.runLlm(datasetId, prompt, fakeEngine.modelName)
        assertTrue(outcome is EvaluationRunOutcome.Completed)
        val runId = (outcome as EvaluationRunOutcome.Completed).runId!!

        val units = repository.getUnits(datasetId)
        val preds = repository.getLlmPredictionsForRun(runId).associateBy { it.unitId }
        assertEquals(5, preds.size)

        assertEquals(LlmParseStatus.VALID, preds[units[0].id]!!.parseStatus)
        assertEquals("political", preds[units[0].id]!!.predictedLabel)

        assertEquals(LlmParseStatus.INVALID_OUTPUT, preds[units[1].id]!!.parseStatus)
        assertNull(preds[units[1].id]!!.predictedLabel)
        assertEquals("unknown_token", preds[units[1].id]!!.rawOutput)

        assertEquals(LlmParseStatus.INFERENCE_ERROR, preds[units[2].id]!!.parseStatus)
        assertNull(preds[units[2].id]!!.predictedLabel)
        assertEquals("decode error -1", preds[units[2].id]!!.rawOutput)

        assertEquals(LlmParseStatus.INFERENCE_ERROR, preds[units[3].id]!!.parseStatus)
        assertNull(preds[units[3].id]!!.predictedLabel)
        assertEquals("native crash", preds[units[3].id]!!.rawOutput)

        assertEquals(LlmParseStatus.VALID, preds[units[4].id]!!.parseStatus)
        assertTrue(fakeEngine.recordedInputs[4].unitSuffix.length < hugeText.length)
    }

    @Test
    fun llmRunSupportsMidBatchCancellationAndPreservesPartialPredictions() = runTest {
        val csv = """
            text,labels
            "Post one.",political
            "Post two.",political
            "Post three.",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Cancel LLM Eval", "cancel_llm.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()

        val firstDone = CompletableDeferred<Unit>()
        val gateSecond = CompletableDeferred<Unit>()
        var calls = 0

        val runner = EvaluationClassificationRunner(
            repository = repository,
            classifyUnit = { _, _, _ -> Result.failure(UnsupportedOperationException()) },
            localLlm = generativeLlm { _, _, _ ->
                calls++
                if (calls == 2) {
                    firstDone.complete(Unit)
                    gateSecond.await()
                }
                LocalLlmGenerationResult.Success("1")
            },
            clock = fakeClock,
        )

        var caughtCancel = false
        val job = launch {
            try {
                runner.runLlm(datasetId, prompt, "Qwen3-1.7B-Q4_K_M.gguf")
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }

        firstDone.await()
        job.cancel()
        job.join()

        assertTrue(caughtCancel)
        val latestRun = repository.getLatestRun(datasetId)!!
        assertEquals(ClassifierBackendType.LOCAL_LLM, latestRun.backendType)
        assertEquals(EvaluationClassificationStatus.CANCELLED, latestRun.status)
        assertEquals(1, latestRun.processedUnits)
        assertEquals(1, repository.getLlmPredictionsForRun(latestRun.id).size)
    }

    @Test
    fun workManagerWorkerExecutesLocalLlmEvaluationRun() = runTest {
        val csv = """
            text,labels
            "Parliament passes bill.",political
            "Baking bread at home.",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Worker LLM Eval", "worker_llm.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()

        val fakeEngine = RecordingFakeLocalLlmEngine(
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            responder = { input, _ ->
                if (input.unitSuffix.contains("Parliament")) {
                    LocalLlmGenerationResult.Success("1")
                } else {
                    LocalLlmGenerationResult.Success("2")
                }
            },
        )

        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ -> Result.failure(UnsupportedOperationException()) },
                promptRepository = promptRepository,
                localLlm = fakeEngine,
                llmContextSize = fakeEngine.contextSize,
                prepareLlm = {
                    Result.success(
                        LocalLlmStatus.Loaded(
                            modelName = fakeEngine.modelName,
                            contextSize = fakeEngine.contextSize,
                            kind = fakeEngine.kind,
                        ),
                    )
                },
                clock = fakeClock,
            )
        }

        val worker = TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
                    EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
                    EvaluationClassificationWorker.KEY_PROMPT_ID to prompt.id,
                ),
            )
            .build()

        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val output = (result as ListenableWorker.Result.Success).outputData
        val runId = output.getLong(EvaluationClassificationWorker.KEY_RUN_ID, -1L)
        assertTrue(runId > 0L)
        assertEquals(2, output.getInt(EvaluationClassificationWorker.KEY_COMPLETED_UNITS, -1))
        assertEquals(2, output.getInt(EvaluationClassificationWorker.KEY_TOTAL_UNITS, -1))

        val storedRun = repository.getRun(runId)!!
        assertEquals(ClassifierBackendType.LOCAL_LLM, storedRun.backendType)
        assertEquals(EvaluationClassificationStatus.COMPLETED, storedRun.status)
        assertEquals(2, repository.getLlmPredictionsForRun(runId).size)
    }

    @Test
    fun decisionModelRunStoresPredictionsOfACsvBackedDataset() = runTest {
        val csv = """
            text,labels
            "Parliament passes new election law.",political
            "Homemade sourdough bread recipe.",
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("CSV d1 Eval", "csv_d1.csv", parsed)
        val engine = politicalDecisionEngine()

        val outcome = EvaluationClassificationRunner(repository, engine, fakeClock)
            .runLlm(datasetId, createBinaryPoliticalPrompt(), engine.modelName) as EvaluationRunOutcome.Completed

        val predictions = repository.getLlmPredictionsForRun(outcome.runId!!).associateBy { it.unitId }
        assertEquals(
            listOf("1" to "political", "2" to "non-political"),
            repository.getUnits(datasetId).map { predictions[it.id]!!.predictedCode to predictions[it.id]!!.predictedLabel },
        )
        assertEquals(
            listOf(
                listOf(ClassProbability("political", "1", 0.9f), ClassProbability("non-political", "2", 0.1f)),
                listOf(ClassProbability("political", "1", 0.2f), ClassProbability("non-political", "2", 0.8f)),
            ),
            repository.getUnits(datasetId).map { predictions[it.id]!!.classProbabilities },
        )
    }

    @Test
    fun classProbabilitiesStayReadableWhenALabelContainsControlCharacters() = runTest {
        val parsed = (EvaluationCsvParser.parse("text,labels\nA post,") as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Pasted label", "pasted.csv", parsed)
        val prompt = promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Pasted",
                instructions = "Choose the topic.",
                classes = listOf(
                    ClassificationPromptClass("party\u001Fpolitics", "1"),
                    ClassificationPromptClass("other\u001Etopics", "2"),
                ),
            ),
        )
        val engine = FakeDecisionEngine { _, _ -> decided(0.6f, 0.4f) }

        val outcome = EvaluationClassificationRunner(repository, engine, fakeClock)
            .runLlm(datasetId, prompt, engine.modelName) as EvaluationRunOutcome.Completed

        assertEquals(
            listOf(ClassProbability("party politics", "1", 0.6f), ClassProbability("other topics", "2", 0.4f)),
            repository.getLlmPredictionsForRun(outcome.runId!!).single().classProbabilities,
        )
    }

    @Test
    fun decisionModelRunStoresPredictionsOfASessionBackedDatasetWithThreeClasses() = runTest {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament votes.", "news", false),
                ParsedContentUnit(ContentType.REEL, "Guitar tutorial for beginners.", "music", false),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )
        val datasetId = repository.createSessionDataset("Session d1 Eval", listOf(session.id), listOf("politics"))
        val prompt = promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Topics",
                instructions = "Choose the main topic.",
                classes = listOf(
                    ClassificationPromptClass("sports", "s"),
                    ClassificationPromptClass("politics", "p"),
                    ClassificationPromptClass("music", "m"),
                ),
            ),
        )
        val engine = FakeDecisionEngine { input, _ ->
            if ("Parliament" in input.fullPrompt) decided(0.1f, 0.7f, 0.2f) else decided(0.1f, 0.2f, 0.7f)
        }

        val outcome = EvaluationClassificationRunner(repository, engine, fakeClock)
            .runLlm(datasetId, prompt, engine.modelName) as EvaluationRunOutcome.Completed

        val predictions = repository.getSessionLlmPredictionsForRun(outcome.runId!!).associateBy { it.unitId }
        assertEquals(
            listOf("p" to "politics", "m" to "music"),
            repository.getSessionContentUnits(datasetId)
                .map { predictions[it.id]!!.predictedCode to predictions[it.id]!!.predictedLabel },
        )
        assertEquals(
            listOf(
                listOf("sports" to 0.1f, "politics" to 0.7f, "music" to 0.2f),
                listOf("sports" to 0.1f, "politics" to 0.2f, "music" to 0.7f),
            ),
            repository.getSessionContentUnits(datasetId)
                .map { unit -> predictions[unit.id]!!.classProbabilities.map { it.label to it.probability } },
        )
    }

    @Test
    fun decisionModelRunWithMoreThan26ClassesFailsForBothKindsOfDataset() = runTest {
        val parsed = (EvaluationCsvParser.parse("text,labels\n\"Baking bread.\",") as EvaluationCsvParseResult.Success)
            .dataset
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(ParsedContentUnit(ContentType.FEED_POST, "Parliament votes.", "news", false)),
            capturedAtMillis = 1_700_000_005_000L,
        )
        val prompt = promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Many classes",
                instructions = "Choose one.",
                classes = List(27) { ClassificationPromptClass("class $it", "$it") },
            ),
        )
        val engine = politicalDecisionEngine()
        val message = "A decision model can choose between at most 26 classes, not 27."

        for (datasetId in listOf(
            repository.importDataset("CSV", "csv.csv", parsed),
            repository.createSessionDataset("Session", listOf(session.id), listOf("politics")),
        )) {
            val outcome = EvaluationClassificationRunner(repository, engine, fakeClock)
                .runLlm(datasetId, prompt, engine.modelName)

            assertEquals(EvaluationRunOutcome.Failed(datasetId, 0, 1, message), outcome)
            val dataset = repository.getDataset(datasetId)!!
            assertEquals(EvaluationClassificationStatus.FAILED, dataset.classificationStatus)
            assertEquals(message, dataset.lastError)
        }
        assertEquals(emptyList<String>(), engine.prompts)
    }

    @Test
    fun workerRunsADecisionModel() = runTest {
        val csv = "text,labels\n\"Baking bread at home.\","
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Worker d1 Eval", "worker_d1.csv", parsed)
        val prompt = createBinaryPoliticalPrompt()
        val engine = politicalDecisionEngine()
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { _, _, _ -> Result.failure(UnsupportedOperationException()) },
                promptRepository = promptRepository,
                localLlm = engine,
                prepareLlm = {
                    Result.success(LocalLlmStatus.Loaded(engine.modelName, engine.contextSize, engine.kind))
                },
                clock = fakeClock,
            )
        }

        val result = TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(
                workDataOf(
                    EvaluationClassificationWorker.KEY_DATASET_ID to datasetId,
                    EvaluationClassificationWorker.KEY_BACKEND_TYPE to ClassifierBackendType.LOCAL_LLM.name,
                    EvaluationClassificationWorker.KEY_PROMPT_ID to prompt.id,
                ),
            )
            .build()
            .doWork()

        val runId = (result as ListenableWorker.Result.Success).outputData
            .getLong(EvaluationClassificationWorker.KEY_RUN_ID, -1L)
        assertEquals("2", repository.getLlmPredictionsForRun(runId).single().predictedCode)
    }

    private fun politicalDecisionEngine() = FakeDecisionEngine { input, _ ->
        if ("Parliament" in input.fullPrompt) decided(0.9f, 0.1f) else decided(0.2f, 0.8f)
    }

    private suspend fun createBinaryPoliticalPrompt(): ClassificationPrompt =
        promptRepository.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify whether the Instagram post is political.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )

    private class RecordingFakeLocalLlmEngine(
        override val modelName: String,
        override val contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
        private val responder: (LocalLlmPromptInput, String?) -> LocalLlmGenerationResult,
    ) : LocalLlmEngine {
        override val kind = LocalLlmModelKind.GENERATIVE
        val recordedInputs = mutableListOf<LocalLlmPromptInput>()
        val recordedGrammars = mutableListOf<String?>()

        override suspend fun generate(
            input: LocalLlmPromptInput,
            gbnfGrammar: String?,
            options: LocalLlmGenerationOptions,
        ): LocalLlmGenerationResult {
            recordedInputs += input
            recordedGrammars += gbnfGrammar
            return responder(input, gbnfGrammar)
        }

        override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
            error("Not used")

        override fun close() = Unit
    }

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis = initialMillis
        override fun nowMillis(): Long = currentMillis
        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
