package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.CancellationException

typealias LocalLlmGenerateFn = suspend (
    input: LocalLlmPromptInput,
    gbnfGrammar: String?,
    options: LocalLlmGenerationOptions,
) -> LocalLlmGenerationResult

data class LocalLlmUnitClassification(
    val predictedCode: String?,
    val predictedLabel: String?,
    val rawOutput: String,
    val parseStatus: LlmParseStatus,
    val wasTruncated: Boolean = false,
)

/**
 * Shared per-unit Local LLM classifier used by Session and Evaluation Dataset runs and by the
 * Model tab test. Callers supply the Classification Prompt and the text; how the model is asked
 * and how its answer is read stay in here.
 *
 * Ensures:
 * - Consistent prompt rendering with a reusable `promptPrefix` for KV-cache prefix reuse.
 * - Safe context-budget truncation of oversized Content Units while preserving the
 *   prompt prefix and assistant turn cue.
 * - Resilient per-unit error handling: invalid outputs and non-cancellation inference
 *   failures are recorded on the unit rather than aborting the batch.
 */
object LocalLlmBatchClassifier {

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

    suspend fun classifyUnit(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
        generate: LocalLlmGenerateFn,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(),
    ): LocalLlmUnitClassification {
        val truncated = buildPromptInput(
            instructions = instructions,
            classes = classes,
            contentUnitText = contentUnitText,
            options = options,
        )
        val gbnfGrammar = GbnfGrammarBuilder.buildFromClasses(classes)
        val generationResult = try {
            generate(
                truncated.toPromptInput(),
                gbnfGrammar,
                options,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "Local LLM inference failed (${error.javaClass.simpleName})"
            return LocalLlmUnitClassification(
                predictedCode = null,
                predictedLabel = null,
                rawOutput = message,
                parseStatus = LlmParseStatus.INFERENCE_ERROR,
                wasTruncated = truncated.wasTruncated,
            )
        }

        return when (generationResult) {
            is LocalLlmGenerationResult.Failure -> {
                val message = generationResult.errorMessage.takeIf { it.isNotBlank() }
                    ?: "Local LLM inference failed."
                LocalLlmUnitClassification(
                    predictedCode = null,
                    predictedLabel = null,
                    rawOutput = message,
                    parseStatus = LlmParseStatus.INFERENCE_ERROR,
                    wasTruncated = truncated.wasTruncated,
                )
            }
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
}
