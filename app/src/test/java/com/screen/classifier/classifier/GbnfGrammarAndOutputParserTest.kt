package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GbnfGrammarAndOutputParserTest {

    @Test
    fun buildsStrictGbnfGrammarForPromptCodes() {
        val prompt = ClassificationPrompt(
            id = 1L,
            name = "Binary",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
        )

        val grammar = GbnfGrammarBuilder.build(prompt)

        assertEquals("""root ::= "1" | "2"""", grammar)
    }

    @Test
    fun escapesSpecialCharactersInGbnfLiterals() {
        val grammar = GbnfGrammarBuilder.buildFromCodes(
            listOf("""a"b""", """c\d""", "e\tf"),
        )

        assertEquals("""root ::= "a\"b" | "c\\d" | "e\tf"""", grammar)
    }

    @Test
    fun rejectsEmptyOrBlankCodesInGrammarBuilder() {
        assertThrows(IllegalArgumentException::class.java) {
            GbnfGrammarBuilder.buildFromCodes(emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            GbnfGrammarBuilder.buildFromCodes(listOf("1", "   "))
        }
    }

    @Test
    fun parsesExactCaseInsensitiveAndWhitespacePaddedOutputsWhilePreservingRawOutput() {
        val prompt = ClassificationPrompt(
            id = 2L,
            name = "Multi",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "YES"),
                ClassificationPromptClass("non-political", "NO"),
            ),
        )

        val exact = ClassificationOutputParser.parse(prompt, "YES")
        assertEquals(
            ClassificationOutputParseResult.Valid(
                code = "YES",
                label = "political",
                rawOutput = "YES",
            ),
            exact,
        )

        val trimmedAndLower = ClassificationOutputParser.parse(prompt, "  no \n")
        assertEquals(
            ClassificationOutputParseResult.Valid(
                code = "NO",
                label = "non-political",
                rawOutput = "  no \n",
            ),
            trimmedAndLower,
        )
    }

    @Test
    fun returnsInvalidOutputForEmptyOrUnexpectedTextWhilePreservingRawOutput() {
        val prompt = ClassificationPrompt(
            id = 3L,
            name = "Binary",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
        )

        assertEquals(
            ClassificationOutputParseResult.InvalidOutput(rawOutput = ""),
            ClassificationOutputParser.parse(prompt, ""),
        )
        assertEquals(
            ClassificationOutputParseResult.InvalidOutput(rawOutput = "   \n"),
            ClassificationOutputParser.parse(prompt, "   \n"),
        )
        assertEquals(
            ClassificationOutputParseResult.InvalidOutput(rawOutput = "1 because it mentions elections"),
            ClassificationOutputParser.parse(prompt, "1 because it mentions elections"),
        )
        assertEquals(
            ClassificationOutputParseResult.InvalidOutput(rawOutput = "3"),
            ClassificationOutputParser.parse(prompt, "3"),
        )
    }
}
