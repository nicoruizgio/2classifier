package com.screen.classifier.data.local

import com.screen.classifier.domain.ClassProbability

/**
 * Stores the class probabilities of one prediction in a column, in the order of the classes. Each record
 * holds the label and code as well, so it can be read without the Classification Prompt.
 *
 * No probabilities are stored as null.
 */
internal object ClassProbabilityListCodec {
    private const val RECORD_DELIMITER = "\u001E"
    private const val FIELD_DELIMITER = "\u001F"

    fun encode(probabilities: List<ClassProbability>): String? =
        probabilities.takeIf { it.isNotEmpty() }?.joinToString(RECORD_DELIMITER) { entry ->
            listOf(entry.label.withoutDelimiters(), entry.code.withoutDelimiters(), entry.probability.toString())
                .joinToString(FIELD_DELIMITER)
        }

    fun decode(encoded: String?): List<ClassProbability> =
        encoded?.split(RECORD_DELIMITER).orEmpty().map { record ->
            val (label, code, probability) = record.split(FIELD_DELIMITER)
            ClassProbability(label = label, code = code, probability = probability.toFloat())
        }

    private fun String.withoutDelimiters(): String =
        replace(RECORD_DELIMITER, " ").replace(FIELD_DELIMITER, " ")
}
