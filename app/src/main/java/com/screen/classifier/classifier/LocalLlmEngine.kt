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
 * Defaults enforce greedy decoding ([temperature] = 0.0f).
 */
data class LocalLlmGenerationOptions(
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val temperature: Float = 0.0f,
    val contextSize: Int = DEFAULT_CONTEXT_SIZE,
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

/** How a model is asked and how it answers. */
enum class LocalLlmModelKind {
    /** Reads the prompt once and scores the options of a question (`lfm3-d1`, which is d1-2B). */
    DECISION,

    /** Writes text: a chat-style model such as Qwen3. */
    GENERATIVE,
}

sealed interface LocalLlmDecisionResult {
    /** One probability per option, in the order the options were given. They add up to 1. */
    data class Success(
        val probabilities: List<Float>,
        val truncated: Boolean = false,
    ) : LocalLlmDecisionResult

    data class Failure(
        val errorMessage: String,
        val cause: Throwable? = null,
    ) : LocalLlmDecisionResult
}

/**
 * The two ways to ask a model. Only [LocalLlmBatchClassifier] chooses between them, from the
 * [LocalLlmModelKind]. Asking a model of the other kind gives a failure.
 */
interface LocalLlmInference {
    suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String? = null,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(),
    ): LocalLlmGenerationResult

    /**
     * Asks which of [options] answers the prompt. Each option is the short code the prompt shows for it,
     * such as "A". If the prompt does not fit, only its [LocalLlmPromptInput.unitSuffix], the text, is
     * shortened. It is a failure if the other parts leave no room for the text.
     */
    suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult
}

/** A model with what a caller must know to ask it. They travel together, so they always describe the same model. */
interface LocalLlmModel : LocalLlmInference {
    val modelName: String
    val contextSize: Int
    val kind: LocalLlmModelKind
}

/**
 * Single native-boundary seam for on-device local LLM inference (backed by `llama.cpp` via JNI).
 * Unit and Robolectric tests fake only this seam.
 */
interface LocalLlmEngine : LocalLlmModel, AutoCloseable {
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
