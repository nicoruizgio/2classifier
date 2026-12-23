package com.screen.classifier.export

import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.DiscretePredictedGroundTruthUnit
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.EvaluationRun
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.ScoredGroundTruthUnit
import com.screen.classifier.domain.forCode
import java.io.OutputStream
import java.math.BigDecimal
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

data class EvaluationLlmPredictionExportUnit(
    val unitId: Long,
    val rowIndex: Int,
    val text: String,
    val isLabeled: Boolean,
    val groundTruthLabels: List<String>,
    val predictedCode: String?,
    val predictedLabel: String?,
    val rawOutput: String?,
    val parseStatus: LlmParseStatus?,
    val classProbabilities: List<ClassProbability>,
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
        val latestRun = repository.getLatestRun(datasetId)
        if (latestRun != null) {
            return exportRunPredictionsCsv(datasetId, latestRun.id, threshold)
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = null)
        return formatPredictionsCsv(
            candidateLabels = dataset.candidateLabels,
            units = units,
            threshold = threshold,
        )
    }

    suspend fun exportRunPredictionsCsv(
        datasetId: Long,
        runId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val run = repository.getRun(runId)
            ?: throw IllegalArgumentException("Evaluation Run #$runId not found.")
        if (run.isLlm) {
            val (_, units) = loadDatasetAndLlmExportUnits(datasetId, runId)
            return formatLlmPredictionsCsv(
                classes = run.promptClasses,
                units = units,
                negativeClassLabel = run.negativeClassLabel,
            )
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = runId)
        val labels = run.candidateLabels.ifEmpty { dataset.candidateLabels }
        return formatPredictionsCsv(
            candidateLabels = labels,
            units = units,
            threshold = threshold,
        )
    }

    suspend fun exportSummaryMetricsCsv(
        datasetId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val latestRun = repository.getLatestRun(datasetId)
        if (latestRun != null) {
            return exportRunSummaryMetricsCsv(datasetId, latestRun.id, threshold)
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = null)
        val result = evaluateLoadedUnits(dataset.candidateLabels, units, threshold)
        return formatSummaryMetricsCsv(
            dataset = dataset,
            summary = result.summary,
        )
    }

    suspend fun exportRunSummaryMetricsCsv(
        datasetId: Long,
        runId: Long,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): String {
        val run = repository.getRun(runId)
            ?: throw IllegalArgumentException("Evaluation Run #$runId not found.")
        if (run.isLlm) {
            val (dataset, units) = loadDatasetAndLlmExportUnits(datasetId, runId)
            val result = evaluateLoadedLlmUnits(run, units)
            return formatLlmSummaryMetricsCsv(
                dataset = dataset,
                run = run,
                summary = result.summary,
            )
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = runId)
        val labels = run.candidateLabels.ifEmpty { dataset.candidateLabels }
        val result = evaluateLoadedUnits(labels, units, threshold)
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
        val latestRun = repository.getLatestRun(datasetId)
        if (latestRun != null) {
            return writeRunPredictionsCsv(datasetId, latestRun.id, outputStream, threshold)
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = null)
        val csv = formatPredictionsCsv(
            candidateLabels = dataset.candidateLabels,
            units = units,
            threshold = threshold,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return units.size
    }

    suspend fun writeRunPredictionsCsv(
        datasetId: Long,
        runId: Long,
        outputStream: OutputStream,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): Int {
        val run = repository.getRun(runId)
            ?: throw IllegalArgumentException("Evaluation Run #$runId not found.")
        if (run.isLlm) {
            val (_, units) = loadDatasetAndLlmExportUnits(datasetId, runId)
            val csv = formatLlmPredictionsCsv(
                classes = run.promptClasses,
                units = units,
                negativeClassLabel = run.negativeClassLabel,
            )
            outputStream.write(csv.toByteArray(Charsets.UTF_8))
            outputStream.flush()
            return units.size
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = runId)
        val labels = run.candidateLabels.ifEmpty { dataset.candidateLabels }
        val csv = formatPredictionsCsv(
            candidateLabels = labels,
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
        val latestRun = repository.getLatestRun(datasetId)
        if (latestRun != null) {
            return writeRunSummaryMetricsCsv(datasetId, latestRun.id, outputStream, threshold)
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = null)
        val result = evaluateLoadedUnits(dataset.candidateLabels, units, threshold)
        val csv = formatSummaryMetricsCsv(
            dataset = dataset,
            summary = result.summary,
        )
        outputStream.write(csv.toByteArray(Charsets.UTF_8))
        outputStream.flush()
        return result.summary.perLabel.size
    }

    suspend fun writeRunSummaryMetricsCsv(
        datasetId: Long,
        runId: Long,
        outputStream: OutputStream,
        threshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    ): Int {
        val run = repository.getRun(runId)
            ?: throw IllegalArgumentException("Evaluation Run #$runId not found.")
        if (run.isLlm) {
            val (dataset, units) = loadDatasetAndLlmExportUnits(datasetId, runId)
            val result = evaluateLoadedLlmUnits(run, units)
            val csv = formatLlmSummaryMetricsCsv(
                dataset = dataset,
                run = run,
                summary = result.summary,
            )
            outputStream.write(csv.toByteArray(Charsets.UTF_8))
            outputStream.flush()
            return result.summary.perLabel.size
        }
        val (dataset, units) = loadDatasetAndExportUnits(datasetId, runId = runId)
        val labels = run.candidateLabels.ifEmpty { dataset.candidateLabels }
        val result = evaluateLoadedUnits(labels, units, threshold)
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
        runId: Long?,
    ): Pair<EvaluationDataset, List<EvaluationPredictionExportUnit>> {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")

        val units = if (dataset.isSessionBacked) {
            val contentUnits = repository.getSessionContentUnits(datasetId)
            val groundTruthByUnitId = repository.getSessionGroundTruth(datasetId)
            val scores = if (runId != null) {
                repository.getSessionDatasetScoresForRun(runId)
            } else {
                repository.getSessionDatasetScores(datasetId)
            }
            val scoresByUnitId = scores.groupBy { it.unitId }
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
            val scores = if (runId != null) {
                repository.getScoresForRun(runId)
            } else {
                repository.getScores(datasetId)
            }
            val scoresByUnitId = scores.groupBy { it.unitId }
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

    private suspend fun loadDatasetAndLlmExportUnits(
        datasetId: Long,
        runId: Long,
    ): Pair<EvaluationDataset, List<EvaluationLlmPredictionExportUnit>> {
        val dataset = repository.getDataset(datasetId)
            ?: throw IllegalArgumentException("Evaluation Dataset #$datasetId not found.")

        val units = if (dataset.isSessionBacked) {
            val contentUnits = repository.getSessionContentUnits(datasetId)
            val groundTruthByUnitId = repository.getSessionGroundTruth(datasetId)
            val predictionsByUnitId = repository.getSessionLlmPredictionsForRun(runId).associateBy { it.unitId }
            contentUnits.mapIndexed { index, unit ->
                val gt = groundTruthByUnitId[unit.id]
                val prediction = predictionsByUnitId[unit.id]
                EvaluationLlmPredictionExportUnit(
                    unitId = unit.id,
                    rowIndex = index,
                    text = unit.text,
                    isLabeled = gt != null,
                    groundTruthLabels = gt?.labels.orEmpty(),
                    predictedCode = prediction?.predictedCode,
                    predictedLabel = prediction?.predictedLabel,
                    rawOutput = prediction?.rawOutput,
                    parseStatus = prediction?.parseStatus,
                    classProbabilities = prediction?.classProbabilities.orEmpty(),
                )
            }
        } else {
            val csvUnits = repository.getUnits(datasetId)
            val predictionsByUnitId = repository.getLlmPredictionsForRun(runId).associateBy { it.unitId }
            csvUnits.map { unit ->
                val prediction = predictionsByUnitId[unit.id]
                EvaluationLlmPredictionExportUnit(
                    unitId = unit.id,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    isLabeled = unit.isLabeled,
                    groundTruthLabels = if (unit.isLabeled) unit.groundTruthLabels else emptyList(),
                    predictedCode = prediction?.predictedCode,
                    predictedLabel = prediction?.predictedLabel,
                    rawOutput = prediction?.rawOutput,
                    parseStatus = prediction?.parseStatus,
                    classProbabilities = prediction?.classProbabilities.orEmpty(),
                )
            }
        }

        return dataset to units
    }

    private fun evaluateLoadedUnits(
        candidateLabels: List<String>,
        units: List<EvaluationPredictionExportUnit>,
        threshold: Float,
    ) = EvaluationMetricsCalculator.evaluateScoredUnits(
        candidateLabels = candidateLabels,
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

    private fun evaluateLoadedLlmUnits(
        run: EvaluationRun,
        units: List<EvaluationLlmPredictionExportUnit>,
    ) = EvaluationMetricsCalculator.evaluateDiscreteUnits(
        candidateLabels = run.effectiveLabels,
        units = units
            .filter { it.isLabeled && it.parseStatus != null }
            .map { unit ->
                DiscretePredictedGroundTruthUnit(
                    unitId = unit.unitId,
                    rowIndex = unit.rowIndex,
                    text = unit.text,
                    groundTruthLabels = unit.groundTruthLabels,
                    predictedCode = unit.predictedCode,
                    predictedLabel = unit.predictedLabel,
                    rawOutput = unit.rawOutput.orEmpty(),
                    parseStatus = unit.parseStatus!!,
                )
            },
        negativeClassLabel = run.negativeClassLabel,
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

        /** Followed by one probability column for each class. */
        val LLM_PREDICTIONS_COLUMNS: List<String> = listOf(
            "unit_id",
            "row_index",
            "text",
            "ground_truth_labels",
            "predicted_code",
            "predicted_label",
            "raw_output",
            "parse_status",
            "outcomes",
            "predicted_probability",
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

        val LLM_SUMMARY_COLUMNS: List<String> = listOf(
            "dataset_id",
            "dataset_name",
            "run_id",
            "backend",
            "model_name",
            "prompt_name",
            "label",
            "tp",
            "fp",
            "tn",
            "fn",
            "precision",
            "recall",
            "f1",
            "support",
            "predicted_count",
            "evaluated_units",
            "invalid_outputs",
            "inference_errors",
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

        fun formatLlmPredictionsCsv(
            classes: List<ClassificationPromptClass>,
            units: List<EvaluationLlmPredictionExportUnit>,
            negativeClassLabel: String? = null,
        ): String {
            val evaluatedResult = EvaluationMetricsCalculator.evaluateDiscreteUnits(
                candidateLabels = classes.map { it.label },
                units = units
                    .filter { it.isLabeled && it.parseStatus != null }
                    .map { unit ->
                        DiscretePredictedGroundTruthUnit(
                            unitId = unit.unitId,
                            rowIndex = unit.rowIndex,
                            text = unit.text,
                            groundTruthLabels = unit.groundTruthLabels,
                            predictedCode = unit.predictedCode,
                            predictedLabel = unit.predictedLabel,
                            rawOutput = unit.rawOutput.orEmpty(),
                            parseStatus = unit.parseStatus!!,
                        )
                    },
                negativeClassLabel = negativeClassLabel,
            )
            val outcomesByUnitId: Map<Long, EvaluationUnitOutcome> =
                evaluatedResult.unitOutcomes.associateBy { it.unitId }

            val sb = StringBuilder()
            val probabilityClasses = resolveProbabilityClasses(classes, units)
            val header = LLM_PREDICTIONS_COLUMNS + probabilityColumnNames(probabilityClasses)
            sb.append(header.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
            sb.append('\n')

            for (unit in units) {
                val groundTruth = formatGroundTruthColumn(
                    isLabeled = unit.isLabeled,
                    groundTruthLabels = unit.groundTruthLabels,
                )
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
                    unit.predictedCode.orEmpty(),
                    unit.predictedLabel.orEmpty(),
                    unit.rawOutput.orEmpty(),
                    unit.parseStatus?.name.orEmpty(),
                    outcomes,
                    formatRawProbability(unit.classProbabilities.forCode(unit.predictedCode)),
                ) + probabilityClasses.map { entry ->
                    formatRawProbability(
                        unit.classProbabilities
                            .firstOrNull { it.label == entry.label && it.code == entry.code }
                            ?.probability,
                    )
                }
                sb.append(row.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            return sb.toString()
        }

        /**
         * The classes that get a probability column. Stored probabilities name their own classes, so those
         * come first; a run without any still gets the (blank) columns of its Classification Prompt.
         */
        private fun resolveProbabilityClasses(
            classes: List<ClassificationPromptClass>,
            units: List<EvaluationLlmPredictionExportUnit>,
        ): List<ClassificationPromptClass> = units
            .flatMap { it.classProbabilities }
            .map { ClassificationPromptClass(label = it.label, code = it.code) }
            .distinct()
            .ifEmpty { classes }

        /** Named after the label. When labels repeat, ignoring case, every name also has the output code. */
        private fun probabilityColumnNames(classes: List<ClassificationPromptClass>): List<String> {
            val labelsAreUnique = classes.distinctBy { it.label.lowercase(Locale.ROOT) }.size == classes.size
            return classes.map { entry ->
                if (labelsAreUnique) "probability_${entry.label}" else "probability_${entry.label} (code: ${entry.code})"
            }
        }

        /** Unrounded, with a decimal point in every locale and no exponent. Blank when there is none. */
        private fun formatRawProbability(probability: Float?): String =
            probability?.let { BigDecimal(it.toString()).stripTrailingZeros().toPlainString() }.orEmpty()

        fun formatLlmSummaryMetricsCsv(
            dataset: EvaluationDataset,
            run: EvaluationRun,
            summary: EvaluationSummaryMetrics,
        ): String {
            val sb = StringBuilder()
            sb.append(LLM_SUMMARY_COLUMNS.joinToString(","))
            sb.append('\n')

            val backend = run.backendType.name
            val promptName = run.promptName.orEmpty()
            val invalidStr = summary.invalidOutputCount.toString()
            val errorStr = summary.inferenceErrorCount.toString()

            for (metric in summary.perLabel) {
                val row = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    run.id.toString(),
                    backend,
                    run.modelName,
                    promptName,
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
                    invalidStr,
                    errorStr,
                )
                sb.append(row.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            if (summary.perLabel.size > 1) {
                val microRow = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    run.id.toString(),
                    backend,
                    run.modelName,
                    promptName,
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
                    invalidStr,
                    errorStr,
                )
                sb.append(microRow.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')

                val macroRow = listOf(
                    dataset.id.toString(),
                    dataset.name,
                    run.id.toString(),
                    backend,
                    run.modelName,
                    promptName,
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
                    invalidStr,
                    errorStr,
                )
                sb.append(macroRow.joinToString(",") { SessionCsvExporter.escapeCsvField(it) })
                sb.append('\n')
            }

            return sb.toString()
        }
    }
}
