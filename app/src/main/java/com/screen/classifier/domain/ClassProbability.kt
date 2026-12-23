package com.screen.classifier.domain

/**
 * How probable a decision model found one class of the Classification Prompt. The label and code are
 * those the class had when the unit was classified, so they do not change when the prompt is edited.
 *
 * A prediction holds one for each class, in the researcher's order, or none at all: generative models
 * give no probabilities.
 */
data class ClassProbability(
    val label: String,
    val code: String,
    val probability: Float,
)

/** The probability of the class with this output code, or null when there is none. */
fun List<ClassProbability>.forCode(code: String?): Float? = firstOrNull { it.code == code }?.probability
