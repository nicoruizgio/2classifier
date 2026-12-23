package com.screen.classifier.classifier

import com.screen.classifier.coroutines.runCatchingCancellable
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus

data class LocalLlmUnitClassification(
    val predictedCode: String?,
    val predictedLabel: String?,
    val rawOutput: String,
    val parseStatus: LlmParseStatus,
    val wasTruncated: Boolean = false,
    /** One for each class, in the order of the classes. Empty for a generative model or a failed unit. */
    val classProbabilities: List<ClassProbability> = emptyList(),
)

/**
 * Shared per-unit Local LLM classifier used by Session and Evaluation Dataset runs and by the
 * Model tab test. Callers supply the Classification Prompt and the text; how the model is asked
 * and how its answer is read stay in here.
 *
 * It also chooses how to ask, from the model kind: a decision model scores the class labels, a
 * generative model writes an output code.
 *
 * For generative models it ensures:
 * - Consistent prompt rendering with a reusable `promptPrefix` for KV-cache prefix reuse.
 * - Safe context-budget truncation of oversized Content Units while preserving the
 *   prompt prefix and assistant turn cue.
 * - Resilient per-unit error handling: invalid outputs and non-cancellation inference
 *   failures are recorded on the unit rather than aborting the batch.
 */
object LocalLlmBatchClassifier {

    private const val PREVIEW_SAMPLE_TEXT = "Text to classify."

    /**
     * What a model of [kind] reads for a Classification Prompt and a short sample text, written by the
     * same renderers as [classifyUnit]. It fails, as every unit would, if that kind cannot take the prompt.
     */
    fun previewPrompt(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        kind: LocalLlmModelKind,
    ): Result<String> = runCatching {
        when (kind) {
            LocalLlmModelKind.DECISION ->
                DecisionPromptRenderer.render(instructions, classes, PREVIEW_SAMPLE_TEXT).input
            LocalLlmModelKind.GENERATIVE ->
                ClassificationPromptRenderer.render(instructions, classes, PREVIEW_SAMPLE_TEXT).toPromptInput()
        }.fullPrompt
    }

    fun buildPromptInput(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(),
    ): TruncatedPromptInput {
        val rendered = ClassificationPromptRenderer.render(
            instructions = instructions,
            classes = classes,
            contentUnitText = contentUnitText,
        )
        val budget = LocalLlmContextTruncator.computePromptTokenBudget(
            contextSize = options.contextSize,
            maxOutputTokens = options.maxTokens,
        )
        return LocalLlmContextTruncator.truncate(
            input = rendered.toPromptInput(),
            maxPromptTokens = budget,
        )
    }

    /**
     * Why a model of this [kind] cannot classify any unit with [classes], or null if it can. A run checks
     * this before its first unit, so that it fails once instead of storing the same error for every unit.
     */
    fun findPromptProblem(kind: LocalLlmModelKind, classes: List<ClassificationPromptClass>): String? = when (kind) {
        LocalLlmModelKind.DECISION -> DecisionPromptRenderer.findProblem(classes)
        LocalLlmModelKind.GENERATIVE -> null
    }

    /** Throws [LocalLlmModelChangedException], because the unit must get no result then. */
    suspend fun classifyUnit(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
        model: LocalLlmModel,
    ): LocalLlmUnitClassification = when (model.kind) {
        LocalLlmModelKind.DECISION -> decideUnit(instructions, classes, contentUnitText, model)
        LocalLlmModelKind.GENERATIVE -> generateUnit(instructions, classes, contentUnitText, model)
    }

    /** The prediction is the most probable class, so there is no invalid output. */
    private suspend fun decideUnit(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
        model: LocalLlmModel,
    ): LocalLlmUnitClassification {
        val decision = runCatchingCancellable {
            val rendered = DecisionPromptRenderer.render(instructions, classes, contentUnitText)
            model.decide(rendered.input, rendered.options)
        }.getOrElse { return inferenceErrorUnlessModelChanged(it) }

        return when (decision) {
            is LocalLlmDecisionResult.Failure -> inferenceError(decision.errorMessage)
            is LocalLlmDecisionResult.Success -> {
                val predicted = classes[decision.probabilities.indices.maxBy { decision.probabilities[it] }]
                LocalLlmUnitClassification(
                    predictedCode = predicted.code.trim(),
                    predictedLabel = predicted.label.trim(),
                    rawOutput = predicted.code.trim(),
                    parseStatus = LlmParseStatus.VALID,
                    wasTruncated = decision.truncated,
                    classProbabilities = classes.zip(decision.probabilities) { entry, probability ->
                        ClassProbability(entry.label.trim(), entry.code.trim(), probability)
                    },
                )
            }
        }
    }

    private suspend fun generateUnit(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
        model: LocalLlmModel,
    ): LocalLlmUnitClassification {
        val options = LocalLlmGenerationOptions(contextSize = model.contextSize)
        val truncated = buildPromptInput(
            instructions = instructions,
            classes = classes,
            contentUnitText = contentUnitText,
            options = options,
        )
        val gbnfGrammar = GbnfGrammarBuilder.buildFromClasses(classes)
        val generationResult = runCatchingCancellable {
            model.generate(truncated.toPromptInput(), gbnfGrammar, options)
        }.getOrElse { return inferenceErrorUnlessModelChanged(it, truncated.wasTruncated) }

        return when (generationResult) {
            is LocalLlmGenerationResult.Failure ->
                inferenceError(generationResult.errorMessage, wasTruncated = truncated.wasTruncated)
            is LocalLlmGenerationResult.Success -> {
                val wasTruncated = truncated.wasTruncated || generationResult.truncated
                when (val parsed = ClassificationOutputParser.parse(classes, generationResult.rawOutput)) {
                    is ClassificationOutputParseResult.Valid -> LocalLlmUnitClassification(
                        predictedCode = parsed.code,
                        predictedLabel = parsed.label,
                        rawOutput = parsed.rawOutput,
                        parseStatus = LlmParseStatus.VALID,
                        wasTruncated = wasTruncated,
                    )
                    is ClassificationOutputParseResult.InvalidOutput -> LocalLlmUnitClassification(
                        predictedCode = null,
                        predictedLabel = null,
                        rawOutput = parsed.rawOutput,
                        parseStatus = LlmParseStatus.INVALID_OUTPUT,
                        wasTruncated = wasTruncated,
                    )
                }
            }
        }
    }

    private fun inferenceErrorUnlessModelChanged(error: Throwable, wasTruncated: Boolean = false) =
        if (error is LocalLlmModelChangedException) throw error else inferenceError(error.message, error, wasTruncated)

    private fun inferenceError(
        message: String?,
        cause: Throwable? = null,
        wasTruncated: Boolean = false,
    ) = LocalLlmUnitClassification(
        predictedCode = null,
        predictedLabel = null,
        rawOutput = message?.takeIf { it.isNotBlank() }
            ?: cause?.let { "Local LLM inference failed (${it.javaClass.simpleName})" }
            ?: "Local LLM inference failed.",
        parseStatus = LlmParseStatus.INFERENCE_ERROR,
        wasTruncated = wasTruncated,
    )
}
