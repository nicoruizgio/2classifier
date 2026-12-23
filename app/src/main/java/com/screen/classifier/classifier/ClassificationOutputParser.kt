package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft

sealed interface ClassificationOutputParseResult {
    val rawOutput: String

    data class Valid(
        val code: String,
        val label: String,
        override val rawOutput: String,
    ) : ClassificationOutputParseResult

    data class InvalidOutput(
        override val rawOutput: String,
    ) : ClassificationOutputParseResult
}

object ClassificationOutputParser {

    fun parse(
        prompt: ClassificationPrompt,
        rawOutput: String,
    ): ClassificationOutputParseResult = parse(prompt.classes, rawOutput)

    fun parse(
        draft: ClassificationPromptDraft,
        rawOutput: String,
    ): ClassificationOutputParseResult = parse(draft.classes, rawOutput)

    fun parse(
        classes: List<ClassificationPromptClass>,
        rawOutput: String,
    ): ClassificationOutputParseResult {
        val candidate = rawOutput.trim()
        if (candidate.isEmpty()) {
            return ClassificationOutputParseResult.InvalidOutput(rawOutput = rawOutput)
        }

        val matched = classes.firstOrNull { entry ->
            entry.code.trim().equals(candidate, ignoreCase = true)
        }

        return if (matched != null) {
            ClassificationOutputParseResult.Valid(
                code = matched.code.trim(),
                label = matched.label.trim(),
                rawOutput = rawOutput,
            )
        } else {
            ClassificationOutputParseResult.InvalidOutput(rawOutput = rawOutput)
        }
    }
}
