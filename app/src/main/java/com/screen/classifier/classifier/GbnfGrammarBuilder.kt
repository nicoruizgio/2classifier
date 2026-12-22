package com.screen.classifier.classifier

import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft

object GbnfGrammarBuilder {

    fun build(prompt: ClassificationPrompt): String =
        buildFromClasses(prompt.classes)

    fun build(draft: ClassificationPromptDraft): String =
        buildFromClasses(draft.classes)

    fun buildFromClasses(classes: List<ClassificationPromptClass>): String =
        buildFromCodes(classes.map { it.code })

    fun buildFromCodes(codes: List<String>): String {
        require(codes.isNotEmpty()) { "At least one output code is required to build a GBNF grammar." }

        val normalizedCodes = codes.map { code ->
            val trimmed = code.trim()
            require(trimmed.isNotEmpty()) { "Output codes cannot be blank when building a GBNF grammar." }
            trimmed
        }.distinct()

        val alternatives = normalizedCodes.joinToString(separator = " | ") { code ->
            "\"${escapeGbnfLiteral(code)}\""
        }
        return "root ::= $alternatives"
    }

    private fun escapeGbnfLiteral(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
