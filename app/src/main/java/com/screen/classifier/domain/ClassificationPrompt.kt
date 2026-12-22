package com.screen.classifier.domain

import java.util.Locale

data class ClassificationPromptClass(
    val label: String,
    val code: String,
)

data class ClassificationPromptDraft(
    val name: String,
    val instructions: String,
    val classes: List<ClassificationPromptClass>,
    val negativeClassLabel: String? = null,
)

data class ClassificationPrompt(
    val id: Long = 0,
    val name: String,
    val instructions: String,
    val classes: List<ClassificationPromptClass>,
    val negativeClassLabel: String? = null,
    val createdAtMillis: Long = 0,
    val updatedAtMillis: Long = 0,
) {
    val candidateLabels: List<String>
        get() = classes.map { it.label }

    fun toDraft(): ClassificationPromptDraft = ClassificationPromptDraft(
        name = name,
        instructions = instructions,
        classes = classes,
        negativeClassLabel = negativeClassLabel,
    )
}

sealed interface ClassificationPromptValidationResult {
    data class Valid(val draft: ClassificationPromptDraft) : ClassificationPromptValidationResult
    data class Invalid(val errors: List<String>) : ClassificationPromptValidationResult
}

object ClassificationPromptValidator {

    const val MIN_CLASS_COUNT = 2

    fun validate(draft: ClassificationPromptDraft): ClassificationPromptValidationResult {
        val errors = mutableListOf<String>()

        val normalizedName = draft.name.trim()
        if (normalizedName.isEmpty()) {
            errors += "Prompt name is required."
        }

        val normalizedInstructions = draft.instructions.trim()
        if (normalizedInstructions.isEmpty()) {
            errors += "Prompt instructions are required."
        }

        if (draft.classes.size < MIN_CLASS_COUNT) {
            errors += "A Classification Prompt requires at least $MIN_CLASS_COUNT classes."
        }

        val normalizedClasses = mutableListOf<ClassificationPromptClass>()
        val seenLabelsLower = linkedMapOf<String, String>()
        val seenCodesLower = mutableSetOf<String>()

        draft.classes.forEachIndexed { index, entry ->
            val label = entry.label.trim()
            val code = entry.code.trim()
            val rowNumber = index + 1

            if (label.isEmpty()) {
                errors += "Class #$rowNumber label cannot be blank."
            } else {
                val lowerLabel = label.lowercase(Locale.ROOT)
                if (lowerLabel in seenLabelsLower) {
                    errors += "Duplicate class label: '$label'."
                } else {
                    seenLabelsLower[lowerLabel] = label
                }
            }

            if (code.isEmpty()) {
                errors += "Class #$rowNumber output code cannot be blank."
            } else {
                val lowerCode = code.lowercase(Locale.ROOT)
                if (!seenCodesLower.add(lowerCode)) {
                    errors += "Duplicate output code: '$code'."
                }
            }

            if (label.isNotEmpty() && code.isNotEmpty()) {
                normalizedClasses += ClassificationPromptClass(label = label, code = code)
            }
        }

        val rawNegative = draft.negativeClassLabel?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedNegative = if (rawNegative == null) {
            null
        } else {
            val match = seenLabelsLower[rawNegative.lowercase(Locale.ROOT)]
            if (match == null) {
                errors += "Negative class '$rawNegative' must match one of the defined class labels."
                null
            } else {
                match
            }
        }

        return if (errors.isEmpty()) {
            ClassificationPromptValidationResult.Valid(
                ClassificationPromptDraft(
                    name = normalizedName,
                    instructions = normalizedInstructions,
                    classes = normalizedClasses,
                    negativeClassLabel = resolvedNegative,
                ),
            )
        } else {
            ClassificationPromptValidationResult.Invalid(errors)
        }
    }

    fun requireValid(draft: ClassificationPromptDraft): ClassificationPromptDraft =
        when (val result = validate(draft)) {
            is ClassificationPromptValidationResult.Valid -> result.draft
            is ClassificationPromptValidationResult.Invalid -> {
                throw IllegalArgumentException(result.errors.joinToString(" "))
            }
        }
}
