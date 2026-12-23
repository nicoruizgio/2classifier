package com.screen.classifier.classifier

import kotlin.math.ceil

data class TruncatedPromptInput(
    val promptPrefix: String,
    val unitSuffix: String,
    val trailingCue: String,
    val wasTruncated: Boolean,
) {
    val fullPrompt: String
        get() = promptPrefix + unitSuffix + trailingCue

    fun toPromptInput(): LocalLlmPromptInput = LocalLlmPromptInput(
        promptPrefix = promptPrefix,
        unitSuffix = unitSuffix,
        trailingCue = trailingCue,
    )
}

/**
 * Safely truncates oversized Content Unit text (and, as a last resort, prompt prefix text)
 * to fit within the model's context budget without splitting UTF-16 surrogate pairs or crashing.
 */
object LocalLlmContextTruncator {

    private const val ELLIPSIS = "..."
    private const val DEFAULT_SAFETY_MARGIN_TOKENS = 16

    fun computePromptTokenBudget(
        contextSize: Int,
        maxOutputTokens: Int,
        safetyMarginTokens: Int = DEFAULT_SAFETY_MARGIN_TOKENS,
    ): Int = (contextSize - maxOutputTokens - safetyMarginTokens).coerceAtLeast(1)

    fun estimateTokenCount(text: String, charsPerToken: Double = 3.0): Int {
        if (text.isEmpty()) return 0
        return ceil(text.length / charsPerToken).toInt().coerceAtLeast(1)
    }

    fun truncate(
        input: LocalLlmPromptInput,
        maxPromptTokens: Int,
        tokenCounter: (String) -> Int = { estimateTokenCount(it) },
    ): TruncatedPromptInput {
        val budget = maxPromptTokens.coerceAtLeast(1)

        val prefixTokens = tokenCounter(input.promptPrefix)
        val unitTokens = tokenCounter(input.unitSuffix)
        val cueTokens = tokenCounter(input.trailingCue)

        if (prefixTokens + unitTokens + cueTokens <= budget) {
            return TruncatedPromptInput(
                promptPrefix = input.promptPrefix,
                unitSuffix = input.unitSuffix,
                trailingCue = input.trailingCue,
                wasTruncated = false,
            )
        }

        // Case 1: Prefix + trailing cue fit; truncate only unitSuffix.
        val fixedTokens = prefixTokens + cueTokens
        if (fixedTokens <= budget && input.unitSuffix.isNotEmpty()) {
            val remainingForUnit = budget - fixedTokens
            val truncatedUnit = truncateTextToTokenBudget(
                text = input.unitSuffix,
                maxTokens = remainingForUnit,
                appendEllipsis = true,
                tokenCounter = tokenCounter,
            )
            return TruncatedPromptInput(
                promptPrefix = input.promptPrefix,
                unitSuffix = truncatedUnit,
                trailingCue = input.trailingCue,
                wasTruncated = true,
            )
        }

        // Case 2: Prefix + trailing cue alone exceed budget; drop unitSuffix and preserve cue if possible.
        if (cueTokens < budget) {
            val remainingForPrefix = budget - cueTokens
            val truncatedPrefix = truncateTextToTokenBudget(
                text = input.promptPrefix,
                maxTokens = remainingForPrefix,
                appendEllipsis = false,
                tokenCounter = tokenCounter,
            )
            return TruncatedPromptInput(
                promptPrefix = truncatedPrefix,
                unitSuffix = "",
                trailingCue = input.trailingCue,
                wasTruncated = true,
            )
        }

        // Case 3: Even trailing cue exceeds budget; truncate full prompt prefix safely.
        val fallbackPrefix = truncateTextToTokenBudget(
            text = input.promptPrefix.ifEmpty { input.trailingCue },
            maxTokens = budget,
            appendEllipsis = false,
            tokenCounter = tokenCounter,
        )
        return TruncatedPromptInput(
            promptPrefix = fallbackPrefix,
            unitSuffix = "",
            trailingCue = "",
            wasTruncated = true,
        )
    }

    /**
     * Shortens only the Content Unit text, for a prompt whose other parts must stay complete. Null if they
     * leave no room for the text. [countPromptTokens] counts a whole prompt, because characters on both sides
     * of a join between parts can become one token.
     */
    fun truncateUnitText(
        input: LocalLlmPromptInput,
        maxPromptTokens: Int,
        countPromptTokens: (String) -> Int,
    ): TruncatedPromptInput? {
        val wasTruncated = countPromptTokens(input.fullPrompt) > maxPromptTokens
        val unitText = if (wasTruncated) {
            truncateTextToTokenBudget(
                text = input.unitSuffix,
                maxTokens = maxPromptTokens,
                appendEllipsis = true,
                tokenCounter = { countPromptTokens(input.promptPrefix + it + input.trailingCue) },
            )
        } else {
            input.unitSuffix
        }
        if (wasTruncated && unitText.removeSuffix(ELLIPSIS).isEmpty()) return null
        return TruncatedPromptInput(input.promptPrefix, unitText, input.trailingCue, wasTruncated)
    }

    private fun truncateTextToTokenBudget(
        text: String,
        maxTokens: Int,
        appendEllipsis: Boolean,
        tokenCounter: (String) -> Int,
    ): String {
        if (maxTokens <= 0 || text.isEmpty()) return ""
        if (tokenCounter(text) <= maxTokens) return text

        val suffix = if (appendEllipsis && tokenCounter(ELLIPSIS) < maxTokens) ELLIPSIS else ""

        var low = 0
        var high = text.length
        var best = ""

        while (low <= high) {
            val mid = (low + high) ushr 1
            val safeMid = adjustEndIndexForSurrogatePair(text, mid)
            val candidate = text.substring(0, safeMid) + suffix
            if (tokenCounter(candidate) <= maxTokens) {
                best = candidate
                low = mid + 1
            } else {
                high = mid - 1
            }
        }

        return best
    }

    private fun adjustEndIndexForSurrogatePair(text: String, endIndex: Int): Int {
        if (endIndex <= 0 || endIndex >= text.length) return endIndex.coerceIn(0, text.length)
        return if (Character.isHighSurrogate(text[endIndex - 1])) {
            endIndex - 1
        } else {
            endIndex
        }
    }
}
