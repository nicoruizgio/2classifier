package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPromptClass

/** A Classification Prompt as one d1 question. [options] are the codes of the classes, in their order. */
data class RenderedDecisionPrompt(
    val input: LocalLlmPromptInput,
    val options: List<String>,
)

/**
 * Writes a Classification Prompt the way d1-2B was trained to read a `choice` question. This follows the
 * `systemone` template stored in the model file, where the text comes before the question.
 *
 * The model reads the class labels. It never sees the output codes.
 */
object DecisionPromptRenderer {

    /** Each option is shown as one letter. */
    private const val MAX_CLASSES = 26

    private const val HEAD = "<|startoftext|><|im_start|>user\n"
    private const val TEXT_REFERENCE = "the text above"

    fun render(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
    ): RenderedDecisionPrompt {
        require(classes.size <= MAX_CLASSES) {
            "A decision model can choose between at most $MAX_CLASSES classes, not ${classes.size}."
        }
        val options = List(classes.size) { index -> ('A' + index).toString() }
        val question = instructions.trim().replace(ClassificationPromptRenderer.TEXT_PLACEHOLDER, TEXT_REFERENCE)
        val optionLines = classes.zip(options) { entry, option -> "$option ${entry.label.trim().replace('_', ' ')}" }

        return RenderedDecisionPrompt(
            input = LocalLlmPromptInput(
                promptPrefix = HEAD,
                unitSuffix = contentUnitText,
                trailingCue = "\n\n\nQUESTION:\n$question" +
                    "\n\nOptions:\n${optionLines.joinToString("\n")}" +
                    "\n\nReply with the option code only.<|im_end|>\n<|im_start|>assistant\n<think></think>",
            ),
            options = options,
        )
    }
}
