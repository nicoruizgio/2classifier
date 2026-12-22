package com.screen.classifier.evaluation

import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.DiscretePredictedGroundTruthUnit
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationLlmPrediction
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.EvaluationRun
import com.screen.classifier.domain.EvaluationUnit
import com.screen.classifier.domain.LlmParseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscreteEvaluationMetricsTest {

    @Test
    fun binaryLlmWithNegativeClassAlignsLegacyEmptyGroundTruthWithoutRelabeling() {
        // Legacy binary dataset: positives have ["political"], explicit negatives have [] (isLabeled = true).
        // Prompt designates "non-political" as negativeClassLabel.
        val units = listOf(
            DiscretePredictedGroundTruthUnit(
                unitId = 1,
                rowIndex = 0,
                text = "Parliament passes new tax law",
                groundTruthLabels = listOf("political"),
                predictedCode = "1",
                predictedLabel = "political",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 2,
                rowIndex = 1,
                text = "Election debate tonight",
                groundTruthLabels = listOf("political"),
                predictedCode = "2",
                predictedLabel = "non-political",
                rawOutput = "2",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 3,
                rowIndex = 2,
                text = "Pasta recipe with basil",
                groundTruthLabels = emptyList(), // legacy explicit negative -> aligned to "non-political"
                predictedCode = "2",
                predictedLabel = "non-political",
                rawOutput = "2",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 4,
                rowIndex = 3,
                text = "City marathon road closures",
                groundTruthLabels = emptyList(), // legacy explicit negative -> aligned to "non-political"
                predictedCode = "1",
                predictedLabel = "political",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
            ),
        )

        val result = EvaluationMetricsCalculator.evaluateDiscreteUnits(
            candidateLabels = listOf("political", "non-political"),
            units = units,
            negativeClassLabel = "non-political",
        )

        assertTrue(result.summary.isDiscrete)
        assertEquals(4, result.summary.evaluatedUnitCount)
        assertEquals(0, result.summary.invalidOutputCount)
        assertEquals(0, result.summary.inferenceErrorCount)
        assertEquals(0, result.summary.totalInvalidCount)

        // political: TP=1 (u1), FP=1 (u4), TN=1 (u3), FN=1 (u2) -> P=0.5, R=0.5, F1=0.5, support=2, pred=2
        val pol = result.summary.perLabel.first { it.label == "political" }
        assertEquals(1, pol.tp)
        assertEquals(1, pol.fp)
        assertEquals(1, pol.tn)
        assertEquals(1, pol.fn)
        assertEquals(2, pol.support)
        assertEquals(2, pol.predictedPositiveCount)
        assertEquals(0.5, pol.precision, 1e-6)
        assertEquals(0.5, pol.recall, 1e-6)
        assertEquals(0.5, pol.f1, 1e-6)

        // non-political: TP=1 (u3), FP=1 (u2), TN=1 (u1), FN=1 (u4) -> P=0.5, R=0.5, F1=0.5, support=2, pred=2
        val nonPol = result.summary.perLabel.first { it.label == "non-political" }
        assertEquals(1, nonPol.tp)
        assertEquals(1, nonPol.fp)
        assertEquals(1, nonPol.tn)
        assertEquals(1, nonPol.fn)
        assertEquals(2, nonPol.support)
        assertEquals(2, nonPol.predictedPositiveCount)
        assertEquals(0.5, nonPol.precision, 1e-6)
        assertEquals(0.5, nonPol.recall, 1e-6)
        assertEquals(0.5, nonPol.f1, 1e-6)

        assertEquals(0.5, result.summary.macroF1, 1e-6)
        assertEquals(0.5, result.summary.microF1, 1e-6)

        // Effective ground truth on u3 was aligned to ["non-political"] for outcome evaluation
        val u3Outcome = result.unitOutcomes.first { it.unitId == 3L }
        assertEquals(ConfusionOutcome.TRUE_POSITIVE, u3Outcome.outcomesByLabel["non-political"])
        assertEquals(ConfusionOutcome.TRUE_NEGATIVE, u3Outcome.outcomesByLabel["political"])
        assertEquals("2", u3Outcome.predictedCode)
        assertEquals("2", u3Outcome.rawOutput)
        assertEquals(LlmParseStatus.VALID, u3Outcome.parseStatus)
    }

    @Test
    fun computesMultiClassDiscreteMetricsAndSurfacesInvalidAndInferenceErrorsSeparately() {
        val units = listOf(
            DiscretePredictedGroundTruthUnit(
                unitId = 1,
                rowIndex = 0,
                text = "Senate votes on healthcare",
                groundTruthLabels = listOf("political"),
                predictedCode = "1",
                predictedLabel = "political",
                rawOutput = "1",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 2,
                rowIndex = 1,
                text = "Flash sale 50% off sneakers",
                groundTruthLabels = listOf("commercial"),
                predictedCode = "3",
                predictedLabel = "personal",
                rawOutput = "3",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 3,
                rowIndex = 2,
                text = "Weekend hike with friends",
                groundTruthLabels = listOf("personal"),
                predictedCode = "3",
                predictedLabel = "personal",
                rawOutput = "3",
                parseStatus = LlmParseStatus.VALID,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 4,
                rowIndex = 3,
                text = "Ambiguous sponsored ad",
                groundTruthLabels = listOf("commercial"),
                predictedCode = null,
                predictedLabel = null,
                rawOutput = "maybe commercial?",
                parseStatus = LlmParseStatus.INVALID_OUTPUT,
            ),
            DiscretePredictedGroundTruthUnit(
                unitId = 5,
                rowIndex = 4,
                text = "Very long post",
                groundTruthLabels = listOf("political"),
                predictedCode = null,
                predictedLabel = null,
                rawOutput = "native error: OOM",
                parseStatus = LlmParseStatus.INFERENCE_ERROR,
            ),
        )

        val result = EvaluationMetricsCalculator.evaluateDiscreteUnits(
            candidateLabels = listOf("political", "commercial", "personal"),
            units = units,
            negativeClassLabel = null,
        )

        // Only the 3 VALID units are counted in confusion metrics; invalid/error are accounted separately
        assertEquals(3, result.summary.evaluatedUnitCount)
        assertEquals(1, result.summary.invalidOutputCount)
        assertEquals(1, result.summary.inferenceErrorCount)
        assertEquals(2, result.summary.totalInvalidCount)

        val political = result.summary.perLabel.first { it.label == "political" }
        assertEquals(1, political.tp)
        assertEquals(0, political.fp)
        assertEquals(2, political.tn)
        assertEquals(0, political.fn)
        assertEquals(1.0, political.precision, 1e-6)
        assertEquals(1.0, political.recall, 1e-6)
        assertEquals(1.0, political.f1, 1e-6)

        val commercial = result.summary.perLabel.first { it.label == "commercial" }
        assertEquals(0, commercial.tp)
        assertEquals(0, commercial.fp)
        assertEquals(2, commercial.tn)
        assertEquals(1, commercial.fn)
        assertEquals(0.0, commercial.precision, 1e-6)
        assertEquals(0.0, commercial.recall, 1e-6)
        assertEquals(0.0, commercial.f1, 1e-6)

        val personal = result.summary.perLabel.first { it.label == "personal" }
        assertEquals(1, personal.tp)
        assertEquals(1, personal.fp)
        assertEquals(1, personal.tn)
        assertEquals(0, personal.fn)
        assertEquals(0.5, personal.precision, 1e-6)
        assertEquals(1.0, personal.recall, 1e-6)
        assertEquals(2.0 / 3.0, personal.f1, 1e-6)

        // Micro: TP=2, FP=1, TN=5, FN=1 -> P=2/3, R=2/3, F1=2/3
        assertEquals(2, result.summary.microTp)
        assertEquals(1, result.summary.microFp)
        assertEquals(5, result.summary.microTn)
        assertEquals(1, result.summary.microFn)
        assertEquals(2.0 / 3.0, result.summary.microPrecision, 1e-6)
        assertEquals(2.0 / 3.0, result.summary.microRecall, 1e-6)
        assertEquals(2.0 / 3.0, result.summary.microF1, 1e-6)

        // Macro: P=(1+0+0.5)/3=0.5, R=(1+0+1)/3=2/3, F1=(1+0+2/3)/3=5/9
        assertEquals(0.5, result.summary.macroPrecision, 1e-6)
        assertEquals(2.0 / 3.0, result.summary.macroRecall, 1e-6)
        assertEquals(5.0 / 9.0, result.summary.macroF1, 1e-6)

        // Invalid & inference error units are retained in drill-down bucket
        val invalidBucket = EvaluationMetricsCalculator.filterInvalidDrillDown(result.unitOutcomes)
        assertEquals(2, invalidBucket.size)
        assertEquals(setOf(4L, 5L), invalidBucket.map { it.unitId }.toSet())

        // Search inside invalid drill-down matches rawOutput
        val searchedInvalid = EvaluationMetricsCalculator.filterInvalidDrillDown(
            result.unitOutcomes,
            searchQuery = "OOM",
        )
        assertEquals(listOf(5L), searchedInvalid.map { it.unitId })
    }

    @Test
    fun evaluateLlmRunExcludesUnlabeledUnitsAndHandlesAllInvalidWithoutNaN() {
        val run = EvaluationRun(
            id = 10L,
            datasetId = 1L,
            backendType = ClassifierBackendType.LOCAL_LLM,
            modelName = "Qwen3-1.7B.gguf",
            promptName = "Binary",
            promptClasses = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
            negativeClassLabel = "non-political",
            status = EvaluationClassificationStatus.COMPLETED,
        )
        val units = listOf(
            EvaluationUnit(1L, 1L, 0, "Labeled unit", listOf("political"), isLabeled = true),
            EvaluationUnit(2L, 1L, 1, "Unlabeled unit", emptyList(), isLabeled = false),
        )
        val predictions = listOf(
            EvaluationLlmPrediction(1L, 10L, 1L, 1L, null, null, "gibberish", LlmParseStatus.INVALID_OUTPUT, 1000L),
            EvaluationLlmPrediction(2L, 10L, 1L, 2L, "1", "political", "1", LlmParseStatus.VALID, 1001L),
        )

        val result = EvaluationMetricsCalculator.evaluateLlmRun(run, units, predictions)
        assertEquals(0, result.summary.evaluatedUnitCount)
        assertEquals(1, result.summary.invalidOutputCount)
        assertEquals(1, result.unitOutcomes.size)
        assertEquals(1L, result.unitOutcomes.single().unitId)
        assertFalse(result.summary.macroF1.isNaN())
        assertFalse(result.summary.microF1.isNaN())
    }
}
