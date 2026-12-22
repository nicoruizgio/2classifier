package com.screen.classifier.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassificationPromptTest {

    @Test
    fun acceptsValidBinaryPromptWithNegativeClassAndTrimsFields() {
        val draft = ClassificationPromptDraft(
            name = "  Political Classifier  ",
            instructions = "  Decide if this Instagram post is political.  ",
            classes = listOf(
                ClassificationPromptClass(label = " political ", code = " 1 "),
                ClassificationPromptClass(label = " non-political ", code = " 2 "),
            ),
            negativeClassLabel = " non-political ",
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Valid)
        val normalized = (result as ClassificationPromptValidationResult.Valid).draft
        assertEquals("Political Classifier", normalized.name)
        assertEquals("Decide if this Instagram post is political.", normalized.instructions)
        assertEquals(
            listOf(
                ClassificationPromptClass(label = "political", code = "1"),
                ClassificationPromptClass(label = "non-political", code = "2"),
            ),
            normalized.classes,
        )
        assertEquals("non-political", normalized.negativeClassLabel)
    }

    @Test
    fun acceptsValidMultiClassPromptWithBlankNegativeClassNormalizedToNull() {
        val draft = ClassificationPromptDraft(
            name = "Topic Coding",
            instructions = "Classify the topic.",
            classes = listOf(
                ClassificationPromptClass(label = "political", code = "A"),
                ClassificationPromptClass(label = "commercial", code = "B"),
                ClassificationPromptClass(label = "personal", code = "C"),
            ),
            negativeClassLabel = "   ",
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Valid)
        val normalized = (result as ClassificationPromptValidationResult.Valid).draft
        assertNull(normalized.negativeClassLabel)
    }

    @Test
    fun rejectsBlankNameOrInstructions() {
        val draft = ClassificationPromptDraft(
            name = "   ",
            instructions = "",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("name", ignoreCase = true) })
        assertTrue(errors.any { it.contains("instructions", ignoreCase = true) })
    }

    @Test
    fun rejectsFewerThanTwoClasses() {
        val draft = ClassificationPromptDraft(
            name = "Single class",
            instructions = "Classify.",
            classes = listOf(ClassificationPromptClass("political", "1")),
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("at least 2", ignoreCase = true) })
    }

    @Test
    fun rejectsDuplicateCodesCaseInsensitively() {
        val draft = ClassificationPromptDraft(
            name = "Duplicate code",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "Yes"),
                ClassificationPromptClass("non-political", "yes"),
            ),
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("duplicate", ignoreCase = true) && it.contains("code", ignoreCase = true) })
    }

    @Test
    fun rejectsDuplicateLabelsCaseInsensitively() {
        val draft = ClassificationPromptDraft(
            name = "Duplicate label",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("Political", "1"),
                ClassificationPromptClass("political", "2"),
            ),
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("duplicate", ignoreCase = true) && it.contains("label", ignoreCase = true) })
    }

    @Test
    fun rejectsEmptyLabelOrEmptyCode() {
        val draft = ClassificationPromptDraft(
            name = "Blank entries",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("  ", "1"),
                ClassificationPromptClass("non-political", "  "),
            ),
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("label", ignoreCase = true) })
        assertTrue(errors.any { it.contains("code", ignoreCase = true) })
    }

    @Test
    fun rejectsNegativeClassLabelNotPresentInClassList() {
        val draft = ClassificationPromptDraft(
            name = "Bad negative class",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
            negativeClassLabel = "other",
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Invalid)
        val errors = (result as ClassificationPromptValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("negative", ignoreCase = true) })
    }

    @Test
    fun resolvesNegativeClassLabelToCanonicalLabelFromClassList() {
        val draft = ClassificationPromptDraft(
            name = "Case negative",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("Political", "1"),
                ClassificationPromptClass("Non-Political", "2"),
            ),
            negativeClassLabel = "non-political",
        )

        val result = ClassificationPromptValidator.validate(draft)

        assertTrue(result is ClassificationPromptValidationResult.Valid)
        val normalized = (result as ClassificationPromptValidationResult.Valid).draft
        assertEquals("Non-Political", normalized.negativeClassLabel)
    }
}
