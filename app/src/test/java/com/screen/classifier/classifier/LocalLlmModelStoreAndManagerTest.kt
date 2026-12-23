package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class LocalLlmModelStoreAndManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `LocalLlmModelStore imports gguf, replaces previous gguf, and clears cleanly`() {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_models"))
        assertFalse(store.snapshot.value.isConfigured)
        assertNull(store.snapshot.value.ggufModel)

        store.importStream(
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            targetFileName = "qwen3-old.gguf",
        )
        assertTrue(store.snapshot.value.isConfigured)
        assertEquals("qwen3-old.gguf", store.snapshot.value.ggufModel?.name)
        assertEquals(3L, store.snapshot.value.ggufModel?.sizeBytes)

        // Importing a second .gguf replaces the previous one so only one active model exists.
        store.importStream(
            input = ByteArrayInputStream(byteArrayOf(4, 5, 6, 7, 8)),
            targetFileName = "Qwen3-1.7B-Q4_K_M.gguf",
        )
        assertTrue(store.snapshot.value.isConfigured)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", store.snapshot.value.ggufModel?.name)
        assertEquals(5L, store.snapshot.value.ggufModel?.sizeBytes)
        val ggufFiles = tempFolder.root.resolve("llm_models").listFiles()?.filter { it.name.endsWith(".gguf") }
        assertEquals(1, ggufFiles?.size)

        store.clearAll()
        assertFalse(store.snapshot.value.isConfigured)
        assertNull(store.snapshot.value.ggufModel)
    }

    @Test
    fun `a model file without a usable name is stored under the recommended Q8_0 file name`() {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_models"))

        store.importStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), targetFileName = "")

        assertEquals("Qwen3-1.7B-Q8_0.gguf", store.snapshot.value.ggufModel?.name)
    }

    @Test
    fun `any other gguf file imports under its own name`() {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_models"))

        listOf("Qwen3-1.7B-Q4_K_M.gguf", "some-other-model.gguf").forEach { name ->
            store.importStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), targetFileName = name)

            assertEquals(name, store.snapshot.value.ggufModel?.name)
        }
    }

    @Test
    fun `LocalLlmManager transitions across lifecycle states and binds the model it loads`() = runTest {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_mgr"))
        var closedCount = 0
        var lastInput: LocalLlmPromptInput? = null
        var lastGrammar: String? = null
        var lastOptions: LocalLlmGenerationOptions? = null

        val fakeEngine = object : LocalLlmEngine {
            override val kind = LocalLlmModelKind.GENERATIVE
            override val modelName: String = "Qwen3-1.7B-Q4_K_M.gguf"
            override val contextSize: Int = 2048

            override suspend fun generate(
                input: LocalLlmPromptInput,
                gbnfGrammar: String?,
                options: LocalLlmGenerationOptions,
            ): LocalLlmGenerationResult {
                lastInput = input
                lastGrammar = gbnfGrammar
                lastOptions = options
                return LocalLlmGenerationResult.Success(
                    rawOutput = "1",
                    truncated = false,
                    reusedPrefixTokens = 12,
                )
            }

            override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
                error("Not used")

            override fun close() {
                closedCount += 1
            }
        }

        val manager = LocalLlmManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { _, _ -> fakeEngine },
        )

        assertEquals(LocalLlmStatus.NotConfigured, manager.status.value)

        // Importing a model and refreshing transitions to ReadyToLoad.
        store.importStream(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), "Qwen3-1.7B-Q4_K_M.gguf")
        manager.refreshStorage()
        val ready = manager.status.value as LocalLlmStatus.ReadyToLoad
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", ready.modelName)
        assertEquals(4L, ready.sizeBytes)

        // Loads when needed and forwards prefix/suffix, grammar, and greedy options.
        val result = manager.ensureModelLoaded().getOrThrow().generate(
            input = LocalLlmPromptInput(
                promptPrefix = "Classify political vs non-political:\n",
                unitSuffix = "Parliament passed the budget bill.",
            ),
            gbnfGrammar = "root ::= \"1\" | \"2\"",
        )
        assertTrue(result is LocalLlmGenerationResult.Success)
        val success = result as LocalLlmGenerationResult.Success
        assertEquals("1", success.rawOutput)
        assertEquals(12, success.reusedPrefixTokens)
        assertEquals("Classify political vs non-political:\n", lastInput?.promptPrefix)
        assertEquals("Parliament passed the budget bill.", lastInput?.unitSuffix)
        assertEquals("root ::= \"1\" | \"2\"", lastGrammar)
        assertEquals(0.0f, lastOptions?.temperature)
        assertEquals(LocalLlmStatus.Loaded("Qwen3-1.7B-Q4_K_M.gguf", 2048, LocalLlmModelKind.GENERATIVE), manager.status.value)

        // Explicit unload closes engine and returns to ReadyToLoad.
        manager.unloadModel()
        assertEquals(1, closedCount)
        assertTrue(manager.status.value is LocalLlmStatus.ReadyToLoad)
    }

    @Test
    fun `LocalLlmManager enters Error when loader fails and unloads when model file is cleared`() = runTest {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_mgr_err"))
        store.importStream(ByteArrayInputStream(byteArrayOf(9, 9)), "bad.gguf")

        var shouldFail = true
        var closedCount = 0
        val manager = LocalLlmManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { file, ctxSize ->
                if (shouldFail) {
                    throw IllegalStateException("Corrupt GGUF header")
                }
                object : LocalLlmEngine {
                    override val kind = LocalLlmModelKind.GENERATIVE
                    override val modelName: String = file.name
                    override val contextSize: Int = ctxSize
                    override suspend fun generate(
                        input: LocalLlmPromptInput,
                        gbnfGrammar: String?,
                        options: LocalLlmGenerationOptions,
                    ): LocalLlmGenerationResult = LocalLlmGenerationResult.Success("2")

                    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
                        error("Not used")

                    override fun close() {
                        closedCount += 1
                    }
                }
            },
        )

        assertEquals("Corrupt GGUF header", manager.ensureModelLoaded().exceptionOrNull()?.message)
        assertTrue(manager.status.value is LocalLlmStatus.Error)
        assertTrue((manager.status.value as LocalLlmStatus.Error).message.contains("Corrupt GGUF header"))

        // Succeed on retry, then clear storage -> refreshStorage should close active engine and reset to NotConfigured.
        shouldFail = false
        assertTrue(manager.loadModel().isSuccess)
        assertTrue(manager.status.value is LocalLlmStatus.Loaded)

        store.clearAll()
        manager.refreshStorage()
        assertEquals(1, closedCount)
        assertEquals(LocalLlmStatus.NotConfigured, manager.status.value)
    }

    @Test
    fun `LocalLlmManager rethrows CancellationException during loadModel and generate`() = runTest {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_mgr_cancel"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), "qwen3.gguf")

        var cancelLoader = true
        val manager = LocalLlmManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { file, ctxSize ->
                if (cancelLoader) {
                    throw CancellationException("Load cancelled")
                }
                object : LocalLlmEngine {
                    override val kind = LocalLlmModelKind.GENERATIVE
                    override val modelName: String = file.name
                    override val contextSize: Int = ctxSize
                    override suspend fun generate(
                        input: LocalLlmPromptInput,
                        gbnfGrammar: String?,
                        options: LocalLlmGenerationOptions,
                    ): LocalLlmGenerationResult = throw CancellationException("Generate cancelled")

                    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
                        error("Not used")

                    override fun close() = Unit
                }
            },
        )

        try {
            manager.loadModel()
            fail("Expected CancellationException from loadModel()")
        } catch (expected: CancellationException) {
            assertEquals("Load cancelled", expected.message)
        }
        assertTrue(manager.status.value is LocalLlmStatus.ReadyToLoad)

        cancelLoader = false
        assertTrue(manager.loadModel().isSuccess)

        try {
            manager.ensureModelLoaded().getOrThrow().generate(LocalLlmPromptInput("Classify this"))
            fail("Expected CancellationException from generate()")
        } catch (expected: CancellationException) {
            assertEquals("Generate cancelled", expected.message)
        }
    }

    @Test
    fun `LocalLlmManager closes a model that finishes loading after the load was cancelled`() = runTest {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_mgr_cancel_running_load"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), "qwen3.gguf")

        var whileLoading: () -> Unit = {}
        var loadedCount = 0
        var closedCount = 0
        val manager = LocalLlmManager(
            modelStore = store,
            loader = { file, ctxSize ->
                whileLoading()
                loadedCount++
                object : LocalLlmEngine {
                    override val kind = LocalLlmModelKind.GENERATIVE
                    override val modelName: String = file.name
                    override val contextSize: Int = ctxSize
                    override suspend fun generate(
                        input: LocalLlmPromptInput,
                        gbnfGrammar: String?,
                        options: LocalLlmGenerationOptions,
                    ): LocalLlmGenerationResult = error("Not used")

                    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
                        error("Not used")

                    override fun close() {
                        closedCount++
                    }
                }
            },
        )

        val load = async(start = CoroutineStart.LAZY) { manager.loadModel() }
        whileLoading = { load.cancel(CancellationException("Load cancelled")) }
        try {
            load.await()
            fail("Expected CancellationException from loadModel()")
        } catch (expected: CancellationException) {
            assertEquals("Load cancelled", expected.message)
        }
        assertEquals(1, loadedCount)
        assertEquals(1, closedCount)
        assertEquals(LocalLlmStatus.ReadyToLoad("qwen3.gguf", 3L), manager.status.value)

        whileLoading = {}
        assertTrue(manager.loadModel().isSuccess)
        assertTrue(manager.status.value is LocalLlmStatus.Loaded)
        assertEquals(1, closedCount)
    }

    @Test
    fun `LocalLlmManager does not use a model whose file was replaced while it loaded`() = runTest {
        val store = LocalLlmModelStore(tempFolder.newFolder("llm_mgr_replaced_while_loading"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1)), "model.gguf")
        var whileLoading: () -> Unit = {
            store.importStream(ByteArrayInputStream(byteArrayOf(1, 2)), "model.gguf")
        }
        val manager = LocalLlmManager(
            modelStore = store,
            loader = { _, _ ->
                whileLoading()
                FakeDecisionEngine { _, _ -> decided(1f) }
            },
        )

        assertEquals("The model file changed while it was loading.", manager.loadModel().exceptionOrNull()?.message)
        assertTrue(manager.status.value is LocalLlmStatus.Error)

        whileLoading = {}
        assertTrue(manager.ensureModelLoaded().isSuccess)
    }
}
