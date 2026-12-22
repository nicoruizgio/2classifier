package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft

data class RenderedClassificationPrompt(
    val sharedPrefix: String,
    val unitBody: String,
    val trailingCue: String,
) {
    val unitSuffix: String
        get() = unitBody + trailingCue

    val fullPrompt: String
        get() = sharedPrefix + unitBody + trailingCue

    fun toPromptInput(): LocalLlmPromptInput = LocalLlmPromptInput(
        promptPrefix = sharedPrefix,
        unitSuffix = unitBody,
        trailingCue = trailingCue,
    )
}

object ClassificationPromptRenderer {

    const val TEXT_PLACEHOLDER = "{{text}}"
    const val DEFAULT_PREVIEW_SAMPLE_TEXT = "Example Instagram post text to classify."

    private const val IM_START_SYSTEM = "<|im_start|>system\n"
    private const val IM_END_TO_USER = "<|im_end|>\n<|im_start|>user\n"
    private const val IM_END_TO_ASSISTANT_NO_THINK =
        "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"

    fun render(
        prompt: ClassificationPrompt,
        contentUnitText: String,
    ): RenderedClassificationPrompt = render(
        instructions = prompt.instructions,
        classes = prompt.classes,
        contentUnitText = contentUnitText,
    )

    fun render(
        draft: ClassificationPromptDraft,
        contentUnitText: String,
    ): RenderedClassificationPrompt = render(
        instructions = draft.instructions,
        classes = draft.classes,
        contentUnitText = contentUnitText,
    )

    fun render(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
    ): RenderedClassificationPrompt {
        val trimmedInstructions = instructions.trim()
        val outputCodeBlock = buildOutputCodeBlock(classes)
        val placeholderIndex = trimmedInstructions.indexOf(TEXT_PLACEHOLDER)

        return if (placeholderIndex >= 0) {
            val beforeFirstPlaceholder = trimmedInstructions.substring(0, placeholderIndex)
            val fromFirstPlaceholder = trimmedInstructions.substring(placeholderIndex)
            val substitutedRemainder = fromFirstPlaceholder.replace(TEXT_PLACEHOLDER, contentUnitText)

            val sharedPrefix = buildString {
                append(IM_START_SYSTEM)
                append(outputCodeBlock)
                append(IM_END_TO_USER)
                append(beforeFirstPlaceholder)
            }
            RenderedClassificationPrompt(
                sharedPrefix = sharedPrefix,
                unitBody = substitutedRemainder,
                trailingCue = IM_END_TO_ASSISTANT_NO_THINK,
            )
        } else {
            val sharedPrefix = buildString {
                append(IM_START_SYSTEM)
                if (trimmedInstructions.isNotEmpty()) {
                    append(trimmedInstructions)
                    append("\n\n")
                }
                append(outputCodeBlock)
                append(IM_END_TO_USER)
                append("Text to classify:\n<<<\n")
            }
            RenderedClassificationPrompt(
                sharedPrefix = sharedPrefix,
                unitBody = contentUnitText,
                trailingCue = "\n>>>$IM_END_TO_ASSISTANT_NO_THINK",
            )
        }
    }

    fun renderPreview(
        prompt: ClassificationPrompt,
        sampleText: String = DEFAULT_PREVIEW_SAMPLE_TEXT,
    ): RenderedClassificationPrompt = render(prompt, sampleText)

    fun renderPreview(
        draft: ClassificationPromptDraft,
        sampleText: String = DEFAULT_PREVIEW_SAMPLE_TEXT,
    ): RenderedClassificationPrompt = render(draft, sampleText)

    private fun buildOutputCodeBlock(classes: List<ClassificationPromptClass>): String = buildString {
        append("Output codes:\n")
        classes.forEach { entry ->
            val label = entry.label.trim()
            val code = entry.code.trim()
            if (label.isNotEmpty() || code.isNotEmpty()) {
                append("- ")
                append(label)
                append(" -> ")
                append(code)
                append('\n')
            }
        }
        append("Respond with only the matching output code.")
    }
}
