package com.screen.classifier.classifier

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
