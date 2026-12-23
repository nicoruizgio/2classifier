package com.screen.classifier.ui

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.FakeDecisionEngine
import com.screen.classifier.classifier.LocalLlmDecisionResult
import com.screen.classifier.classifier.LocalLlmEngine
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmPromptInput
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.decided
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import java.io.ByteArrayInputStream
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalLlmSetupViewModelTest {

    private val viewModels = TestViewModels()
    private lateinit var database: AppDatabase
    private lateinit var promptRepository: ClassificationPromptRepository
    private lateinit var modelDir: File
    private lateinit var modelStore: LocalLlmModelStore
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        promptRepository = ClassificationPromptRepository(database.classificationPromptDao())
        modelDir = File(context.cacheDir, "local_llm_setup_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        modelStore = LocalLlmModelStore(modelDir)
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModels.cancelAndJoinAll()
        if (::viewModelStore.isInitialized) {
            viewModelStore.clear()
        }
        if (::database.isInitialized) {
            database.close()
        }
        if (::modelDir.isInitialized) {
            modelDir.deleteRecursively()
        }
        Dispatchers.resetMain()
    }

    private fun createViewModel(manager: LocalLlmManager): LocalLlmSetupViewModel =
        viewModels.track(ViewModelProvider(
            viewModelStore,
            LocalLlmSetupViewModel.Factory(
                localLlmManager = manager,
                promptRepository = promptRepository,
            ),
        )[LocalLlmSetupViewModel::class.java])

    @Test
    fun ggufLifecycleUpdatesStatusAcrossNotConfiguredReadyLoadedUnloadedClearedAndError() = runBlocking {
        withTimeout(10_000L) {
            var shouldFailLoad = false
            val manager = LocalLlmManager(
                modelStore = modelStore,
                loader = { ggufFile, contextSize ->
                    if (shouldFailLoad) {
                        throw IllegalStateException("Corrupt GGUF header")
                    }
                    FakeLocalLlmEngine(
                        modelName = ggufFile.name,
                        contextSize = contextSize,
                    )
                },
            )
            val viewModel = createViewModel(manager)

            // Initial state: NotConfigured
            val initial = viewModel.uiState.first()
            assertEquals(LocalLlmStatus.NotConfigured, initial.llmStatus)
            assertFalse(initial.storage.isConfigured)

            // Import a .gguf file into store and refresh -> ReadyToLoad
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "Qwen3-1.7B-Q4_K_M.gguf",
            )
            viewModel.refresh()
            val ready = viewModel.uiState.first { it.llmStatus is LocalLlmStatus.ReadyToLoad }
            val readyStatus = ready.llmStatus as LocalLlmStatus.ReadyToLoad
            assertEquals("Qwen3-1.7B-Q4_K_M.gguf", readyStatus.modelName)
            assertTrue(readyStatus.sizeBytes > 0L)
            assertTrue(ready.storage.isConfigured)

            // Load model -> Loaded
            viewModel.loadModel()
            val loaded = viewModel.uiState.first { it.llmStatus is LocalLlmStatus.Loaded }
            val loadedStatus = loaded.llmStatus as LocalLlmStatus.Loaded
            assertEquals("Qwen3-1.7B-Q4_K_M.gguf", loadedStatus.modelName)
            assertNull(loaded.errorMessage)

            // Unload model -> ReadyToLoad
            viewModel.unloadModel()
            val unloaded = viewModel.uiState.first { it.llmStatus is LocalLlmStatus.ReadyToLoad }
            assertEquals("Qwen3-1.7B-Q4_K_M.gguf", (unloaded.llmStatus as LocalLlmStatus.ReadyToLoad).modelName)

            // Load failure -> Error
            shouldFailLoad = true
            viewModel.loadModel()
            val errorState = viewModel.uiState.first { it.llmStatus is LocalLlmStatus.Error }
            assertTrue((errorState.llmStatus as LocalLlmStatus.Error).message.contains("Corrupt GGUF header"))

            // Clear model files -> NotConfigured
            viewModel.clearModelFiles()
            val cleared = viewModel.uiState.first { it.llmStatus is LocalLlmStatus.NotConfigured }
            assertFalse(cleared.storage.isConfigured)
            assertNull(cleared.storage.ggufModel)
        }
    }

    @Test
    fun promptCrudValidatesCreatesEditsAndDeletesPrompts() = runBlocking {
        withTimeout(10_000L) {
            val manager = LocalLlmManager(modelStore = modelStore)
            val viewModel = createViewModel(manager)

            // Open create editor: starts with 2 blank class rows
            viewModel.openCreatePromptEditor()
            val opened = viewModel.uiState.first { it.editor != null }
            val openedEditor = opened.editor!!
            assertEquals(2, openedEditor.classes.size)
            assertNull(openedEditor.editingPromptId)

            // Attempt saving empty draft -> validation errors shown, editor stays open
            viewModel.savePromptEditor()
            val invalid = viewModel.uiState.first { it.editor?.validationErrors?.isNotEmpty() == true }
            val invalidEditor = invalid.editor!!
            assertTrue(invalidEditor.validationErrors.any { it.contains("name", ignoreCase = true) })
            assertTrue(invalidEditor.validationErrors.any { it.contains("instructions", ignoreCase = true) })
            assertTrue(invalid.prompts.isEmpty())

            // Populate fields with duplicate codes first -> validation catches duplicate code
            viewModel.updateEditorName("Political Speech")
            viewModel.updateEditorInstructions("Classify whether the Instagram post is political.")
            viewModel.updateEditorClassLabel(0, "political")
            viewModel.updateEditorClassCode(0, "1")
            viewModel.updateEditorClassLabel(1, "non-political")
            viewModel.updateEditorClassCode(1, "1")
            viewModel.savePromptEditor()
            val dupCode = viewModel.uiState.first {
                it.editor?.validationErrors?.any { err -> err.contains("Duplicate output code") } == true
            }
            assertTrue(dupCode.prompts.isEmpty())

            // Fix code, add a 3rd class then remove it, select negative class, and save
            viewModel.updateEditorClassCode(1, "2")
            viewModel.addEditorClassRow()
            val threeRows = viewModel.uiState.first { it.editor?.classes?.size == 3 }
            assertEquals(3, threeRows.editor!!.classes.size)
            viewModel.removeEditorClassRow(2)
            viewModel.selectEditorNegativeClass("non-political")
            viewModel.savePromptEditor()

            val afterCreate = viewModel.uiState.first { it.editor == null && it.prompts.size == 1 }
            val created = afterCreate.prompts.single()
            assertEquals("Political Speech", created.name)
            assertEquals("non-political", created.negativeClassLabel)
            assertEquals(listOf("political", "non-political"), created.candidateLabels)

            // Edit existing prompt -> preserves id and updates fields
            viewModel.openEditPromptEditor(created)
            val editing = viewModel.uiState.first { it.editor?.editingPromptId == created.id }
            assertEquals("Political Speech", editing.editor!!.name)
            viewModel.updateEditorName("Political Speech v2")
            viewModel.addEditorClassRow()
            viewModel.updateEditorClassLabel(2, "unclear")
            viewModel.updateEditorClassCode(2, "3")
            viewModel.savePromptEditor()

            val afterEdit = viewModel.uiState.first {
                it.editor == null && it.prompts.singleOrNull()?.name == "Political Speech v2"
            }
            val updated = afterEdit.prompts.single()
            assertEquals(created.id, updated.id)
            assertEquals(listOf("political", "non-political", "unclear"), updated.candidateLabels)

            // Delete prompt -> removed from list
            viewModel.deletePrompt(updated.id)
            val afterDelete = viewModel.uiState.first { it.prompts.isEmpty() }
            assertTrue(afterDelete.prompts.isEmpty())
        }
    }

    @Test
    fun promptPreviewShowsTheDecisionFormatWhenNoModelIsLoaded() = runBlocking {
        withTimeout(10_000L) {
            val viewModel = createViewModel(LocalLlmManager(modelStore = modelStore))
            assertNull(viewModel.uiState.first().editorPromptPreview)

            viewModel.openSentimentEditor()

            viewModel.awaitPreview(SENTIMENT_DECISION_PREVIEW)

            // The preview follows the edits
            viewModel.updateEditorInstructions("Is {{text}} positive?")
            viewModel.awaitPreview(
                SENTIMENT_DECISION_PREVIEW.replace("Classify the sentiment.", "Is the text above positive?"),
            )
        }
    }

    @Test
    fun promptPreviewFollowsTheLoadedModelWhileTheEditorIsOpen() = runBlocking {
        withTimeout(10_000L) {
            importFakeModel()
            var nextEngine: LocalLlmEngine = FakeLocalLlmEngine(modelName = "Qwen3.gguf")
            val viewModel = createViewModel(LocalLlmManager(modelStore = modelStore, loader = { _, _ -> nextEngine }))
            viewModel.openSentimentEditor()

            viewModel.loadModel()
            viewModel.awaitPreview(SENTIMENT_GENERATIVE_PREVIEW)

            nextEngine = FakeDecisionEngine { _, _ -> decided(0.9f, 0.1f) }
            viewModel.loadModel()
            viewModel.uiState.first {
                (it.llmStatus as? LocalLlmStatus.Loaded)?.kind == LocalLlmModelKind.DECISION &&
                    it.editorPromptPreview == SENTIMENT_DECISION_PREVIEW
            }

            nextEngine = FakeLocalLlmEngine(modelName = "Qwen3.gguf")
            viewModel.loadModel()
            viewModel.awaitPreview(SENTIMENT_GENERATIVE_PREVIEW)

            viewModel.unloadModel()
            viewModel.awaitPreview(SENTIMENT_DECISION_PREVIEW)
        }
    }

    @Test
    fun promptPreviewIsWhatTheModelReadsForTheSampleText() = runBlocking {
        withTimeout(10_000L) {
            importFakeModel()
            val decisionEngine = FakeDecisionEngine { _, _ -> decided(0.9f, 0.1f) }
            val generativeEngine = FakeLocalLlmEngine(
                modelName = "Qwen3.gguf",
                onGenerate = { _, _, _ -> LocalLlmGenerationResult.Success(rawOutput = "P") },
            )
            var nextEngine: LocalLlmEngine = decisionEngine
            val viewModel = createViewModel(LocalLlmManager(modelStore = modelStore, loader = { _, _ -> nextEngine }))
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Sentiment",
                    instructions = "Classify the sentiment.",
                    classes = listOf(
                        ClassificationPromptClass(label = "very_positive", code = "P"),
                        ClassificationPromptClass(label = "negative", code = "N"),
                    ),
                ),
            )
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }
            viewModel.openEditPromptEditor(prompt)
            viewModel.updateTestText("Text to classify.")

            viewModel.loadModel()
            viewModel.awaitPreview(SENTIMENT_DECISION_PREVIEW)
            viewModel.runAdHocTest()
            viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
            assertEquals(listOf(SENTIMENT_DECISION_PREVIEW), decisionEngine.prompts)

            nextEngine = generativeEngine
            viewModel.loadModel()
            viewModel.awaitPreview(SENTIMENT_GENERATIVE_PREVIEW)
            viewModel.runAdHocTest()
            viewModel.uiState.first { !it.isRunningTest && generativeEngine.calls.isNotEmpty() }
            assertEquals(
                listOf(SENTIMENT_GENERATIVE_PREVIEW),
                generativeEngine.calls.map { (input, _, _) -> input.fullPrompt },
            )
        }
    }

    @Test
    fun promptPreviewSaysWhyAPromptCannotBeRead() = runBlocking {
        withTimeout(10_000L) {
            val viewModel = createViewModel(LocalLlmManager(modelStore = modelStore))
            viewModel.openCreatePromptEditor()

            repeat(25) { viewModel.addEditorClassRow() }

            viewModel.awaitPreview("A decision model can choose between at most 26 classes, not 27.")
        }
    }

    private fun importFakeModel() {
        modelStore.importStream(
            input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
            targetFileName = "model.gguf",
        )
    }

    private fun LocalLlmSetupViewModel.openSentimentEditor() {
        openCreatePromptEditor()
        updateEditorInstructions("Classify the sentiment.")
        updateEditorClassLabel(0, "very_positive")
        updateEditorClassCode(0, "P")
        updateEditorClassLabel(1, "negative")
        updateEditorClassCode(1, "N")
    }

    /** Fails with both texts when the preview does not become [expected]. */
    private suspend fun LocalLlmSetupViewModel.awaitPreview(expected: String) {
        withTimeoutOrNull(2_000L) { uiState.first { it.editorPromptPreview == expected } }
            ?: assertEquals(expected, uiState.first().editorPromptPreview)
    }

    @Test
    fun adHocTestParsesValidOutputAndPassesRenderedPromptAndGbnfGrammar() = runBlocking {
        withTimeout(10_000L) {
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "Qwen3-1.7B-Q4_K_M.gguf",
            )
            lateinit var fakeEngine: FakeLocalLlmEngine
            val manager = LocalLlmManager(
                modelStore = modelStore,
                loader = { ggufFile, contextSize ->
                    FakeLocalLlmEngine(
                        modelName = ggufFile.name,
                        contextSize = contextSize,
                        onGenerate = { _, _, _ ->
                            LocalLlmGenerationResult.Success(rawOutput = " 1\n", truncated = false)
                        },
                    ).also { fakeEngine = it }
                },
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Political Binary",
                    instructions = "Decide if this Instagram post is political.",
                    classes = listOf(
                        ClassificationPromptClass(label = "political", code = "1"),
                        ClassificationPromptClass(label = "non-political", code = "2"),
                    ),
                    negativeClassLabel = "non-political",
                ),
            )
            val viewModel = createViewModel(manager)

            // Auto-selects the saved prompt
            val ready = viewModel.uiState.first { it.selectedTestPromptId == prompt.id }
            assertEquals(prompt.id, ready.selectedTestPromptId)

            viewModel.updateTestText("The parliament voted on a new budget bill today.")
            viewModel.runAdHocTest()

            val afterTest = viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
            val parsed = afterTest.lastTestResult as LocalLlmAdHocTestResult.Parsed
            assertEquals("Political Binary", parsed.promptName)
            assertEquals("political", parsed.label)
            assertEquals("1", parsed.code)
            assertEquals(" 1\n", parsed.rawOutput)
            assertFalse(parsed.truncated)
            assertEquals(emptyList<ClassProbability>(), parsed.classProbabilities)

            // Verify engine seam received rendered prompt + trailingCue + GBNF grammar
            assertEquals(1, fakeEngine.calls.size)
            val (input, grammar, _) = fakeEngine.calls.single()
            assertTrue(input.promptPrefix.contains("Decide if this Instagram post is political."))
            assertEquals("The parliament voted on a new budget bill today.", input.unitSuffix)
            assertTrue(input.trailingCue.startsWith("\n>>>"))
            assertTrue(input.trailingCue.contains("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
            assertEquals("root ::= \"1\" | \"2\"", grammar)
        }
    }

    @Test
    fun adHocTestSurfacesInvalidOutputInferenceFailureAndBlankTextValidation() = runBlocking {
        withTimeout(10_000L) {
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "Qwen3-1.7B-Q4_K_M.gguf",
            )
            var nextResult: LocalLlmGenerationResult = LocalLlmGenerationResult.Success(
                rawOutput = "uncertain",
                truncated = true,
            )
            val manager = LocalLlmManager(
                modelStore = modelStore,
                loader = { ggufFile, contextSize ->
                    FakeLocalLlmEngine(
                        modelName = ggufFile.name,
                        contextSize = contextSize,
                        onGenerate = { _, _, _ -> nextResult },
                    )
                },
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Sentiment",
                    instructions = "Classify sentiment.",
                    classes = listOf(
                        ClassificationPromptClass(label = "positive", code = "A"),
                        ClassificationPromptClass(label = "negative", code = "B"),
                    ),
                ),
            )
            val viewModel = createViewModel(manager)
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }

            // Blank text -> error message without invoking engine
            viewModel.updateTestText("   ")
            viewModel.runAdHocTest()
            val blankErr = viewModel.uiState.first { it.errorMessage != null }
            assertTrue(blankErr.errorMessage!!.contains("text", ignoreCase = true))

            // Invalid/unparseable output from LLM -> InvalidOutput result preserving rawOutput
            viewModel.updateTestText("Great coffee today!")
            viewModel.runAdHocTest()
            val invalidState = viewModel.uiState.first {
                !it.isRunningTest && it.lastTestResult is LocalLlmAdHocTestResult.InvalidOutput
            }
            val invalidResult = invalidState.lastTestResult as LocalLlmAdHocTestResult.InvalidOutput
            assertEquals("Sentiment", invalidResult.promptName)
            assertEquals("uncertain", invalidResult.rawOutput)
            assertTrue(invalidResult.truncated)

            // Engine failure -> Error result
            nextResult = LocalLlmGenerationResult.Failure("Native decode error")
            viewModel.runAdHocTest()
            val failureState = viewModel.uiState.first {
                !it.isRunningTest && it.lastTestResult is LocalLlmAdHocTestResult.Error
            }
            val errorResult = failureState.lastTestResult as LocalLlmAdHocTestResult.Error
            assertEquals("Sentiment", errorResult.promptName)
            assertTrue(errorResult.message.contains("Native decode error"))
        }
    }

    @Test
    fun adHocTestShortensLongTextAsARunDoesAndSaysSo() = runBlocking {
        withTimeout(10_000L) {
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "Qwen3-1.7B-Q4_K_M.gguf",
            )
            var rawOutput = "1"
            lateinit var fakeEngine: FakeLocalLlmEngine
            val manager = LocalLlmManager(
                modelStore = modelStore,
                defaultContextSize = 256,
                loader = { ggufFile, contextSize ->
                    FakeLocalLlmEngine(
                        modelName = ggufFile.name,
                        contextSize = contextSize,
                        onGenerate = { _, _, _ ->
                            LocalLlmGenerationResult.Success(rawOutput = rawOutput, truncated = false)
                        },
                    ).also { fakeEngine = it }
                },
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Political Binary",
                    instructions = "Decide if this Instagram post is political.",
                    classes = listOf(
                        ClassificationPromptClass(label = "political", code = "1"),
                        ClassificationPromptClass(label = "non-political", code = "2"),
                    ),
                ),
            )
            val viewModel = createViewModel(manager)
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }
            val longText = "parliament ".repeat(1_000).trim()

            viewModel.updateTestText(longText)
            viewModel.runAdHocTest()

            val parsed = viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
                .lastTestResult as LocalLlmAdHocTestResult.Parsed
            assertEquals("political", parsed.label)
            assertTrue(parsed.truncated)
            val (input, _, options) = fakeEngine.calls.single()
            assertTrue(input.unitSuffix.length < longText.length)
            assertTrue(input.unitSuffix.startsWith("parliament parliament"))
            assertTrue(input.unitSuffix.endsWith("..."))
            assertTrue(input.promptPrefix.contains("Decide if this Instagram post is political."))
            assertEquals(256, options.contextSize)

            // An invalid answer to shortened text says so too
            rawOutput = "maybe"
            viewModel.runAdHocTest()
            val invalid = viewModel.uiState.first {
                !it.isRunningTest && it.lastTestResult is LocalLlmAdHocTestResult.InvalidOutput
            }.lastTestResult as LocalLlmAdHocTestResult.InvalidOutput
            assertEquals("maybe", invalid.rawOutput)
            assertTrue(invalid.truncated)
        }
    }

    @Test
    fun adHocTestAsksADecisionModelAsARunDoes() = runBlocking {
        withTimeout(10_000L) {
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "d1-2B-Q4_0.gguf",
            )
            val manager = LocalLlmManager(
                modelStore = modelStore,
                loader = { _, _ -> FakeDecisionEngine { _, _ -> decided(0.2f, 0.8f) } },
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Political Binary",
                    instructions = "Decide if this Instagram post is political.",
                    classes = listOf(
                        ClassificationPromptClass(label = "political", code = "1"),
                        ClassificationPromptClass(label = "non-political", code = "2"),
                    ),
                ),
            )
            val viewModel = createViewModel(manager)
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }

            viewModel.updateTestText("Great coffee today!")
            viewModel.runAdHocTest()

            val parsed = viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
                .lastTestResult as LocalLlmAdHocTestResult.Parsed
            assertEquals("non-political", parsed.label)
            assertEquals("2", parsed.code)
            assertEquals(
                listOf(ClassProbability("political", "1", 0.2f), ClassProbability("non-political", "2", 0.8f)),
                parsed.classProbabilities,
            )
        }
    }

    @Test
    fun adHocTestShowsThatADecisionModelCannotUseMoreThan26Classes() = runBlocking {
        withTimeout(10_000L) {
            modelStore.importStream(
                input = ByteArrayInputStream("GGUF_FAKE_BYTES".toByteArray()),
                targetFileName = "d1-2B-Q4_0.gguf",
            )
            val manager = LocalLlmManager(
                modelStore = modelStore,
                loader = { _, _ -> FakeDecisionEngine { _, _ -> error("Not used") } },
            )
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Many classes",
                    instructions = "Choose one.",
                    classes = List(27) { ClassificationPromptClass(label = "class $it", code = "$it") },
                ),
            )
            val viewModel = createViewModel(manager)
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }

            viewModel.updateTestText("Great coffee today!")
            viewModel.runAdHocTest()

            val error = viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
                .lastTestResult as LocalLlmAdHocTestResult.Error
            assertEquals("A decision model can choose between at most 26 classes, not 27.", error.message)
        }
    }

    @Test
    fun adHocTestShowsWhyTheModelCouldNotLoad() = runBlocking {
        withTimeout(10_000L) {
            val prompt = promptRepository.createPrompt(
                ClassificationPromptDraft(
                    name = "Sentiment",
                    instructions = "Classify sentiment.",
                    classes = listOf(
                        ClassificationPromptClass(label = "positive", code = "A"),
                        ClassificationPromptClass(label = "negative", code = "B"),
                    ),
                ),
            )
            val viewModel = createViewModel(LocalLlmManager(modelStore = modelStore))
            viewModel.uiState.first { it.selectedTestPromptId == prompt.id }

            viewModel.updateTestText("Great coffee today!")
            viewModel.runAdHocTest()

            val error = viewModel.uiState.first { !it.isRunningTest && it.lastTestResult != null }
                .lastTestResult as LocalLlmAdHocTestResult.Error
            assertEquals("Sentiment", error.promptName)
            assertEquals("Import a .gguf local LLM model file first.", error.message)
        }
    }

    private class FakeLocalLlmEngine(
        override val modelName: String,
        override val contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
        private val onGenerate: (LocalLlmPromptInput, String?, LocalLlmGenerationOptions) -> LocalLlmGenerationResult =
            { _, _, _ -> LocalLlmGenerationResult.Success(rawOutput = "1") },
    ) : LocalLlmEngine {
        override val kind = LocalLlmModelKind.GENERATIVE

        val calls = mutableListOf<Triple<LocalLlmPromptInput, String?, LocalLlmGenerationOptions>>()

        override suspend fun generate(
            input: LocalLlmPromptInput,
            gbnfGrammar: String?,
            options: LocalLlmGenerationOptions,
        ): LocalLlmGenerationResult {
            calls += Triple(input, gbnfGrammar, options)
            return onGenerate(input, gbnfGrammar, options)
        }

        override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
            error("Not used")

        override fun close() = Unit
    }

    private companion object {
        const val SENTIMENT_DECISION_PREVIEW =
            "<|startoftext|><|im_start|>user\nText to classify.\n\n\n" +
                "QUESTION:\nClassify the sentiment.\n\n" +
                "Options:\nA very positive\nB negative\n\n" +
                "Reply with the option code only.<|im_end|>\n<|im_start|>assistant\n<think></think>"

        const val SENTIMENT_GENERATIVE_PREVIEW =
            "<|im_start|>system\nClassify the sentiment.\n\n" +
                "Output codes:\n- very_positive -> P\n- negative -> N\n" +
                "Respond with only the matching output code.<|im_end|>\n" +
                "<|im_start|>user\nText to classify:\n<<<\nText to classify.\n>>><|im_end|>\n" +
                "<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }
}
