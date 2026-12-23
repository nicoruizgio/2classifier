package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLlmBatchClassifierTest {

    private val binaryClasses = listOf(
        ClassificationPromptClass(label = "political", code = "1"),
        ClassificationPromptClass(label = "non-political", code = "2"),
    )

    @Test
    fun classifiesUnitsWithIdenticalSharedPrefixAndValidCodeParsing() = runTest {
        val capturedInputs = mutableListOf<LocalLlmPromptInput>()
        val capturedGrammars = mutableListOf<String?>()

        val generate: LocalLlmGenerateFn = { input, grammar, _ ->
            capturedInputs += input
            capturedGrammars += grammar
            if (input.unitSuffix.contains("Parliament")) {
                LocalLlmGenerationResult.Success(rawOutput = "1")
            } else {
                LocalLlmGenerationResult.Success(rawOutput = " 2 ")
            }
        }

        val grammar = GbnfGrammarBuilder.buildFromClasses(binaryClasses)
        val first = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify Instagram posts.",
            classes = binaryClasses,
            contentUnitText = "Parliament votes on new budget.",
            gbnfGrammar = grammar,
            generate = generate,
        )
        val second = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify Instagram posts.",
            classes = binaryClasses,
            contentUnitText = "Homemade pasta recipe.",
            gbnfGrammar = grammar,
            generate = generate,
        )

        assertEquals(LlmParseStatus.VALID, first.parseStatus)
        assertEquals("1", first.predictedCode)
        assertEquals("political", first.predictedLabel)
        assertEquals("1", first.rawOutput)

        assertEquals(LlmParseStatus.VALID, second.parseStatus)
        assertEquals("2", second.predictedCode)
        assertEquals("non-political", second.predictedLabel)
        assertEquals(" 2 ", second.rawOutput)

        // Shared promptPrefix is byte-for-byte identical across units for KV-cache reuse.
        assertEquals(2, capturedInputs.size)
        assertEquals(capturedInputs[0].promptPrefix, capturedInputs[1].promptPrefix)
        assertTrue(capturedInputs[0].promptPrefix.isNotEmpty())
        assertTrue(capturedInputs[0].trailingCue.contains("<|im_start|>assistant"))
        assertEquals(listOf(grammar, grammar), capturedGrammars)
    }

    @Test
    fun truncatesOversizedUnitSafelyWhilePreservingPrefixAndAssistantCue() = runTest {
        var capturedInput: LocalLlmPromptInput? = null
        val hugeUnitText = "A".repeat(10_000)

        val result = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify political posts.",
            classes = binaryClasses,
            contentUnitText = hugeUnitText,
            gbnfGrammar = GbnfGrammarBuilder.buildFromClasses(binaryClasses),
            options = LocalLlmGenerationOptions(
                maxTokens = 16,
                contextSize = 256,
            ),
            generate = { input, _, _ ->
                capturedInput = input
                LocalLlmGenerationResult.Success(rawOutput = "2")
            },
        )

        assertEquals(LlmParseStatus.VALID, result.parseStatus)
        assertTrue(result.wasTruncated)
        val input = capturedInput!!
        assertTrue(input.unitSuffix.length < hugeUnitText.length)
        assertTrue(input.unitSuffix.endsWith("..."))
        assertTrue(input.trailingCue.contains("<|im_start|>assistant"))
        assertTrue(input.trailingCue.contains("<think>\n\n</think>"))
    }

    @Test
    fun recordsInvalidOutputAndInferenceErrorWithoutThrowing() = runTest {
        val grammar = GbnfGrammarBuilder.buildFromClasses(binaryClasses)

        val invalid = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify posts.",
            classes = binaryClasses,
            contentUnitText = "Ambiguous text",
            gbnfGrammar = grammar,
            generate = { _, _, _ -> LocalLlmGenerationResult.Success(rawOutput = "maybe") },
        )
        assertEquals(LlmParseStatus.INVALID_OUTPUT, invalid.parseStatus)
        assertNull(invalid.predictedCode)
        assertNull(invalid.predictedLabel)
        assertEquals("maybe", invalid.rawOutput)

        val failure = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify posts.",
            classes = binaryClasses,
            contentUnitText = "Error text",
            gbnfGrammar = grammar,
            generate = { _, _, _ -> LocalLlmGenerationResult.Failure("llama_decode failed (-1)") },
        )
        assertEquals(LlmParseStatus.INFERENCE_ERROR, failure.parseStatus)
        assertNull(failure.predictedCode)
        assertNull(failure.predictedLabel)
        assertEquals("llama_decode failed (-1)", failure.rawOutput)

        val thrown = LocalLlmBatchClassifier.classifyUnit(
            instructions = "Classify posts.",
            classes = binaryClasses,
            contentUnitText = "Crash text",
            gbnfGrammar = grammar,
            generate = { _, _, _ -> throw IllegalStateException("JNI fault") },
        )
        assertEquals(LlmParseStatus.INFERENCE_ERROR, thrown.parseStatus)
        assertNull(thrown.predictedCode)
        assertNull(thrown.predictedLabel)
        assertEquals("JNI fault", thrown.rawOutput)
    }

    @Test
    fun rethrowsCancellationExceptionImmediately() = runTest {
        var caught = false
        try {
            LocalLlmBatchClassifier.classifyUnit(
                instructions = "Classify posts.",
                classes = binaryClasses,
                contentUnitText = "Cancel me",
                gbnfGrammar = GbnfGrammarBuilder.buildFromClasses(binaryClasses),
                generate = { _, _, _ -> throw CancellationException("cancelled") },
            )
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
    }
}
