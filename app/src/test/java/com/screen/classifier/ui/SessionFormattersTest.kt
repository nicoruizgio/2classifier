package com.screen.classifier.ui

import com.screen.classifier.domain.ClassProbability
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionFormattersTest {

    @Test
    fun predictionShowsTheProbabilityOfThePredictedClass() {
        val probabilities = listOf(
            ClassProbability("sports", "s", 0.07f),
            ClassProbability("political", "1", 0.93f),
        )

        assertEquals("political (code: 1) · 0.93", SessionFormatters.formatPrediction("political", "1", probabilities))
    }

    @Test
    fun predictionWithoutProbabilitiesShowsNone() {
        assertEquals("political (code: 1)", SessionFormatters.formatPrediction("political", "1", emptyList()))
        assertEquals("political", SessionFormatters.formatPrediction("political", null, emptyList()))
    }
}
