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
 * To run locally, after building the native library for this computer (docs/local-llm-setup.md):
 *   LOCAL_LLM_NATIVE_LIB_DIR=/path/to/app/build/host-native/bin \
 *   LOCAL_LLM_GGUF_PATH=/path/to/Qwen3-1.7B-Q8_0.gguf \
 *   ./gradlew testDebugUnitTest --tests "*LocalLlmIntegrationTest*"
 *
 * Also run it with a Qwen3.5 or LFM model: those cannot rewind their state between units.
 */
class LocalLlmIntegrationTest {

    @Test
    fun `real llama_cpp engine runs deterministic greedy grammar-constrained classification with KV-cache prefix reuse`() =
        runTest {
            val ggufFile = assumeRealModel()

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
                modelFile = ggufFile,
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
                if (canRewind(ggufFile)) {
                    assertTrue(
                        "Expected KV-cache prefix reuse (> 0 reused tokens), got ${secondSuccess.reusedPrefixTokens}",
                        secondSuccess.reusedPrefixTokens > 0,
                    )
                } else {
                    assertEquals("Reused tokens", 0, secondSuccess.reusedPrefixTokens)
                }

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
    fun `each unit of a real llama_cpp run gets the output it gets on its own`() = runTest {
        val ggufFile = assumeRealModel()
        val codes = listOf("politics", "food")
        val units = listOf(
            "The parliament voted today on a new tax reform bill proposed by the prime minister.",
            "I baked a chocolate cake with strawberries for my sister's birthday.",
            "Thousands marched in the capital to demand early elections.",
        )
        // The empty <think> block that Qwen needs makes LFM models answer every unit the same,
        // which would hide a unit affected by the one before it.
        val noThinking = if (ggufFile.name.startsWith("LFM", ignoreCase = true)) "" else "<think>\n\n</think>\n\n"
        val inputs = units.map { text ->
            LocalLlmPromptInput(
                promptPrefix = "<|im_start|>system\nWhat is the Instagram post about: politics or food?\n" +
                    "Respond with only one word: politics or food.<|im_end|>\n<|im_start|>user\n",
                unitSuffix = text,
                trailingCue = "<|im_end|>\n<|im_start|>assistant\n$noThinking",
            )
        }

        val alone = inputs.map { input ->
            LlamaCppEngine.load(ggufFile).use { it.generateOutput(input, codes) }
        }
        val inOneRun = LlamaCppEngine.load(ggufFile).use { engine ->
            inputs.map { engine.generateOutput(it, codes) }
        }

        println("${ggufFile.name}: alone=$alone, in one run=$inOneRun")
        assertEquals(alone, inOneRun)
        assertEquals(listOf("politics", "food", "politics"), inOneRun)
    }

    @Test
    fun `real llama_cpp engine can produce both a code and a longer code that starts with it`() = runTest {
        val ggufFile = assumeRealModel()
        val codes = listOf("1", "10")

        LlamaCppEngine.load(ggufFile).use { engine ->
            val outputs = codes.map { code ->
                engine.generateOutput(
                    LocalLlmPromptInput(
                        promptPrefix = "<|im_start|>user\nRepeat the number exactly, with no other text.\nNumber: ",
                        unitSuffix = code,
                        trailingCue = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
                    ),
                    codes,
                )
            }
            assertEquals(codes, outputs)
        }
    }

    @Test
    fun `cancelling a real llama_cpp generation stops it early and leaves the engine usable`() = runBlocking {
        val ggufFile = assumeRealModel()

        LlamaCppEngine.load(modelFile = ggufFile, contextSize = 2048).use { engine ->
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

    private fun assumeRealModel(): File {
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
        return ggufFile!!
    }

    private suspend fun LlamaCppEngine.generateOutput(input: LocalLlmPromptInput, codes: List<String>): String {
        val result = generate(input, GbnfGrammarBuilder.buildFromCodes(codes))
        assertTrue("Expected Success, got $result", result is LocalLlmGenerationResult.Success)
        return (result as LocalLlmGenerationResult.Success).rawOutput
    }

    /** Qwen3.5 and LFM models keep recurrent state, which llama.cpp cannot rewind to the shared prefix. */
    private fun canRewind(ggufFile: File): Boolean =
        listOf("Qwen3.5", "LFM").none { ggufFile.name.startsWith(it, ignoreCase = true) }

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
