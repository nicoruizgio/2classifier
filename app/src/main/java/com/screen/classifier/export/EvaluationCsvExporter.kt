package com.screen.classifier.export

import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Exports an Evaluation Dataset's per-unit predictions/raw scores and summary
 * evaluation metrics (TP/FP/TN/FN, Precision, Recall, F1) to RFC-4180 UTF-8 CSV.
 */
class EvaluationCsvExporter(
    private val repository: EvaluationDatasetRepository,
) {

    suspend fun exportPredictionsCsv(
        datasetId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")
        val units = repository.getUnits(datasetId)
        val scores = repository.getScores(datasetId)
        val result = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = scores,
            threshold = threshold,
        )
        return formatPredictionsCsv(
            unitOutcomes = result.unitOutcomes,
            threshold = result.summary.threshold,
        )
    }

    suspend fun exportSummaryMetricsCsv(
        datasetId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")
        val units = repository.getUnits(datasetId)
        val scores = repository.getScores(datasetId)
        val result = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = scores,
            threshold = threshold,
        )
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
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")
        val units = repository.getUnits(datasetId)
        val scores = repository.getScores(datasetId)
        val result = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = scores,
            threshold = threshold,
        )
        val csv = formatPredictionsCsv(
            unitOutcomes = result.unitOutcomes,
            threshold = result.summary.threshold,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return result.unitOutcomes.size
    }

    suspend fun writeSummaryMetricsCsv(
        datasetId: Long,
        outputStream: OutputStream,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): Int {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")
        val units = repository.getUnits(datasetId)
        val scores = repository.getScores(datasetId)
        val result = EvaluationMetricsCalculator.evaluate(
            candidateLabels = dataset.candidateLabels,
            units = units,
            scores = scores,
            threshold = threshold,
        )
        val csv = formatSummaryMetricsCsv(
            dataset = dataset,
            summary = result.summary,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return result.summary.perLabel.size
    }

    companion object {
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
            unitOutcomes: List<EvaluationUnitOutcome>,
            threshold: Float,
        ): String {
            val sb = StringBuilder()
            sb.append(PREDICTIONS_COLUMNS.joinToString(","))
            sb.append('\n')

            val thresholdStr = String.format(Locale.US, "%.2f", threshold)

            for (unit in unitOutcomes) {
                val groundTruth = unit.groundTruthLabels
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(";")
                val predicted = unit.predictedLabels
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(";")
                val scores = unit.scoresByLabel.entries
                    .sortedBy { it.key }
                    .joinToString(";") { (label, prob) ->
                        String.format(Locale.US, "%s=%.4f", label, prob)
                    }
                val outcomes = unit.outcomesByLabel.entries
                    .sortedBy { it.key }
                    .joinToString(";") { (label, outcome) ->
                        "$label=${outcome.shortCode}"
                    }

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
