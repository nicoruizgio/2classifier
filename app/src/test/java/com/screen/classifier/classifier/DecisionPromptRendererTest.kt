package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a decision model is asked for a Classification Prompt, seen through [LocalLlmBatchClassifier]. */
class DecisionPromptRendererTest {

    private val classes = listOf(
        ClassificationPromptClass(label = "politics", code = "1"),
        ClassificationPromptClass(label = " food_and_drink ", code = "2"),
        ClassificationPromptClass(label = "travel", code = "3"),
    )

    @Test
    fun `the text comes first, then the question and the labels in the researcher's order`() = runTest {
        assertEquals(
            """
            <|startoftext|><|im_start|>user
            Bread and
            tomatoes


            QUESTION:
            Choose the main topic.

            Options:
            A politics
            B food and drink
            C travel

            Reply with the option code only.<|im_end|>
            <|im_start|>assistant
            <think></think>
            """.trimIndent(),
            promptFor(" Choose the main topic.\n", "Bread and\ntomatoes"),
        )
    }

    @Test
    fun `the text placeholder in the instructions becomes a reference to the text above`() = runTest {
        val prompt = promptFor("Read {{text}}. Is {{text}} about food?", "Bread {{text}}")

        assertEquals(
            "<|startoftext|><|im_start|>user\nBread {{text}}\n\n\nQUESTION:\n" +
                "Read the text above. Is the text above about food?",
            prompt.substringBefore("\n\nOptions:"),
        )
    }

    @Test
    fun `more classes than letters give an error on the unit`() = runTest {
        val engine = FakeDecisionEngine { _, _ -> error("Not used") }

        val result = classify(engine, "Topic?", "Text", List(27) { ClassificationPromptClass("label $it", "$it") })

        assertEquals(LlmParseStatus.INFERENCE_ERROR, result.parseStatus)
        assertEquals("A decision model can choose between at most 26 classes, not 27.", result.rawOutput)
    }

    private suspend fun promptFor(instructions: String, text: String): String {
        val engine = FakeDecisionEngine { _, _ -> decided(0.2f, 0.3f, 0.5f) }
        classify(engine, instructions, text, classes)
        assertEquals(listOf(listOf("A", "B", "C")), engine.options)
        return engine.prompts.single()
    }

    private suspend fun classify(
        engine: FakeDecisionEngine,
        instructions: String,
        text: String,
        classes: List<ClassificationPromptClass>,
    ) = LocalLlmBatchClassifier.classifyUnit(instructions, classes, text, engine.kind, engine)
}
