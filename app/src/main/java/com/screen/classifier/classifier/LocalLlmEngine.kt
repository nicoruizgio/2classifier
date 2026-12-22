package com.screen.classifier.classifier

/**
 * Structured prompt input split into a reusable [promptPrefix] (for KV-cache prefix reuse
 * across Content Units in a batch) and a per-unit [unitSuffix].
 *
 * When a prompt does not need prefix/suffix splitting, pass the full prompt as [promptPrefix]
 * with an empty [unitSuffix].
 */
data class LocalLlmPromptInput(
    val promptPrefix: String,
    val unitSuffix: String = "",
    val trailingCue: String = "",
) {
    val fullPrompt: String
        get() = promptPrefix + unitSuffix + trailingCue
}

/**
 * Deterministic decoding options for local LLM classification.
 * Defaults enforce greedy decoding ([temperature] = 0.0f) and Qwen3 no-think mode.
 */
data class LocalLlmGenerationOptions(
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val temperature: Float = 0.0f,
    val contextSize: Int = DEFAULT_CONTEXT_SIZE,
    val disableThinking: Boolean = true,
) {
    init {
        require(maxTokens > 0) { "maxTokens must be positive." }
        require(temperature >= 0.0f) { "temperature must be non-negative." }
        require(contextSize >= MIN_CONTEXT_SIZE) { "contextSize must be at least $MIN_CONTEXT_SIZE." }
    }

    companion object {
        const val DEFAULT_MAX_TOKENS = 16
        const val DEFAULT_CONTEXT_SIZE = 2048
        const val MIN_CONTEXT_SIZE = 128
    }
}

sealed interface LocalLlmGenerationResult {
    data class Success(
        val rawOutput: String,
        val truncated: Boolean = false,
        val reusedPrefixTokens: Int = 0,
    ) : LocalLlmGenerationResult

    data class Failure(
        val errorMessage: String,
        val cause: Throwable? = null,
    ) : LocalLlmGenerationResult
}

/**
 * Single native-boundary seam for on-device local LLM inference (backed by `llama.cpp` via JNI).
 * Unit and Robolectric tests fake only this seam.
 */
interface LocalLlmEngine : AutoCloseable {
    val modelName: String
    val contextSize: Int

    suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String? = null,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(contextSize = contextSize),
    ): LocalLlmGenerationResult

    suspend fun generate(
        prompt: String,
        gbnfGrammar: String? = null,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(contextSize = contextSize),
    ): LocalLlmGenerationResult = generate(
        input = LocalLlmPromptInput(promptPrefix = prompt),
        gbnfGrammar = gbnfGrammar,
        options = options,
    )
}
