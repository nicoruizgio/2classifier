package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LlamaCppEngineDecisionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val prompt = LocalLlmPromptInput(promptPrefix = "User: ", unitSuffix = "Text", trailingCue = " Question")

    @Test
    fun `the decision type in the model file gives the model kind`() {
        assertEquals(LocalLlmModelKind.DECISION, load(FakeBridge(decisionType = "lfm3-d1")).kind)
        assertEquals(LocalLlmModelKind.GENERATIVE, load(FakeBridge(decisionType = null)).kind)
    }

    @Test
    fun `an unsupported decision model fails to load with its type in the message`() {
        val bridge = FakeBridge(decisionType = "lfm3-d1-omni")

        val error = assertThrows(IllegalStateException::class.java) { load(bridge) }

        assertTrue(error.message, "lfm3-d1-omni" in error.message.orEmpty())
        assertEquals("Handles left open", bridge.loads.get(), bridge.frees.get())
    }

    @Test
    fun `decide returns one probability per option for the whole prompt`() = runTest {
        val bridge = FakeBridge { floatArrayOf(0.2f, 0.7f, 0.1f) }

        val result = load(bridge).decide(prompt, listOf("A", "B", "C"))

        assertEquals(LocalLlmDecisionResult.Success(listOf(0.2f, 0.7f, 0.1f)), result)
        assertEquals("User: Text Question" to listOf("A", "B", "C"), bridge.asked)
    }

    @Test
    fun `decide returns the native error`() = runTest {
        val result = load(FakeBridge { null }).decide(prompt, listOf("A", "B"))

        assertEquals("native error", (result as LocalLlmDecisionResult.Failure).errorMessage)
    }

    /** The fake bridge counts one token per UTF-8 byte. */
    @Test
    fun `only the unit text is shortened when the prompt is too long`() = runTest {
        val bridge = FakeBridge { floatArrayOf(0.1f, 0.9f) }
        val text = "Long caption 🎂 ".repeat(200)

        val result = classify(load(bridge), text)

        assertEquals("other", result.predictedLabel)
        assertTrue(result.wasTruncated)
        val prompt = bridge.asked!!.first
        val head = "<|startoftext|><|im_start|>user\n"
        val question = "\n\n\nQUESTION:\nIs it food?\n\nOptions:\nA food\nB other" +
            "\n\nReply with the option code only.<|im_end|>\n<|im_start|>assistant\n<think></think>"
        assertTrue(prompt, prompt.startsWith(head) && prompt.endsWith(question))
        val shortened = prompt.removePrefix(head).removeSuffix(question)
        assertTrue(shortened, shortened.endsWith("...") && text.startsWith(shortened.removeSuffix("...")))
        // The whole context is used, except when the next character is an emoji of 4 bytes.
        assertTrue("${prompt.encodeToByteArray().size} tokens", prompt.encodeToByteArray().size in 509..512)
    }

    @Test
    fun `a prompt that exactly fills the context is not shortened`() = runTest {
        val bridge = FakeBridge { floatArrayOf(0.1f, 0.9f) }
        val engine = load(bridge)
        classify(engine, "")
        val room = 512 - bridge.asked!!.first.length

        assertFalse(classify(engine, "x".repeat(room)).wasTruncated)
        assertTrue("x".repeat(room) in bridge.asked!!.first)
        assertTrue(classify(engine, "x".repeat(room + 1)).wasTruncated)
    }

    @Test
    fun `instructions that leave no room for the text give an error that says why`() = runTest {
        val bridge = FakeBridge { floatArrayOf(0.1f, 0.9f) }
        val engine = load(bridge)
        classify(engine, "", instructions = "x")
        val room = 512 - bridge.asked!!.first.length
        bridge.asked = null

        for (length in listOf(room + 1, room + 1_000)) {
            val result = classify(engine, "Some text", instructions = "x".repeat(length))

            assertEquals(LlmParseStatus.INFERENCE_ERROR, result.parseStatus)
            assertEquals(
                "The instructions and class labels are too long: they need ${511 - room + length} of the " +
                    "512 tokens the model can read, which leaves no room for the text.",
                result.rawOutput,
            )
        }
        assertNull("The model was asked a question that was cut", bridge.asked)
    }

    @Test
    fun `each decision uses the cores allowed at that moment`() = runTest {
        val bridge = FakeBridge { floatArrayOf(0.5f, 0.5f) }
        val engine = load(bridge)

        listOf(8, 3, 8).forEach { cores ->
            bridge.cores = cores
            engine.decide(prompt, listOf("A", "B"))
        }

        assertEquals(listOf(6, 3, 6), bridge.threadsUsed)
    }

    @Test
    fun `a model of the other kind gives a failure`() = runTest {
        val decision = load(FakeBridge(decisionType = "lfm3-d1"))
        val generative = load(FakeBridge(decisionType = null))

        assertTrue(decision.generate(prompt) is LocalLlmGenerationResult.Failure)
        assertTrue(generative.decide(prompt, listOf("A", "B")) is LocalLlmDecisionResult.Failure)
    }

    @Test
    fun `cancelling a decision aborts the native call and the next decision succeeds`() = runTest {
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        lateinit var bridge: FakeBridge
        bridge = FakeBridge {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!bridge.abortRequested.get() && System.nanoTime() < deadline) Thread.sleep(1)
            }
            if (bridge.abortRequested.get()) null else floatArrayOf(0.5f, 0.5f)
        }
        val engine = load(bridge)

        val cancelled = async(Dispatchers.Default) { engine.decide(prompt, listOf("A", "B")) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        cancelled.cancel()
        assertTrue("Cancelling did not abort the native call", bridge.abortRequested.get())
        cancelled.join()
        assertTrue(cancelled.isCancelled)

        assertTrue(engine.decide(prompt, listOf("A", "B")) is LocalLlmDecisionResult.Success)
    }

    @Test
    fun `closing during a decision frees the model only after the decision returns`() = runTest {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val freedDuringDecision = AtomicBoolean()
        lateinit var bridge: FakeBridge
        bridge = FakeBridge {
            entered.countDown()
            assertTrue(finish.await(5, TimeUnit.SECONDS))
            freedDuringDecision.set(bridge.frees.get() > 0)
            floatArrayOf(0.5f, 0.5f)
        }
        val engine = load(bridge)

        val decision = async(Dispatchers.Default) { engine.decide(prompt, listOf("A", "B")) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        engine.close()
        finish.countDown()

        assertTrue(decision.await() is LocalLlmDecisionResult.Success)
        assertFalse(freedDuringDecision.get())
        assertEquals(1, bridge.frees.get())
        assertTrue(engine.decide(prompt, listOf("A", "B")) is LocalLlmDecisionResult.Failure)
    }

    private suspend fun classify(engine: LlamaCppEngine, text: String, instructions: String = "Is it food?") =
        LocalLlmBatchClassifier.classifyUnit(
            instructions = instructions,
            classes = listOf(ClassificationPromptClass("food", "1"), ClassificationPromptClass("other", "2")),
            contentUnitText = text,
            kind = engine.kind,
            model = engine,
        )

    private fun load(bridge: FakeBridge) = LlamaCppEngine.load(
        modelFile = tempFolder.newFile(),
        contextSize = 512,
        inferenceDispatcher = Dispatchers.IO,
        bridge = bridge,
    )

    private class FakeBridge(
        private val decisionType: String? = "lfm3-d1",
        private val onDecide: () -> FloatArray? = { error("Not used") },
    ) : LlamaCppNativeBridge {
        @Volatile
        var cores = 4
        private var threads = 0
        val threadsUsed = mutableListOf<Int>()
        var asked: Pair<String, List<String>>? = null
        val loads = AtomicInteger()
        val frees = AtomicInteger()
        val abortRequested = AtomicBoolean()

        override fun readDecisionType(modelPath: String): String? = decisionType

        override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long =
            42L.also { loads.incrementAndGet() }

        override fun allowedCores(): Int = cores
        override fun setThreadCount(handle: Long, threads: Int) {
            this.threads = threads
        }

        override fun freeModel(handle: Long) {
            frees.incrementAndGet()
        }

        override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
        override fun countPromptTokens(handle: Long, prompt: String): Int = prompt.encodeToByteArray().size
        override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? {
            threadsUsed += threads
            asked = prompt to options
            return onDecide()
        }

        override fun generate(
            handle: Long,
            promptPrefix: String,
            unitSuffix: String,
            gbnfGrammar: String?,
            maxTokens: Int,
            temperature: Float,
        ): String? = error("Not used")

        override fun setAbortRequested(handle: Long, requested: Boolean) = abortRequested.set(requested)
        override fun getLastError(handle: Long): String = "native error"
        override fun getLastReusedPrefixTokens(handle: Long): Int = 0
    }
}
