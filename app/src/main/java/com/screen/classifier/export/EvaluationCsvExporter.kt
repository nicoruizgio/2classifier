package com.screen.classifier.export

import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import com.screen.classifier.domain.ScoredGroundTruthUnit
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class EvaluationPredictionExportUnit(
    val unitId: Long,
    val rowIndex: Int,
    val text: String,
    val isLabeled: Boolean,
    val groundTruthLabels: List<String>,
    val scoresByLabel: Map<String, Float>,
)

/**
 * Exports an Evaluation Dataset's per-unit predictions/raw scores and summary
 * evaluation metrics (TP/FP/TN/FN, Precision, Recall, F1) to RFC-4180 UTF-8 CSV.
 * Supports both CSV-imported and Session-backed Evaluation Datasets.
 */
class EvaluationCsvExporter(
    private val repository: EvaluationDatasetRepository,
) {

    suspend fun exportPredictionsCsv(
        datasetId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val (dataset, units) = loadDatasetAndExportUnits(datasetId)
        return formatPredictionsCsv(
            candidateLabels = dataset.candidateLabels,
            units = units,
            threshold = threshold,
        )
    }

    suspend fun exportSummaryMetricsCsv(
        datasetId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val (dataset, units) = loadDatasetAndExportUnits(datasetId)
        val result = evaluateLoadedUnits(dataset, units, threshold)
        return formatSummaryMetricsCsv(
            dataset = dataset,
            summary = result.summary,
        )
    }

    suspend fun writePredictionsCsv(
        datasetId: Long,
        outputStream: OutputStream,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): Int {
        val (dataset, units) = loadDatasetAndExportUnits(datasetId)
        val csv = formatPredictionsCsv(
            candidateLabels = dataset.candidateLabels,
            units = units,
            threshold = threshold,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    suspend fun writeSummaryMetricsCsv(
        datasetId: Long,
        outputStream: OutputStream,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): Int {
        val (dataset, units) = loadDatasetAndExportUnits(datasetId)
        val result = evaluateLoadedUnits(dataset, units, threshold)
        val csv = formatSummaryMetricsCsv(
            dataset = dataset,
            summary = result.summary,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return result.summary.perLabel.size
    }

    private suspend fun loadDatasetAndExportUnits(
        datasetId: Long,
    ): Pair<EvaluationDataset, List<EvaluationPredictionExportUnit>> {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")

        val units = if (dataset.isSessionBacked) {
            val contentUnits = repository.getSessionContentUnits(datasetId)
            val groundTruthByUnitId = repository.getSessionGroundTruth(datasetId)
            val scoresByUnitId = repository.getSessionDatasetScores(datasetId).groupBy { it.unitId }
            contentUnits.mapIndexed { index, unit ->
                val gt = groundTruthByUnitId[unit.id]
                val unitScores = scoresByUnitId[unit.id].orEmpty()
                    .associate { it.label to it.probability }
                EvaluationPredictionExportUnit(
                    unitId = unit.id,
                    rowIndex = index,
                    text = unit.text,
                    isLabeled = gt != null,
                    groundTruthLabels = gt?.labels.orEmpty(),
                    scoresByLabel = unitScores,
                )
            }
        } else {
            val csvUnits = repository.getUnits(datasetId)
            val scoresByUnitId = repository.getScores(datasetId).groupBy { it.unitId }
            csvUnits.map { unit ->
                val unitScores = scoresByUnitId[unit.id].orEmpty()
                    .associate { it.label to it.probability }
                EvaluationPredictionExportUnit(
                    unitId = unit.id,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    isLabeled = unit.isLabeled,
                    groundTruthLabels = if (unit.isLabeled) unit.groundTruthLabels else emptyList(),
                    scoresByLabel = unitScores,
                )
            }
        }

        return dataset to units
    }

    private fun evaluateLoadedUnits(
        dataset: EvaluationDataset,
        units: List<EvaluationPredictionExportUnit>,
        threshold: Float,
    ) = EvaluationMetricsCalculator.evaluateScoredUnits(
        candidateLabels = dataset.candidateLabels,
        units = units
            .filter { it.isLabeled && it.scoresByLabel.isNotEmpty() }
            .map { unit ->
                ScoredGroundTruthUnit(
                    unitId = unit.unitId,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    groundTruthLabels = unit.groundTruthLabels,
                    scoresByLabel = unit.scoresByLabel,
                )
            },
        threshold = threshold,
    )

    companion object {
        const val EXPLICIT_NEGATIVE_TOKEN = "none"

        val PREDICTIONS_COLUMNS: List<String> = listOf(
            "unit_id",
            "row_index",
            "text",
            "ground_truth_labels",
            "predicted_labels",
            "scores",
            "outcomes",
            "threshold",
        )

        val SUMMARY_COLUMNS: List<String> = listOf(
            "dataset_id",
            "dataset_name",
            "threshold",
            "label",
            "tp",
            "fp",
            "tn",
            "fn",
            "precision",
            "recall",
            "f1",
            "support",
            "predicted_positives",
            "evaluated_units",
        )

        private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

        fun defaultPredictionsFileName(
            datasetId: Long,
            timestampMillis: Long = System.currentTimeMillis(),
        ): String {
            val stamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMillis))
            return "evaluation_${datasetId}_predictions_$stamp.csv"
        }

        fun defaultSummaryMetricsFileName(
            datasetId: Long,
            timestampMillis: Long = System.currentTimeMillis(),
        ): String {
            val stamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMillis))
            return "evaluation_${datasetId}_metrics_$stamp.csv"
        }

        fun formatPredictionsCsv(
            candidateLabels: List<String>,
            units: List<EvaluationPredictionExportUnit>,
            threshold: Float,
        ): String {
            val clampedThreshold = threshold.coerceIn(0f, 1f)
            val canonicalLabels = resolveCanonicalLabels(candidateLabels, units)

            val evaluatedResult = EvaluationMetricsCalculator.evaluateScoredUnits(
                candidateLabels = canonicalLabels,
                units = units
                    .filter { it.isLabeled && it.scoresByLabel.isNotEmpty() }
                    .map { unit ->
                        ScoredGroundTruthUnit(
                            unitId = unit.unitId,
                            rowIndex = unit.rowIndex,
                            text = unit.text,
                            groundTruthLabels = unit.groundTruthLabels,
                            scoresByLabel = unit.scoresByLabel,
                        )
                    },
                threshold = clampedThreshold,
            )
            val outcomesByUnitId: Map<Long, EvaluationUnitOutcome> =
                evaluatedResult.unitOutcomes.associateBy { it.unitId }

            val sb = StringBuilder()
            sb.append(PREDICTIONS_COLUMNS.joinToString(","))
            sb.append('\n')

            val thresholdStr = String.format(Locale.US, "%.2f", clampedThreshold)

            for (unit in units) {
                val groundTruth = formatGroundTruthColumn(
                    isLabeled = unit.isLabeled,
                    groundTruthLabels = unit.groundTruthLabels,
                )

                val normalizedScores = LinkedHashMap<String, Float>()
                unit.scoresByLabel.forEach { (label, prob) ->
                    normalizedScores[label.trim().lowercase()] = prob
                }

                val canonicalScores = LinkedHashMap<String, Float>()
                val predictedPairs = ArrayList<Pair<String, Float>>()
                for (label in canonicalLabels) {
                    val prob = normalizedScores[label.lowercase()] ?: continue
                    canonicalScores[label] = prob
                    if (prob >= clampedThreshold) {
                        predictedPairs.add(label to prob)
                    }
                }

                val predicted = predictedPairs
                    .sortedByDescending { it.second }
                    .joinToString(";") { it.first }

                val scores = canonicalScores.entries
                    .sortedBy { it.key }
                    .joinToString(";") { (label, prob) ->
                        String.format(Locale.US, "%s=%.4f", label, prob)
                    }

                val outcomes = outcomesByUnitId[unit.unitId]
                    ?.outcomesByLabel
                    ?.entries
                    ?.sortedBy { it.key }
                    ?.joinToString(";") { (label, outcome) ->
                        "$label=${outcome.shortCode}"
                    }
                    .orEmpty()

                val row = listOf(
                    unit.unitId.toString(),
                    unit.rowIndex.toString(),
                    unit.text,
                    groundTruth,
                    predicted,
                    scores,
                    outcomes,
                    thresholdStr,
                )

                sb.append(row.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            return sb.toString()
        }

        private fun formatGroundTruthColumn(
            isLabeled: Boolean,
            groundTruthLabels: List<String>,
        ): String {
            if (!isLabeled) return ""
            val cleaned = groundTruthLabels
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return if (cleaned.isEmpty()) {
                EXPLICIT_NEGATIVE_TOKEN
            } else {
                cleaned.joinToString(";")
            }
        }

        private fun resolveCanonicalLabels(
            candidateLabels: List<String>,
            units: List<EvaluationPredictionExportUnit>,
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

        fun formatSummaryMetricsCsv(
            dataset: EvaluationDataset,
            summary: EvaluationSummaryMetrics,
        ): String {
            val sb = StringBuilder()
            sb.append(SUMMARY_COLUMNS.joinToString(","))
            sb.append('\n')

            val thresholdStr = String.format(Locale.US, "%.2f", summary.threshold)

            for (metric in summary.perLabel) {
                val row = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    thresholdStr,
                    metric.label,
                    metric.tp.toString(),
                    metric.fp.toString(),
                    metric.tn.toString(),
                    metric.fn.toString(),
                    String.format(Locale.US, "%.4f", metric.precision),
                    String.format(Locale.US, "%.4f", metric.recall),
                    String.format(Locale.US, "%.4f", metric.f1),
                    metric.support.toString(),
                    metric.predictedPositiveCount.toString(),
                    metric.totalEvaluated.toString(),
                )
                sb.append(row.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            if (summary.perLabel.size > 1) {
                val microRow = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    thresholdStr,
                    "MICRO_AVG",
                    summary.microTp.toString(),
                    summary.microFp.toString(),
                    summary.microTn.toString(),
                    summary.microFn.toString(),
                    String.format(Locale.US, "%.4f", summary.microPrecision),
                    String.format(Locale.US, "%.4f", summary.microRecall),
                    String.format(Locale.US, "%.4f", summary.microF1),
                    (summary.microTp + summary.microFn).toString(),
                    (summary.microTp + summary.microFp).toString(),
                    summary.evaluatedUnitCount.toString(),
                )
                sb.append(microRow.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')

                val macroRow = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    thresholdStr,
                    "MACRO_AVG",
                    "",
                    "",
                    "",
                    "",
                    String.format(Locale.US, "%.4f", summary.macroPrecision),
                    String.format(Locale.US, "%.4f", summary.macroRecall),
                    String.format(Locale.US, "%.4f", summary.macroF1),
                    "",
                    "",
                    summary.evaluatedUnitCount.toString(),
                )
                sb.append(macroRow.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            return sb.toString()
        }
    }
}
