package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LlamaCppEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `LlamaCppEngine truncates oversized unit text via native token counter and reports reused prefix tokens`() =
        runTest {
            val bridge = FakeLlamaCppBridge(reusedPrefixTokens = 24, onGenerate = { "1" })

            val result = load(bridge, contextSize = 128).generate(
                input = LocalLlmPromptInput(
                    promptPrefix = "System instructions:\n", // 21 chars
                    unitSuffix = "X".repeat(300),
                    trailingCue = "\nCode:",                // 6 chars
                ),
                gbnfGrammar = "root ::= \"1\" | \"2\"",
                options = LocalLlmGenerationOptions(
                    maxTokens = 8,
                    temperature = 0.0f,
                    contextSize = 128,
                ),
            )

            assertTrue(result is LocalLlmGenerationResult.Success)
            val success = result as LocalLlmGenerationResult.Success
            assertEquals("1", success.rawOutput)
            assertTrue(success.truncated)
            assertEquals(24, success.reusedPrefixTokens)
            val generated = bridge.generated!!
            assertEquals("System instructions:\n", generated.promptPrefix)
            assertTrue(generated.unitSuffix.endsWith("\nCode:"))
            assertTrue(generated.promptPrefix.length + generated.unitSuffix.length <= 128 - 8)
            assertEquals("root ::= \"1\" | \"2\"", generated.gbnfGrammar)
            assertEquals(0.0f, generated.temperature)
        }

    @Test
    fun `LlamaCppEngine returns Failure on native error and after close, and frees handle once`() = runTest {
        val bridge = FakeLlamaCppBridge(lastError = "GBNF grammar parse error", onGenerate = { null })
        val engine = load(bridge)

        val errResult = engine.generate(LocalLlmPromptInput("Hello"))
        assertTrue(errResult is LocalLlmGenerationResult.Failure)
        assertTrue((errResult as LocalLlmGenerationResult.Failure).errorMessage.contains("GBNF grammar parse error"))

        engine.close()
        engine.close()
        assertEquals(1, bridge.frees.get())

        val postClose = engine.generate(LocalLlmPromptInput("Hello"))
        assertTrue(postClose is LocalLlmGenerationResult.Failure)
        assertTrue((postClose as LocalLlmGenerationResult.Failure).errorMessage.contains("closed", ignoreCase = true))
    }

    @Test
    fun `close during in-flight generate defers freeModel until generate returns`() = runTest {
        val enteredGenerate = CountDownLatch(1)
        val allowGenerateFinish = CountDownLatch(1)
        val freedWhileInGenerate = AtomicBoolean(false)
        lateinit var bridge: FakeLlamaCppBridge
        bridge = FakeLlamaCppBridge(onGenerate = {
            enteredGenerate.countDown()
            assertTrue(allowGenerateFinish.await(5, TimeUnit.SECONDS))
            freedWhileInGenerate.set(bridge.frees.get() > 0)
            "1"
        })
        val engine = load(bridge, dispatcher = Dispatchers.IO)

        val deferred = async(Dispatchers.Default) {
            engine.generate(LocalLlmPromptInput("Classify this"))
        }

        assertTrue(enteredGenerate.await(5, TimeUnit.SECONDS))
        engine.close()
        assertEquals(0, bridge.frees.get())

        allowGenerateFinish.countDown()
        val result = deferred.await()
        assertTrue(result is LocalLlmGenerationResult.Success)
        assertFalse(freedWhileInGenerate.get())
        assertEquals(1, bridge.frees.get())

        // Subsequent close is idempotent and subsequent generate fails cleanly.
        engine.close()
        assertEquals(1, bridge.frees.get())
        assertTrue(engine.generate(LocalLlmPromptInput("After close")) is LocalLlmGenerationResult.Failure)
    }

    @Test
    fun `generate rethrows CancellationException instead of returning Failure`() = runTest {
        val engine = load(FakeLlamaCppBridge(onGenerate = { throw CancellationException("Batch cancelled") }))

        try {
            engine.generate(LocalLlmPromptInput("Hello"))
            fail("Expected CancellationException to propagate")
        } catch (expected: CancellationException) {
            assertEquals("Batch cancelled", expected.message)
        }
    }

    @Test
    fun `cancelling generate aborts the native call and the next generate succeeds`() = runTest {
        val enteredGenerate = CountDownLatch(1)
        val calls = AtomicInteger(0)
        lateinit var bridge: FakeLlamaCppBridge
        bridge = FakeLlamaCppBridge(onGenerate = {
            if (calls.incrementAndGet() == 1) {
                enteredGenerate.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!bridge.abortRequested.get() && System.nanoTime() < deadline) Thread.sleep(1)
            }
            if (bridge.abortRequested.get()) null else "1"
        })
        val engine = load(bridge, dispatcher = Dispatchers.IO)

        val cancelled = async(Dispatchers.Default) { engine.generate(LocalLlmPromptInput("First")) }
        assertTrue(enteredGenerate.await(5, TimeUnit.SECONDS))
        cancelled.cancel()
        assertTrue("Cancelling did not abort the native call", bridge.abortRequested.get())
        cancelled.join()
        assertTrue(cancelled.isCancelled)

        assertTrue(engine.generate(LocalLlmPromptInput("Second")) is LocalLlmGenerationResult.Success)
        assertFalse("Finishing normally requested an abort", bridge.abortRequested.get())
    }

    @Test
    fun `8 allowed cores give 6 threads`() = assertThreadsUsed(allowedCores = listOf(8), expected = listOf(6))

    @Test
    fun `3 allowed cores give 3 threads`() = assertThreadsUsed(allowedCores = listOf(3), expected = listOf(3))

    @Test
    fun `1 allowed core gives 1 thread`() = assertThreadsUsed(allowedCores = listOf(1), expected = listOf(1))

    @Test
    fun `an unknown number of allowed cores gives 1 thread`() =
        assertThreadsUsed(allowedCores = listOf(0), expected = listOf(1))

    @Test
    fun `thread count follows the allowed cores from one unit to the next`() =
        assertThreadsUsed(allowedCores = listOf(8, 3, 8), expected = listOf(6, 3, 6))

    /** Classifies one unit per entry of [allowedCores] and checks the thread count each one ran with. */
    private fun assertThreadsUsed(allowedCores: List<Int>, expected: List<Int>) = runTest {
        val bridge = FakeLlamaCppBridge(onGenerate = { "1" })
        val engine = load(bridge)

        allowedCores.forEach { cores ->
            bridge.cores = cores
            assertTrue(engine.generate(LocalLlmPromptInput("Unit")) is LocalLlmGenerationResult.Success)
        }

        assertEquals(expected, bridge.threadsUsed)
    }

    private fun load(
        bridge: FakeLlamaCppBridge,
        contextSize: Int = 512,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) = LlamaCppEngine.load(tempFolder.newFile(), contextSize, dispatcher, bridge)
}
