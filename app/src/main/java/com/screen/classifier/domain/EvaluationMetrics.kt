package com.screen.classifier.domain

import kotlin.math.abs

enum class ConfusionOutcome(val shortCode: String, val displayLabel: String) {
    TRUE_POSITIVE("TP", "True Positive"),
    FALSE_POSITIVE("FP", "False Positive"),
    TRUE_NEGATIVE("TN", "True Negative"),
    FALSE_NEGATIVE("FN", "False Negative"),
}

/**
 * Source-agnostic unit with ground-truth labels and raw probability scores.
 * Shared across Evaluation Datasets and manually labeled Sessions.
 */
data class ScoredGroundTruthUnit(
    val unitId: Long,
    val rowIndex: Int = 0,
    val text: String,
    val groundTruthLabels: List<String>,
    val scoresByLabel: Map<String, Float>,
)

data class LabelEvaluationMetrics(
    val label: String,
    val tp: Int,
    val fp: Int,
    val tn: Int,
    val fn: Int,
    val precision: Double,
    val recall: Double,
    val f1: Double,
) {
    val support: Int get() = tp + fn
    val predictedPositiveCount: Int get() = tp + fp
    val totalEvaluated: Int get() = tp + fp + tn + fn
}

data class EvaluationSummaryMetrics(
    val threshold: Float,
    val evaluatedUnitCount: Int,
    val perLabel: List<LabelEvaluationMetrics>,
    val macroPrecision: Double,
    val macroRecall: Double,
    val macroF1: Double,
    val microTp: Int,
    val microFp: Int,
    val microTn: Int,
    val microFn: Int,
    val microPrecision: Double,
    val microRecall: Double,
    val microF1: Double,
)

data class EvaluationUnitOutcome(
    val unitId: Long,
    val rowIndex: Int,
    val text: String,
    val groundTruthLabels: List<String>,
    val scoresByLabel: Map<String, Float>,
    val predictedLabels: List<String>,
    val outcomesByLabel: Map<String, ConfusionOutcome>,
) {
    val isScored: Boolean get() = scoresByLabel.isNotEmpty()

    fun hasOutcome(outcome: ConfusionOutcome, label: String? = null): Boolean {
        if (label != null) {
            return outcomesByLabel.entries.any { (k, v) ->
                k.equals(label, ignoreCase = true) && v == outcome
            }
        }
        return outcomesByLabel.values.any { it == outcome }
    }
}

data class EvaluationComputationResult(
    val summary: EvaluationSummaryMetrics,
    val unitOutcomes: List<EvaluationUnitOutcome>,
)

/**
 * Pure, deterministic evaluation metrics engine that computes per-label TP/FP/TN/FN,
 * Precision, Recall, F1, macro/micro averages, and per-unit confusion outcomes from
 * stored raw probability scores at any confidence threshold.
 */
object EvaluationMetricsCalculator {

    const val DEFAULT_THRESHOLD = SessionClassificationDefaults.DEFAULT_THRESHOLD

    fun evaluate(
        candidateLabels: List<String>,
        units: List<EvaluationUnit>,
        scores: List<EvaluationScore>,
        threshold: Float = DEFAULT_THRESHOLD,
    ): EvaluationComputationResult {
        val scoresByUnitId = scores.groupBy { it.unitId }
        val scoredUnits = units
            .filter { it.isLabeled }
            .map { unit ->
                val unitScores = scoresByUnitId[unit.id].orEmpty()
                    .associate { it.label to it.probability }
                ScoredGroundTruthUnit(
                    unitId = unit.id,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    groundTruthLabels = unit.groundTruthLabels,
                    scoresByLabel = unitScores,
                )
            }
        return evaluateScoredUnits(
            candidateLabels = candidateLabels,
            units = scoredUnits,
            threshold = threshold,
        )
    }

    fun evaluateScoredUnits(
        candidateLabels: List<String>,
        units: List<ScoredGroundTruthUnit>,
        threshold: Float = DEFAULT_THRESHOLD,
    ): EvaluationComputationResult {
        val clampedThreshold = threshold.coerceIn(0f, 1f)
        val canonicalLabels = resolveCanonicalLabels(candidateLabels, units)

        val unitOutcomes = units.map { unit ->
            val normalizedTruth = unit.groundTruthLabels
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()

            val normalizedScores = LinkedHashMap<String, Float>()
            unit.scoresByLabel.forEach { (label, prob) ->
                normalizedScores[label.trim().lowercase()] = prob
            }

            val outcomesByLabel = LinkedHashMap<String, ConfusionOutcome>()
            val canonicalScores = LinkedHashMap<String, Float>()
            val predictedPairs = ArrayList<Pair<String, Float>>()

            for (label in canonicalLabels) {
                val key = label.lowercase()
                val probability = normalizedScores[key] ?: continue
                canonicalScores[label] = probability
                val predictedPositive = probability >= clampedThreshold
                val actualPositive = key in normalizedTruth
                if (predictedPositive) {
                    predictedPairs.add(label to probability)
                }
                outcomesByLabel[label] = when {
                    predictedPositive && actualPositive -> ConfusionOutcome.TRUE_POSITIVE
                    predictedPositive && !actualPositive -> ConfusionOutcome.FALSE_POSITIVE
                    !predictedPositive && !actualPositive -> ConfusionOutcome.TRUE_NEGATIVE
                    else -> ConfusionOutcome.FALSE_NEGATIVE
                }
            }

            val predictedLabels = predictedPairs
                .sortedByDescending { it.second }
                .map { it.first }

            EvaluationUnitOutcome(
                unitId = unit.unitId,
                rowIndex = unit.rowIndex,
                text = unit.text,
                groundTruthLabels = unit.groundTruthLabels,
                scoresByLabel = canonicalScores,
                predictedLabels = predictedLabels,
                outcomesByLabel = outcomesByLabel,
            )
        }

        val perLabel = canonicalLabels.map { label ->
            var tp = 0
            var fp = 0
            var tn = 0
            var fn = 0
            for (unit in unitOutcomes) {
                when (unit.outcomesByLabel[label]) {
                    ConfusionOutcome.TRUE_POSITIVE -> tp++
                    ConfusionOutcome.FALSE_POSITIVE -> fp++
                    ConfusionOutcome.TRUE_NEGATIVE -> tn++
                    ConfusionOutcome.FALSE_NEGATIVE -> fn++
                    null -> Unit
                }
            }
            val precision = safeRatio(tp, tp + fp)
            val recall = safeRatio(tp, tp + fn)
            val f1 = safeF1(precision, recall)
            LabelEvaluationMetrics(
                label = label,
                tp = tp,
                fp = fp,
                tn = tn,
                fn = fn,
                precision = precision,
                recall = recall,
                f1 = f1,
            )
        }

        val microTp = perLabel.sumOf { it.tp }
        val microFp = perLabel.sumOf { it.fp }
        val microTn = perLabel.sumOf { it.tn }
        val microFn = perLabel.sumOf { it.fn }
        val microPrecision = safeRatio(microTp, microTp + microFp)
        val microRecall = safeRatio(microTp, microTp + microFn)
        val microF1 = safeF1(microPrecision, microRecall)

        val macroPrecision = if (perLabel.isEmpty()) 0.0 else perLabel.map { it.precision }.average()
        val macroRecall = if (perLabel.isEmpty()) 0.0 else perLabel.map { it.recall }.average()
        val macroF1 = if (perLabel.isEmpty()) 0.0 else perLabel.map { it.f1 }.average()

        val evaluatedUnitCount = unitOutcomes.count { it.isScored }

        return EvaluationComputationResult(
            summary = EvaluationSummaryMetrics(
                threshold = clampedThreshold,
                evaluatedUnitCount = evaluatedUnitCount,
                perLabel = perLabel,
                macroPrecision = macroPrecision,
                macroRecall = macroRecall,
                macroF1 = macroF1,
                microTp = microTp,
                microFp = microFp,
                microTn = microTn,
                microFn = microFn,
                microPrecision = microPrecision,
                microRecall = microRecall,
                microF1 = microF1,
            ),
            unitOutcomes = unitOutcomes,
        )
    }

    fun filterDrillDown(
        unitOutcomes: List<EvaluationUnitOutcome>,
        outcome: ConfusionOutcome,
        label: String? = null,
        searchQuery: String = "",
    ): List<EvaluationUnitOutcome> {
        val trimmedQuery = searchQuery.trim()
        return unitOutcomes.filter { unit ->
            val matchesOutcome = unit.hasOutcome(outcome = outcome, label = label)
            val matchesQuery = trimmedQuery.isEmpty() ||
                unit.text.contains(trimmedQuery, ignoreCase = true) ||
                unit.groundTruthLabels.any { it.contains(trimmedQuery, ignoreCase = true) }
            matchesOutcome && matchesQuery
        }
    }

    private fun resolveCanonicalLabels(
        candidateLabels: List<String>,
        units: List<ScoredGroundTruthUnit>,
    ): List<String> {
        val map = LinkedHashMap<String, String>()
        candidateLabels.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                map.putIfAbsent(trimmed.lowercase(), trimmed)
            }
        }
        units.forEach { unit ->
            unit.scoresByLabel.keys.forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty()) {
                    map.putIfAbsent(trimmed.lowercase(), trimmed)
                }
            }
        }
        return map.values.toList()
    }

    private fun safeRatio(numerator: Int, denominator: Int): Double =
        if (denominator <= 0) 0.0 else numerator.toDouble() / denominator.toDouble()

    private fun safeF1(precision: Double, recall: Double): Double {
        val sum = precision + recall
        return if (abs(sum) < 1e-12) 0.0 else (2.0 * precision * recall) / sum
    }
}
