package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.system.measureTimeMillis

/**
 * Opt-in test of the real native engine with d1-2B. It skips when there is no model or native library.
 *
 *   LOCAL_LLM_NATIVE_LIB_DIR=/path/to/app/build/host-native/bin \
 *   LOCAL_LLM_D1_GGUF_PATH=/path/to/d1-2B-Q4_0.gguf \
 *   ./gradlew testDebugUnitTest --tests "*LocalLlmDecisionIntegrationTest*"
 *
 * It also writes the probabilities to `app/build/d1-decisions.json`, which `scripts/d1_reference.py`
 * compares with llama.cpp's own server. See `docs/agents/build.md`.
 */
class LocalLlmDecisionIntegrationTest {

    private class Case(
        val name: String,
        val instructions: String,
        val labels: List<String>,
        val texts: List<String>,
    ) {
        val classes = labels.mapIndexed { index, label -> ClassificationPromptClass(label, code = "${index + 1}") }
    }

    private val politics = Case(
        name = "two classes",
        instructions = "Decide whether the text is about politics or not.",
        labels = listOf("political", "non-political"),
        texts = listOf(
            "The parliament voted today on a new tax reform bill proposed by the prime minister.",
            "I baked a chocolate cake with strawberries for my sister's birthday. 🎂🍓",
            "The city council will hold a public hearing on the housing budget next Tuesday.",
            "Sunset over the lake after a long hike. Nothing beats the mountains! 🏔️✨",
            "El gobierno anunció nuevas medidas para reducir el desempleo juvenil.",
            "Receta fácil: tortilla de patatas con cebolla, lista en 30 minutos.",
            "Der Bundestag debattiert heute über das neue Klimaschutzgesetz.",
            "Mein Hund hat heute zum ersten Mal Schnee gesehen ❄️🐶",
            "New running shoes arrived. 10 km tomorrow morning, who is in?",
            "Volunteers planted two hundred trees along the river on Saturday.",
            "Turnout in the regional election reached its highest level in twenty years.",
            "Family day 👨\u200d👩\u200d👧\u200d👦🇪🇸 #love\u200b",
            "Ends with newlines\n\n",
            "\n\nStarts with newlines",
            "Tabs\tand \"quotes\" \\ and {{ braces }}",
            "",
            // Longer than the 512 tokens that a generative model reads at once.
            "The finance committee then debated the budget for schools, roads and hospitals. ".repeat(60),
        ),
    )

    private val cases = listOf(
        politics,
        Case(
            name = "three classes",
            instructions = "What is the tone of the text?",
            labels = listOf("positive", "neutral", "negative"),
            texts = listOf(
                "Best concert of my life, I am still smiling!",
                "The train leaves from platform four at 9:15.",
                "The delivery was late and the box was broken. Very disappointed.",
                "It was fine, I guess.",
            ),
        ),
        Case(
            name = "five classes",
            instructions = "Read {{text}} and choose the main topic.",
            labels = listOf("politics", "sports", "food_and_drink", "travel", "science & technology"),
            texts = listOf(
                "The striker scored twice in the final ten minutes to win the cup.",
                "Slow-cooked lentil soup with cumin and lemon, perfect for cold evenings.",
                "Three days in Lisbon: trams, tiled houses and the best viewpoints.",
                "Astronomers measured the mass of a distant planet with a new telescope.",
                "The senate rejected the amendment after a long debate.",
                "We tried the street food market before the football match. ⚽🌮",
                "La selección femenina ganó el partido por dos goles a uno.",
                "Ein Wochenende in Wien: Kaffeehäuser, Museen und lange Spaziergänge.",
                "Ministers from twelve countries agreed on rules for artificial intelligence.",
            ),
        ),
        Case(
            name = "eleven classes",
            instructions = "Which month does the text mention?",
            labels = listOf(
                "January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
                "none of these",
            ),
            texts = listOf("The festival takes place in the first week of July.", "The shop is closed on Mondays."),
        ),
    )

    @Test
    fun `d1-2B classifies clear texts, and no unit changes the next one`() = withD1 { engine ->
        val (political, cake) = politics.texts

        val first = engine.probabilities(politics, political)
        val second = engine.probabilities(politics, cake)

        assertEquals(1.0, first.sum().toDouble(), 1e-4)
        assertEquals(1.0, second.sum().toDouble(), 1e-4)
        assertEquals("Repeated call", first, engine.probabilities(politics, political))
        assertEquals("political", engine.classify(politics, political).predictedLabel)
        assertEquals("non-political", engine.classify(politics, cake).predictedLabel)
        LlamaCppEngine.load(d1File()!!).use { fresh ->
            assertEquals("Second unit on its own", fresh.probabilities(politics, cake), second)
        }
    }

    @Test
    fun `cancelling a real decision stops it early and leaves the engine usable`() = withD1 { engine ->
        val longText = politics.texts.last()
        var uncancelled = emptyList<Float>()
        val fullMillis = measureTimeMillis { uncancelled = engine.probabilities(politics, longText) }

        val decision = async(Dispatchers.Default) { engine.probabilities(politics, longText) }
        delay(fullMillis / 4)
        assertTrue("The decision finished before it could be cancelled", decision.isActive)
        val stopMillis = measureTimeMillis { decision.cancelAndJoin() }

        println("Full decision: $fullMillis ms; stopped $stopMillis ms after cancelling")
        assertTrue("Took $stopMillis ms of $fullMillis ms to stop", stopMillis < fullMillis / 4)
        assertEquals(uncancelled, engine.probabilities(politics, longText))
    }

    @Test
    fun `a prompt that does not fit gives an error on the unit`() = withD1 { engine ->
        val result = engine.classify(politics, "The parliament voted. ".repeat(1_000))

        assertEquals(LlmParseStatus.INFERENCE_ERROR, result.parseStatus)
        assertEquals(LlmParseStatus.VALID, engine.classify(politics, politics.texts.first()).parseStatus)
    }

    @Test
    fun `writes the probabilities to compare with the llama_cpp server`() = withD1 { engine ->
        val json = cases.map { case ->
            val probabilities = case.texts.map { engine.probabilities(case, it) }
            """{"name": ${quote(case.name)}, "instructions": ${quote(case.instructions)}, """ +
                """"labels": ${case.labels.map(::quote)}, "texts": ${case.texts.map(::quote)}, """ +
                """"probabilities": $probabilities}"""
        }.joinToString(",\n", prefix = "{\"cases\": [\n", postfix = "\n]}\n")
        File("build/d1-decisions.json").apply { parentFile?.mkdirs() }.writeText(json)
    }

    /** A JSON string. Everything but plain letters, digits and spaces is escaped. */
    private fun quote(text: String): String = text.toCharArray().joinToString("", prefix = "\"", postfix = "\"") {
        if (it.code < 128 && it.isLetterOrDigit() || it == ' ') "$it" else "\\u%04x".format(it.code)
    }

    private suspend fun LlamaCppEngine.classify(case: Case, text: String) =
        LocalLlmBatchClassifier.classifyUnit(case.instructions, case.classes, text, kind, this)

    private suspend fun LlamaCppEngine.probabilities(case: Case, text: String): List<Float> {
        val prompt = DecisionPromptRenderer.render(case.instructions, case.classes, text)
        val result = decide(prompt.input, prompt.options)
        assertTrue("Expected Success, got $result", result is LocalLlmDecisionResult.Success)
        return (result as LocalLlmDecisionResult.Success).probabilities
    }

    private fun withD1(block: suspend CoroutineScope.(LlamaCppEngine) -> Unit) = runBlocking {
        val model = d1File()
        assumeTrue("Skipping: set LOCAL_LLM_D1_GGUF_PATH to d1-2B-Q4_0.gguf.", model != null)
        assumeTrue(
            "Skipping: native library 'llama_classifier_jni' is not on java.library.path.",
            LlamaCppEngine.isNativeLibraryAvailable(),
        )
        LlamaCppEngine.load(model!!).use { engine ->
            assertEquals(LocalLlmModelKind.DECISION, engine.kind)
            block(engine)
        }
    }

    private fun d1File(): File? = System.getenv("LOCAL_LLM_D1_GGUF_PATH")?.let(::File)?.takeIf { it.isFile }
}
