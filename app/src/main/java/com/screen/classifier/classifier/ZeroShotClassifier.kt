package com.screen.classifier.classifier

data class LabelScore(
    val label: String,
    val probability: Float,
)

data class ZeroShotClassificationResult(
    val text: String,
    val hypothesisTemplate: String,
    val scores: List<LabelScore>,
) {
    fun probabilityFor(label: String): Float? =
        scores.firstOrNull { it.label == label }?.probability
}

interface ZeroShotClassifier : AutoCloseable {
    suspend fun classify(
        text: String,
        candidateLabels: List<String>,
        hypothesisTemplate: String = DEFAULT_HYPOTHESIS_TEMPLATE,
    ): ZeroShotClassificationResult

    companion object {
        const val DEFAULT_HYPOTHESIS_TEMPLATE = "This example is {}."
    }
}
