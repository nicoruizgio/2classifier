package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassificationPromptRendererTest {

    private val binaryClasses = listOf(
        ClassificationPromptClass(label = "political", code = "1"),
        ClassificationPromptClass(label = "non-political", code = "2"),
    )

    @Test
    fun rendersPromptWithoutPlaceholderInQwen3NoThinkFormatWithReusablePrefix() {
        val prompt = ClassificationPrompt(
            id = 1L,
            name = "Political",
            instructions = "Determine whether this Instagram post discusses politics.",
            classes = binaryClasses,
            negativeClassLabel = "non-political",
        )

        val renderedA = ClassificationPromptRenderer.render(prompt, "Senate passes new climate bill.")
        val renderedB = ClassificationPromptRenderer.render(prompt, "Homemade pasta recipe for dinner.")

        // Prefix + suffix reconstructs the exact full prompt
        assertEquals(renderedA.fullPrompt, renderedA.sharedPrefix + renderedA.unitSuffix)
        assertEquals(renderedB.fullPrompt, renderedB.sharedPrefix + renderedB.unitSuffix)

        // Shared prefix is byte-for-byte identical across units for KV-cache reuse
        assertEquals(renderedA.sharedPrefix, renderedB.sharedPrefix)
        assertFalse(renderedA.sharedPrefix.contains("Senate passes"))
        assertTrue(renderedA.unitSuffix.contains("Senate passes new climate bill."))
        assertTrue(renderedB.unitSuffix.contains("Homemade pasta recipe for dinner."))

        // Includes task instructions and concise label -> code mapping
        assertTrue(renderedA.sharedPrefix.contains("Determine whether this Instagram post discusses politics."))
        assertTrue(renderedA.sharedPrefix.contains("political -> 1"))
        assertTrue(renderedA.sharedPrefix.contains("non-political -> 2"))

        // Qwen3 ChatML structure with thinking disabled
        assertTrue(renderedA.fullPrompt.startsWith("<|im_start|>system\n"))
        assertTrue(renderedA.fullPrompt.contains("<|im_end|>\n<|im_start|>user\n"))
        assertTrue(
            renderedA.fullPrompt.endsWith(
                "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            ),
        )
    }

    @Test
    fun substitutesTextPlaceholderInPlaceAndKeepsPrefixReusable() {
        val prompt = ClassificationPrompt(
            id = 2L,
            name = "Custom Placement",
            instructions = "Analyze the following caption:\n{{text}}\nSelect the single best code.",
            classes = binaryClasses,
        )

        val renderedA = ClassificationPromptRenderer.render(prompt, "Vote on Tuesday!")
        val renderedB = ClassificationPromptRenderer.render(prompt, "Beach sunset photo.")

        assertEquals(renderedA.fullPrompt, renderedA.sharedPrefix + renderedA.unitSuffix)
        assertEquals(renderedA.sharedPrefix, renderedB.sharedPrefix)
        assertFalse(renderedA.fullPrompt.contains("{{text}}"))
        assertTrue(
            renderedA.fullPrompt.contains(
                "Analyze the following caption:\nVote on Tuesday!\nSelect the single best code.",
            ),
        )
        assertTrue(renderedA.sharedPrefix.contains("political -> 1"))
        assertTrue(renderedA.sharedPrefix.contains("non-political -> 2"))
        assertTrue(
            renderedA.fullPrompt.endsWith(
                "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            ),
        )
    }

    @Test
    fun substitutesAllOccurrencesWhenPlaceholderAppearsMultipleTimes() {
        val draft = ClassificationPromptDraft(
            name = "Repeated placeholder",
            instructions = "Post: {{text}}\nRepeat: {{text}}",
            classes = binaryClasses,
        )

        val rendered = ClassificationPromptRenderer.render(draft, "Breaking news")

        assertEquals(rendered.fullPrompt, rendered.sharedPrefix + rendered.unitSuffix)
        assertFalse(rendered.fullPrompt.contains("{{text}}"))
        assertTrue(rendered.fullPrompt.contains("Post: Breaking news\nRepeat: Breaking news"))
    }

    @Test
    fun previewUsesExactSameRendererWithDefaultOrCustomSampleText() {
        val prompt = ClassificationPrompt(
            id = 3L,
            name = "Preview test",
            instructions = "Classify the post.",
            classes = binaryClasses,
        )

        val defaultPreview = ClassificationPromptRenderer.renderPreview(prompt)
        assertEquals(
            ClassificationPromptRenderer.render(
                prompt,
                ClassificationPromptRenderer.DEFAULT_PREVIEW_SAMPLE_TEXT,
            ),
            defaultPreview,
        )

        val customPreview = ClassificationPromptRenderer.renderPreview(
            prompt.toDraft(),
            sampleText = "Custom sample caption",
        )
        assertEquals(
            ClassificationPromptRenderer.render(prompt, "Custom sample caption"),
            customPreview,
        )
    }
}
