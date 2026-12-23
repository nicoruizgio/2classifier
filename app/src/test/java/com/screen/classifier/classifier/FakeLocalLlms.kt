package com.screen.classifier.classifier

typealias LocalLlmGenerateFn = suspend (
    input: LocalLlmPromptInput,
    gbnfGrammar: String?,
    options: LocalLlmGenerationOptions,
) -> LocalLlmGenerationResult

/** A generative model that answers every prompt with [generate]. */
fun generativeLlm(
    modelName: String = "model.gguf",
    contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    generate: LocalLlmGenerateFn,
): LocalLlmModel = object : LocalLlmModel {
    override val modelName = modelName
    override val contextSize = contextSize
    override val kind = LocalLlmModelKind.GENERATIVE

    override suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String?,
        options: LocalLlmGenerationOptions,
    ): LocalLlmGenerationResult = generate.invoke(input, gbnfGrammar, options)

    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
        error("A generative model was asked for a decision.")
}

/** A decision model that answers with [answer] and records what it was asked. */
class FakeDecisionEngine(
    override val modelName: String = "d1-2B-Q4_0.gguf",
    override val contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    private val answer: suspend (input: LocalLlmPromptInput, options: List<String>) -> LocalLlmDecisionResult,
) : LocalLlmEngine {
    override val kind = LocalLlmModelKind.DECISION
    val prompts = mutableListOf<String>()
    val options = mutableListOf<List<String>>()

    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult {
        prompts += input.fullPrompt
        this.options += options
        return answer(input, options)
    }

    override suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String?,
        options: LocalLlmGenerationOptions,
    ): LocalLlmGenerationResult = error("A decision model was asked to generate.")

    override fun close() = Unit
}

fun decided(vararg probabilities: Float): LocalLlmDecisionResult =
    LocalLlmDecisionResult.Success(probabilities.toList())
