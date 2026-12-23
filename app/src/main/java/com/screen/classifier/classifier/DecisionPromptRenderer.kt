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
 *
 * Text from outside cannot end the text part or answer the question: the model's control markers in it are
 * broken with a zero-width space, so the model reads them as plain text.
 */
object DecisionPromptRenderer {

    /** Each option is shown as one letter. */
    private const val MAX_CLASSES = 26

    private const val HEAD = "<|startoftext|><|im_start|>user\n"
    private const val TEXT_REFERENCE = "the text above"

    /**
     * The first character of each marker that d1-2B reads as one special token: all of the control and
     * user-defined tokens in its model file. The reference breaks only `<|name|>` and `<image>`, but a Content Unit
     * must not be able to write the others either, such as the `<think>` that the prompt itself uses.
     */
    private val MARKER_START = Regex(
        "<(?=\\|[A-Za-z0-9_]+\\|>|image>|/?(?:think|tools|tool_call|tool_response|additional_tools)>" +
            "|(?:function|parameter)=|/(?:function|parameter)>)",
    )
    private const val BROKEN_MARKER_START = "<\u200B"

    /** Why no text can be classified with [classes], or null if it can. */
    fun findProblem(classes: List<ClassificationPromptClass>): String? =
        "A decision model can choose between at most $MAX_CLASSES classes, not ${classes.size}."
            .takeIf { classes.size > MAX_CLASSES }

    fun render(
        instructions: String,
        classes: List<ClassificationPromptClass>,
        contentUnitText: String,
    ): RenderedDecisionPrompt {
        findProblem(classes)?.let { throw IllegalArgumentException(it) }
        val labels = classes.map { it.label.trim() }
        val options = if (labels.all(::isLetter)) labels else List(labels.size) { ('A' + it).toString() }
        val question = breakMarkers(
            instructions.trim().replace(ClassificationPromptRenderer.TEXT_PLACEHOLDER, TEXT_REFERENCE),
        )
        val optionLines = options.zip(labels) { option, label -> "$option ${breakMarkers(label).replace('_', ' ')}" }

        return RenderedDecisionPrompt(
            input = LocalLlmPromptInput(
                promptPrefix = HEAD,
                unitSuffix = breakMarkers(contentUnitText),
                trailingCue = "\n\n\nQUESTION:\n$question" +
                    "\n\nOptions:\n${optionLines.joinToString("\n")}" +
                    "\n\nReply with the option code only.<|im_end|>\n<|im_start|>assistant\n<think></think>",
            ),
            options = options,
        )
    }

    private fun breakMarkers(text: String): String = text.replace(MARKER_START, BROKEN_MARKER_START)

    /** ASCII only, as each option must be one token. */
    private fun isLetter(label: String): Boolean = label.length == 1 && label[0].let { it in 'a'..'z' || it in 'A'..'Z' }
}
