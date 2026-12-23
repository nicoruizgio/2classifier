package com.screen.classifier.classifier

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.system.measureTimeMillis

/**
 * Opt-in integration test exercising the real native `llama.cpp` JNI engine ([LlamaCppEngine])
 * against a local chat-style `.gguf` model on disk (e.g., `Qwen3-1.7B-Q8_0.gguf`).
 *
 * Mirrors [OnnxZeroShotClassifierIntegrationTest]: skips cleanly when no `.gguf` model or native
 * library is present in the local test environment.
 *
 * To run locally:
 *   LOCAL_LLM_GGUF_PATH=/path/to/Qwen3-1.7B-Q8_0.gguf \
 *   ./gradlew testDebugUnitTest --tests "*LocalLlmIntegrationTest*"
 */
class LocalLlmIntegrationTest {

    @Test
    fun `real llama_cpp engine runs deterministic greedy grammar-constrained classification with KV-cache prefix reuse`() =
        runTest {
            val ggufFile = resolveGgufModelFile()
            assumeTrue(
                "Skipping real local LLM test: no .gguf model found. " +
                    "Set LOCAL_LLM_GGUF_PATH or run scripts/download_qwen3_gguf.sh to enable.",
                ggufFile != null && ggufFile.isFile,
            )
            assumeTrue(
                "Skipping real local LLM test: native library 'llama_classifier_jni' is not on java.library.path.",
                LlamaCppEngine.isNativeLibraryAvailable(),
            )

            val sharedPrefix = buildString {
                append("<|im_start|>system\n")
                append("You classify Instagram posts into political (1) or non-political (2). ")
                append("Reply with only the single class code: 1 or 2.<|im_end|>\n")
                append("<|im_start|>user\nPost: ")
            }
            val trailingCue = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n"
            val gbnfGrammar = """root ::= "1" | "2""""
            val validCodes = setOf("1", "2")

            LlamaCppEngine.load(
                modelFile = ggufFile!!,
                contextSize = 2048,
            ).use { engine ->
                val politicalInput = LocalLlmPromptInput(
                    promptPrefix = sharedPrefix,
                    unitSuffix = "The parliament voted today on a new tax reform bill proposed by the prime minister.",
                    trailingCue = trailingCue,
                )
                val first = engine.generate(
                    input = politicalInput,
                    gbnfGrammar = gbnfGrammar,
                    options = LocalLlmGenerationOptions(maxTokens = 4, temperature = 0.0f),
                )
                assertTrue("Expected Success, got $first", first is LocalLlmGenerationResult.Success)
                val firstOutput = (first as LocalLlmGenerationResult.Success).rawOutput.trim()
                assertTrue("Output '$firstOutput' violated GBNF grammar $validCodes", firstOutput in validCodes)

                // Second call with the same prefix should reuse KV cache and stay within grammar.
                val nonPoliticalInput = LocalLlmPromptInput(
                    promptPrefix = sharedPrefix,
                    unitSuffix = "I baked a chocolate cake with strawberries for my sister's birthday.",
                    trailingCue = trailingCue,
                )
                val second = engine.generate(
                    input = nonPoliticalInput,
                    gbnfGrammar = gbnfGrammar,
                    options = LocalLlmGenerationOptions(maxTokens = 4, temperature = 0.0f),
                )
                assertTrue("Expected Success, got $second", second is LocalLlmGenerationResult.Success)
                val secondSuccess = second as LocalLlmGenerationResult.Success
                assertTrue(
                    "Output '${secondSuccess.rawOutput}' violated GBNF grammar $validCodes",
                    secondSuccess.rawOutput.trim() in validCodes,
                )
                assertTrue(
                    "Expected KV-cache prefix reuse (> 0 reused tokens), got ${secondSuccess.reusedPrefixTokens}",
                    secondSuccess.reusedPrefixTokens > 0,
                )

                // Determinism check: repeating the first input with temperature=0.0 yields the exact same output.
                val repeat = engine.generate(
                    input = politicalInput,
                    gbnfGrammar = gbnfGrammar,
                    options = LocalLlmGenerationOptions(maxTokens = 4, temperature = 0.0f),
                )
                assertTrue("Expected Success, got $repeat", repeat is LocalLlmGenerationResult.Success)
                assertEquals(firstOutput, (repeat as LocalLlmGenerationResult.Success).rawOutput.trim())
            }
        }

    @Test
    fun `cancelling a real llama_cpp generation stops it early and leaves the engine usable`() = runBlocking {
        val ggufFile = resolveGgufModelFile()
        assumeTrue(
            "Skipping real local LLM test: no .gguf model found. " +
                "Set LOCAL_LLM_GGUF_PATH or run scripts/download_qwen3_gguf.sh to enable.",
            ggufFile != null && ggufFile.isFile,
        )
        assumeTrue(
            "Skipping real local LLM test: native library 'llama_classifier_jni' is not on java.library.path.",
            LlamaCppEngine.isNativeLibraryAvailable(),
        )

        LlamaCppEngine.load(modelFile = ggufFile!!, contextSize = 2048).use { engine ->
            val longInput = LocalLlmPromptInput(
                promptPrefix = "Classify this post as 1 or 2.\nPost: ",
                unitSuffix = "The parliament voted on a new tax bill today. ".repeat(150),
                trailingCue = "\nCode: ",
            )
            val options = LocalLlmGenerationOptions(maxTokens = 4)
            val grammar = """root ::= "1" | "2""""

            var uncancelled: LocalLlmGenerationResult? = null
            val fullMillis = measureTimeMillis { uncancelled = engine.generate(longInput, grammar, options) }
            assertTrue("Expected Success, got $uncancelled", uncancelled is LocalLlmGenerationResult.Success)

            val generation = async(Dispatchers.Default) { engine.generate(longInput, grammar, options) }
            delay(fullMillis / 4)
            assertTrue("Generation finished before it could be cancelled", generation.isActive)
            val stopMillis = measureTimeMillis { generation.cancelAndJoin() }
            println("Full generation: $fullMillis ms; stopped $stopMillis ms after cancelling")
            assertTrue("Took $stopMillis ms of $fullMillis ms to stop", stopMillis < fullMillis / 4)

            val afterCancel = engine.generate(longInput, grammar, options)
            assertTrue("Expected Success, got $afterCancel", afterCancel is LocalLlmGenerationResult.Success)
            assertEquals(
                (uncancelled as LocalLlmGenerationResult.Success).rawOutput,
                (afterCancel as LocalLlmGenerationResult.Success).rawOutput,
            )
        }
    }

    private fun resolveGgufModelFile(): File? {
        val envPath = System.getenv("LOCAL_LLM_GGUF_PATH")?.takeIf { it.isNotBlank() }?.let(::File)
        if (envPath != null && envPath.isFile) return envPath

        val candidateDirs = listOf(File("exported_llm"), File("../exported_llm"))
        for (dir in candidateDirs) {
            // d1-2B cannot generate text: see LocalLlmDecisionIntegrationTest.
            val match = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && !it.name.startsWith("d1-")
            }
            if (match != null) return match
        }
        return null
    }
}
