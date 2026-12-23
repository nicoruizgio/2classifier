package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LlamaCppEngineTest {

    @Test
    fun `LlamaCppEngine truncates oversized unit text via native token counter and reports reused prefix tokens`() =
        runTest {
            var capturedPrefix: String? = null
            var capturedSuffix: String? = null
            var capturedGrammar: String? = null
            var capturedTemp: Float? = null

            val fakeBridge = object : LlamaCppNativeBridge {
                override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 42L
                override fun readDecisionType(modelPath: String): String? = null
                override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
                override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
                override fun allowedCores(): Int = 4
                override fun setThreadCount(handle: Long, threads: Int) = Unit
                override fun freeModel(handle: Long) = Unit
                override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
                override fun generate(
                    handle: Long,
                    promptPrefix: String,
                    unitSuffix: String,
                    gbnfGrammar: String?,
                    maxTokens: Int,
                    temperature: Float,
                ): String {
                    capturedPrefix = promptPrefix
                    capturedSuffix = unitSuffix
                    capturedGrammar = gbnfGrammar
                    capturedTemp = temperature
                    return "1"
                }

                override fun setAbortRequested(handle: Long, requested: Boolean) = Unit
                override fun getLastError(handle: Long): String? = null
                override fun getLastReusedPrefixTokens(handle: Long): Int = 24
            }

            val engine = LlamaCppEngine.createForTesting(
                handle = 42L,
                modelName = "Qwen3-1.7B-Q4_K_M.gguf",
                contextSize = 128,
                bridge = fakeBridge,
                inferenceDispatcher = Dispatchers.Unconfined,
            )

            val result = engine.generate(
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
            assertEquals("System instructions:\n", capturedPrefix)
            assertTrue(capturedSuffix!!.endsWith("\nCode:"))
            assertTrue(capturedPrefix!!.length + capturedSuffix.length <= 128 - 8)
            assertEquals("root ::= \"1\" | \"2\"", capturedGrammar)
            assertEquals(0.0f, capturedTemp)
        }

    @Test
    fun `LlamaCppEngine returns Failure on native error and after close, and frees handle once`() = runTest {
        var freeCount = 0
        val fakeBridge = object : LlamaCppNativeBridge {
            override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 77L
            override fun readDecisionType(modelPath: String): String? = null
            override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
            override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
            override fun allowedCores(): Int = 4
            override fun setThreadCount(handle: Long, threads: Int) = Unit
            override fun freeModel(handle: Long) {
                freeCount += 1
            }

            override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
            override fun generate(
                handle: Long,
                promptPrefix: String,
                unitSuffix: String,
                gbnfGrammar: String?,
                maxTokens: Int,
                temperature: Float,
            ): String? = null

            override fun setAbortRequested(handle: Long, requested: Boolean) = Unit
            override fun getLastError(handle: Long): String = "GBNF grammar parse error"
            override fun getLastReusedPrefixTokens(handle: Long): Int = 0
        }

        val engine = LlamaCppEngine.createForTesting(
            handle = 77L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 512,
            bridge = fakeBridge,
            inferenceDispatcher = Dispatchers.Unconfined,
        )

        val errResult = engine.generate(LocalLlmPromptInput("Hello"))
        assertTrue(errResult is LocalLlmGenerationResult.Failure)
        assertTrue((errResult as LocalLlmGenerationResult.Failure).errorMessage.contains("GBNF grammar parse error"))

        engine.close()
        engine.close()
        assertEquals(1, freeCount)

        val postClose = engine.generate(LocalLlmPromptInput("Hello"))
        assertTrue(postClose is LocalLlmGenerationResult.Failure)
        assertTrue((postClose as LocalLlmGenerationResult.Failure).errorMessage.contains("closed", ignoreCase = true))
    }

    @Test
    fun `close during in-flight generate defers freeModel until generate returns`() = runTest {
        val enteredGenerate = CountDownLatch(1)
        val allowGenerateFinish = CountDownLatch(1)
        val freedWhileInGenerate = AtomicBoolean(false)
        val freeCount = AtomicInteger(0)

        val fakeBridge = object : LlamaCppNativeBridge {
            override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 99L
            override fun readDecisionType(modelPath: String): String? = null
            override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
            override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
            override fun allowedCores(): Int = 4
            override fun setThreadCount(handle: Long, threads: Int) = Unit
            override fun freeModel(handle: Long) {
                freeCount.incrementAndGet()
            }

            override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
            override fun generate(
                handle: Long,
                promptPrefix: String,
                unitSuffix: String,
                gbnfGrammar: String?,
                maxTokens: Int,
                temperature: Float,
            ): String {
                enteredGenerate.countDown()
                assertTrue(allowGenerateFinish.await(5, TimeUnit.SECONDS))
                if (freeCount.get() > 0) {
                    freedWhileInGenerate.set(true)
                }
                return "1"
            }

            override fun setAbortRequested(handle: Long, requested: Boolean) = Unit
            override fun getLastError(handle: Long): String? = null
            override fun getLastReusedPrefixTokens(handle: Long): Int = 0
        }

        val engine = LlamaCppEngine.createForTesting(
            handle = 99L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 512,
            bridge = fakeBridge,
            inferenceDispatcher = Dispatchers.IO,
        )

        val deferred = async(Dispatchers.Default) {
            engine.generate(LocalLlmPromptInput("Classify this"))
        }

        assertTrue(enteredGenerate.await(5, TimeUnit.SECONDS))
        engine.close()
        assertEquals(0, freeCount.get())

        allowGenerateFinish.countDown()
        val result = deferred.await()
        assertTrue(result is LocalLlmGenerationResult.Success)
        assertFalse(freedWhileInGenerate.get())
        assertEquals(1, freeCount.get())

        // Subsequent close is idempotent and subsequent generate fails cleanly.
        engine.close()
        assertEquals(1, freeCount.get())
        assertTrue(engine.generate(LocalLlmPromptInput("After close")) is LocalLlmGenerationResult.Failure)
    }

    @Test
    fun `generate rethrows CancellationException instead of returning Failure`() = runTest {
        val fakeBridge = object : LlamaCppNativeBridge {
            override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 55L
            override fun readDecisionType(modelPath: String): String? = null
            override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
            override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
            override fun allowedCores(): Int = 4
            override fun setThreadCount(handle: Long, threads: Int) = Unit
            override fun freeModel(handle: Long) = Unit
            override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
            override fun generate(
                handle: Long,
                promptPrefix: String,
                unitSuffix: String,
                gbnfGrammar: String?,
                maxTokens: Int,
                temperature: Float,
            ): String = throw CancellationException("Batch cancelled")

            override fun setAbortRequested(handle: Long, requested: Boolean) = Unit
            override fun getLastError(handle: Long): String? = null
            override fun getLastReusedPrefixTokens(handle: Long): Int = 0
        }

        val engine = LlamaCppEngine.createForTesting(
            handle = 55L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 512,
            bridge = fakeBridge,
            inferenceDispatcher = Dispatchers.Unconfined,
        )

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
        val abortRequested = AtomicBoolean(false)
        val calls = AtomicInteger(0)
        val fakeBridge = object : LlamaCppNativeBridge {
            override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 66L
            override fun readDecisionType(modelPath: String): String? = null
            override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
            override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
            override fun allowedCores(): Int = 4
            override fun setThreadCount(handle: Long, threads: Int) = Unit
            override fun freeModel(handle: Long) = Unit
            override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
            override fun generate(
                handle: Long,
                promptPrefix: String,
                unitSuffix: String,
                gbnfGrammar: String?,
                maxTokens: Int,
                temperature: Float,
            ): String? {
                if (calls.incrementAndGet() == 1) {
                    enteredGenerate.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (!abortRequested.get() && System.nanoTime() < deadline) Thread.sleep(1)
                }
                return if (abortRequested.get()) null else "1"
            }

            override fun setAbortRequested(handle: Long, requested: Boolean) = abortRequested.set(requested)
            override fun getLastError(handle: Long): String = "aborted"
            override fun getLastReusedPrefixTokens(handle: Long): Int = 0
        }
        val engine = LlamaCppEngine.createForTesting(
            handle = 66L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 512,
            bridge = fakeBridge,
            inferenceDispatcher = Dispatchers.IO,
        )

        val cancelled = async(Dispatchers.Default) { engine.generate(LocalLlmPromptInput("First")) }
        assertTrue(enteredGenerate.await(5, TimeUnit.SECONDS))
        cancelled.cancel()
        assertTrue("Cancelling did not abort the native call", abortRequested.get())
        cancelled.join()
        assertTrue(cancelled.isCancelled)

        assertTrue(engine.generate(LocalLlmPromptInput("Second")) is LocalLlmGenerationResult.Success)
        assertFalse("Finishing normally requested an abort", abortRequested.get())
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
        var coresNow = 0
        var threadsNow: Int? = null
        val threadsUsed = mutableListOf<Int?>()
        val fakeBridge = object : LlamaCppNativeBridge {
            override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long = 88L
            override fun readDecisionType(modelPath: String): String? = null
            override fun countPromptTokens(handle: Long, prompt: String): Int = error("Not used")
            override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? = null
            override fun allowedCores(): Int = coresNow
            override fun setThreadCount(handle: Long, threads: Int) {
                assertEquals(88L, handle)
                threadsNow = threads
            }

            override fun freeModel(handle: Long) = Unit
            override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length
            override fun generate(
                handle: Long,
                promptPrefix: String,
                unitSuffix: String,
                gbnfGrammar: String?,
                maxTokens: Int,
                temperature: Float,
            ): String {
                threadsUsed += threadsNow
                return "1"
            }

            override fun setAbortRequested(handle: Long, requested: Boolean) = Unit
            override fun getLastError(handle: Long): String? = null
            override fun getLastReusedPrefixTokens(handle: Long): Int = 0
        }
        val engine = LlamaCppEngine.createForTesting(
            handle = 88L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            contextSize = 512,
            bridge = fakeBridge,
            inferenceDispatcher = Dispatchers.Unconfined,
        )

        allowedCores.forEach { cores ->
            coresNow = cores
            assertTrue(engine.generate(LocalLlmPromptInput("Unit")) is LocalLlmGenerationResult.Success)
        }

        assertEquals(expected, threadsUsed)
    }
}
