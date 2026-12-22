package com.screen.classifier.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import com.screen.classifier.domain.LabelEvaluationMetrics
import com.screen.classifier.export.EvaluationCsvExporter
import java.util.Locale

@Composable
fun EvaluationDatasetDetailScreen(
    uiState: EvaluationDatasetDetailUiState,
    onThresholdChanged: (Float) -> Unit,
    onOpenEditSessionsDialog: () -> Unit,
    onDismissEditSessionsDialog: () -> Unit,
    onToggleEditSessionSelection: (Long) -> Unit,
    onToggleEditSelectAllSessions: () -> Unit,
    onConfirmEditSessions: () -> Unit,
    onOpenErrorDrillDown: (ConfusionOutcome, String?) -> Unit,
    onCloseErrorDrillDown: () -> Unit,
    onDrillDownOutcomeChanged: (ConfusionOutcome) -> Unit,
    onDrillDownLabelChanged: (String?) -> Unit,
    onDrillDownSearchQueryChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
    onExportPredictionsToUri: (Uri) -> Unit,
    onSharePredictionsCsv: () -> Unit,
    onExportSummaryMetricsToUri: (Uri) -> Unit,
    onShareSummaryMetricsCsv: () -> Unit,
    onDismissFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeDrillDown = uiState.drillDown
    BackHandler(enabled = activeDrillDown != null) {
        onCloseErrorDrillDown()
    }

    val createPredictionsCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) onExportPredictionsToUri(uri)
    }

    val createSummaryCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) onExportSummaryMetricsToUri(uri)
    }

    val dataset = uiState.dataset
    if (dataset == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Evaluation Dataset not found.",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        return
    }

    if (activeDrillDown != null) {
        ErrorDrillDownView(
            sourceName = dataset.name,
            drillDown = activeDrillDown,
            threshold = uiState.confidenceThreshold,
            availableLabels = uiState.summary?.perLabel?.map { it.label } ?: dataset.candidateLabels,
            filteredUnits = uiState.drillDownUnits,
            fpCount = uiState.drillDownFpCount,
            fnCount = uiState.drillDownFnCount,
            onClose = onCloseErrorDrillDown,
            onThresholdChanged = onThresholdChanged,
            onOutcomeChanged = onDrillDownOutcomeChanged,
            onLabelChanged = onDrillDownLabelChanged,
            onSearchQueryChanged = onDrillDownSearchQueryChanged,
            modifier = modifier,
        )
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "dataset_header") {
            EvaluationDatasetHeaderCard(
                dataset = dataset,
                isModelConfigured = uiState.isModelConfigured,
                onEditSessions = onOpenEditSessionsDialog,
                onRunClassification = onRunClassification,
                onCancelClassification = onCancelClassification,
            )
        }

        if (uiState.actionError != null) {
            item(key = "action_error_banner") {
                FeedbackBanner(
                    message = uiState.actionError,
                    isError = true,
                    onDismiss = onDismissFeedback,
                )
            }
        }

        if (uiState.exportError != null) {
            item(key = "export_error_banner") {
                FeedbackBanner(
                    message = uiState.exportError,
                    isError = true,
                    onDismiss = onDismissFeedback,
                )
            }
        }

        if (uiState.exportMessage != null) {
            item(key = "export_success_banner") {
                FeedbackBanner(
                    message = uiState.exportMessage,
                    isError = false,
                    onDismiss = onDismissFeedback,
                )
            }
        }

        if (!uiState.hasScores) {
            item(key = "not_classified_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "No classification scores yet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Run the on-device classifier on this Evaluation Dataset to view TP/FP/TN/FN confusion matrices, Precision, Recall, F1, and error drill-down.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            val summary = uiState.summary!!

            item(key = "threshold_slider_card") {
                EvaluationThresholdCard(
                    threshold = uiState.confidenceThreshold,
                    evaluatedUnitCount = summary.evaluatedUnitCount,
                    totalUnitCount = dataset.unitCount,
                    onThresholdChanged = onThresholdChanged,
                )
            }

            if (summary.perLabel.size > 1) {
                item(key = "aggregate_metrics_card") {
                    AggregateMetricsSummaryCard(
                        summary = summary,
                        onInspectAllFp = {
                            onOpenErrorDrillDown(ConfusionOutcome.FALSE_POSITIVE, null)
                        },
                        onInspectAllFn = {
                            onOpenErrorDrillDown(ConfusionOutcome.FALSE_NEGATIVE, null)
                        },
                    )
                }
            }

            item(key = "per_label_header") {
                Text(
                    text = "Per-Label Metrics (${summary.perLabel.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            items(
                items = summary.perLabel,
                key = { metric -> "label_metric_${metric.label}" },
            ) { metric ->
                LabelMetricsCard(
                    metric = metric,
                    onTapFalsePositives = {
                        onOpenErrorDrillDown(ConfusionOutcome.FALSE_POSITIVE, metric.label)
                    },
                    onTapFalseNegatives = {
                        onOpenErrorDrillDown(ConfusionOutcome.FALSE_NEGATIVE, metric.label)
                    },
                )
            }

            item(key = "export_card") {
                EvaluationExportCard(
                    isExporting = uiState.isExporting,
                    threshold = uiState.confidenceThreshold,
                    onSavePredictionsCsv = {
                        createPredictionsCsvLauncher.launch(
                            EvaluationCsvExporter.defaultPredictionsFileName(dataset.id),
                        )
                    },
                    onSharePredictionsCsv = onSharePredictionsCsv,
                    onSaveSummaryCsv = {
                        createSummaryCsvLauncher.launch(
                            EvaluationCsvExporter.defaultSummaryMetricsFileName(dataset.id),
                        )
                    },
                    onShareSummaryCsv = onShareSummaryMetricsCsv,
                )
            }
        }
    }

    val editSessions = uiState.editSessionsDialog
    if (editSessions != null) {
        val allSelected = uiState.availableSessions.isNotEmpty() &&
            uiState.availableSessions.all { it.id in editSessions.selectedSessionIds }
        AlertDialog(
            onDismissRequest = { if (!editSessions.isSaving) onDismissEditSessionsDialog() },
            title = { Text("Edit Sessions") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SessionMultiSelectList(
                        sessions = uiState.availableSessions,
                        selectedSessionIds = editSessions.selectedSessionIds,
                        allSelected = allSelected,
                        enabled = !editSessions.isSaving,
                        onToggleSelectAll = onToggleEditSelectAllSessions,
                        onToggleSession = onToggleEditSessionSelection,
                    )
                    if (!editSessions.errorMessage.isNullOrBlank()) {
                        Text(
                            text = editSessions.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmEditSessions,
                    enabled = !editSessions.isSaving,
                ) {
                    Text(if (editSessions.isSaving) "Saving..." else "Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissEditSessionsDialog,
                    enabled = !editSessions.isSaving,
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationDatasetHeaderCard(
    dataset: EvaluationDataset,
    isModelConfigured: Boolean,
    onEditSessions: () -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
) {
    val unitLabel = "${dataset.unitCount} ${if (dataset.unitCount == 1) "unit" else "units"}"

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = dataset.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                DatasetSourceBadge(dataset = dataset)
            }

            if (!dataset.sourceFileName.isNullOrBlank()) {
                Text(
                    text = "Source: ${dataset.sourceFileName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "$unitLabel · Labeled: ${dataset.labeledUnitCount}/${dataset.unitCount} · ${if (dataset.isSessionBacked) "Created" else "Imported"} ${SessionFormatters.formatTimestamp(dataset.importedAtMillis)}",
                style = MaterialTheme.typography.bodySmall,
            )

            if (dataset.classifiedAtMillis != null &&
                dataset.classificationStatus == EvaluationClassificationStatus.COMPLETED
            ) {
                Text(
                    text = "Classified: ${SessionFormatters.formatTimestamp(dataset.classifiedAtMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (dataset.classificationStatus.isInProgress) {
                val progressText = if (dataset.classificationStatus == EvaluationClassificationStatus.QUEUED) {
                    "Queued for on-device classification..."
                } else {
                    "Classifying ${dataset.classifiedUnitCount} / ${dataset.unitCount} units..."
                }
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                if (dataset.classificationStatus == EvaluationClassificationStatus.QUEUED) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { dataset.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (dataset.classificationStatus.isInProgress) {
                    OutlinedButton(onClick = onCancelClassification) {
                        Icon(
                            imageVector = Icons.Default.Cancel,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Cancel")
                    }
                } else {
                    val isRerun = dataset.classificationStatus == EvaluationClassificationStatus.COMPLETED ||
                        dataset.classificationStatus == EvaluationClassificationStatus.FAILED ||
                        dataset.classificationStatus == EvaluationClassificationStatus.CANCELLED
                    OutlinedButton(
                        onClick = onRunClassification,
                        enabled = isModelConfigured && dataset.unitCount > 0,
                    ) {
                        Icon(
                            imageVector = if (isRerun) Icons.Default.Refresh else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isRerun) "Re-run Classifier" else "Run Classifier")
                    }
                }
                if (dataset.isSessionBacked) {
                    OutlinedButton(onClick = onEditSessions) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Edit Sessions")
                    }
                }
            }
        }
    }
}

@Composable
private fun EvaluationThresholdCard(
    threshold: Float,
    evaluatedUnitCount: Int,
    totalUnitCount: Int,
    onThresholdChanged: (Float) -> Unit,
) {
    val formattedThreshold = String.format(Locale.US, "%.2f", threshold)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Confidence Threshold",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = formattedThreshold,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Slider(
                value = threshold,
                onValueChange = onThresholdChanged,
                valueRange = 0f..1f,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Recomputes metrics live from stored raw scores ($evaluatedUnitCount/$totalUnitCount scored)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (kotlin.math.abs(threshold - 0.5f) > 0.005f) {
                    TextButton(onClick = { onThresholdChanged(0.5f) }) {
                        Text("Reset 0.50")
                    }
                }
            }
        }
    }
}

@Composable
private fun AggregateMetricsSummaryCard(
    summary: EvaluationSummaryMetrics,
    onInspectAllFp: () -> Unit,
    onInspectAllFn: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Multi-Label Summary",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MetricStatColumn(
                    label = "Macro P",
                    value = formatMetric(summary.macroPrecision),
                )
                MetricStatColumn(
                    label = "Macro R",
                    value = formatMetric(summary.macroRecall),
                )
                MetricStatColumn(
                    label = "Macro F1",
                    value = formatMetric(summary.macroF1),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MetricStatColumn(
                    label = "Micro P",
                    value = formatMetric(summary.microPrecision),
                )
                MetricStatColumn(
                    label = "Micro R",
                    value = formatMetric(summary.microRecall),
                )
                MetricStatColumn(
                    label = "Micro F1",
                    value = formatMetric(summary.microF1),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onInspectAllFp,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("All FP (${summary.microFp})")
                }
                OutlinedButton(
                    onClick = onInspectAllFn,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("All FN (${summary.microFn})")
                }
            }
        }
    }
}

@Composable
internal fun LabelMetricsCard(
    metric: LabelEvaluationMetrics,
    onTapFalsePositives: () -> Unit,
    onTapFalseNegatives: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = metric.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Support: ${metric.support} · Pred+: ${metric.predictedPositiveCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MetricStatColumn(
                    label = "Precision",
                    value = formatMetric(metric.precision),
                )
                MetricStatColumn(
                    label = "Recall",
                    value = formatMetric(metric.recall),
                )
                MetricStatColumn(
                    label = "F1 Score",
                    value = formatMetric(metric.f1),
                )
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ConfusionCountTile(
                    title = "TP",
                    subtitle = "True Pos",
                    count = metric.tp,
                    modifier = Modifier.weight(1f),
                    onClick = null,
                )
                ConfusionCountTile(
                    title = "FP",
                    subtitle = "Inspect →",
                    count = metric.fp,
                    highlighted = metric.fp > 0,
                    modifier = Modifier.weight(1f),
                    onClick = onTapFalsePositives,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ConfusionCountTile(
                    title = "FN",
                    subtitle = "Inspect →",
                    count = metric.fn,
                    highlighted = metric.fn > 0,
                    modifier = Modifier.weight(1f),
                    onClick = onTapFalseNegatives,
                )
                ConfusionCountTile(
                    title = "TN",
                    subtitle = "True Neg",
                    count = metric.tn,
                    modifier = Modifier.weight(1f),
                    onClick = null,
                )
            }
        }
    }
}

@Composable
private fun MetricStatColumn(
    label: String,
    value: String,
) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ConfusionCountTile(
    title: String,
    subtitle: String,
    count: Int,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val containerColor = when {
        highlighted -> MaterialTheme.colorScheme.errorContainer
        onClick != null -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surface
    }
    val contentColor = when {
        highlighted -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurface
    }

    if (onClick != null) {
        OutlinedCard(
            onClick = onClick,
            modifier = modifier,
            colors = CardDefaults.outlinedCardColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
            border = BorderStroke(
                width = 1.dp,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
        ) {
            ConfusionTileContent(title = title, subtitle = subtitle, count = count)
        }
    } else {
        OutlinedCard(
            modifier = modifier,
            colors = CardDefaults.outlinedCardColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
        ) {
            ConfusionTileContent(title = title, subtitle = subtitle, count = count)
        }
    }
}

@Composable
private fun ConfusionTileContent(
    title: String,
    subtitle: String,
    count: Int,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.headlineSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun EvaluationExportCard(
    isExporting: Boolean,
    threshold: Float,
    onSavePredictionsCsv: () -> Unit,
    onSharePredictionsCsv: () -> Unit,
    onSaveSummaryCsv: () -> Unit,
    onShareSummaryCsv: () -> Unit,
) {
    val thresholdStr = String.format(Locale.US, "%.2f", threshold)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Export Evaluation CSVs",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Exports use the current confidence threshold ($thresholdStr).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = "Per-unit predictions, ground truth & raw scores",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSavePredictionsCsv,
                    enabled = !isExporting,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save CSV")
                }
                OutlinedButton(
                    onClick = onSharePredictionsCsv,
                    enabled = !isExporting,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }

            Text(
                text = "Summary metrics (TP, FP, TN, FN, Precision, Recall, F1)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSaveSummaryCsv,
                    enabled = !isExporting,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Metrics")
                }
                OutlinedButton(
                    onClick = onShareSummaryCsv,
                    enabled = !isExporting,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrorDrillDownView(
    sourceName: String,
    drillDown: ErrorDrillDownState,
    threshold: Float,
    availableLabels: List<String>,
    filteredUnits: List<EvaluationUnitOutcome>,
    fpCount: Int,
    fnCount: Int,
    onClose: () -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onOutcomeChanged: (ConfusionOutcome) -> Unit,
    onLabelChanged: (String?) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "drilldown_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Metrics",
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${drillDown.outcome.displayLabel}s",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "$sourceName · ${drillDown.selectedLabel ?: "All labels"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "drilldown_threshold") {
            val formattedThreshold = String.format(Locale.US, "%.2f", threshold)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Threshold",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = formattedThreshold,
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = threshold,
                        onValueChange = onThresholdChanged,
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "drilldown_outcome_chips") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = drillDown.outcome == ConfusionOutcome.FALSE_POSITIVE,
                    onClick = { onOutcomeChanged(ConfusionOutcome.FALSE_POSITIVE) },
                    label = { Text("False Positives ($fpCount)") },
                )
                FilterChip(
                    selected = drillDown.outcome == ConfusionOutcome.FALSE_NEGATIVE,
                    onClick = { onOutcomeChanged(ConfusionOutcome.FALSE_NEGATIVE) },
                    label = { Text("False Negatives ($fnCount)") },
                )
            }
        }

        if (availableLabels.size > 1) {
            item(key = "drilldown_label_chips") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = drillDown.selectedLabel == null,
                        onClick = { onLabelChanged(null) },
                        label = { Text("All labels") },
                    )
                    availableLabels.forEach { label ->
                        FilterChip(
                            selected = drillDown.selectedLabel.equals(label, ignoreCase = true),
                            onClick = { onLabelChanged(label) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        item(key = "drilldown_search") {
            OutlinedTextField(
                value = drillDown.searchQuery,
                onValueChange = onSearchQueryChanged,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Filter misclassified units by text or label") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search errors",
                    )
                },
                trailingIcon = {
                    if (drillDown.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChanged("") }) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear search",
                            )
                        }
                    }
                },
            )
        }

        if (filteredUnits.isEmpty()) {
            item(key = "drilldown_empty") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "No ${drillDown.outcome.displayLabel.lowercase()}s match the current filter.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(
                items = filteredUnits,
                key = { unit -> "drilldown_unit_${unit.unitId}" },
            ) { unit ->
                MisclassifiedUnitCard(
                    unit = unit,
                    activeOutcome = drillDown.outcome,
                    activeLabel = drillDown.selectedLabel,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MisclassifiedUnitCard(
    unit: EvaluationUnitOutcome,
    activeOutcome: ConfusionOutcome,
    activeLabel: String?,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Row #${unit.rowIndex + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    val matchingLabels = unit.outcomesByLabel.entries
                        .filter { (label, outcome) ->
                            outcome == activeOutcome &&
                                (activeLabel == null || label.equals(activeLabel, ignoreCase = true))
                        }
                        .map { it.key }
                    val badgeText = if (matchingLabels.isEmpty()) {
                        activeOutcome.shortCode
                    } else {
                        "${activeOutcome.shortCode}: ${matchingLabels.joinToString(", ")}"
                    }
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = unit.text,
                style = MaterialTheme.typography.bodyMedium,
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Ground Truth",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (unit.groundTruthLabels.isEmpty()) {
                    Text(
                        text = "None (negative)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        unit.groundTruthLabels.forEach { label ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Raw Probability Scores",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    unit.scoresByLabel.entries
                        .sortedByDescending { it.value }
                        .forEach { (label, prob) ->
                            val outcome = unit.outcomesByLabel[label]
                            val isError = outcome == ConfusionOutcome.FALSE_POSITIVE ||
                                outcome == ConfusionOutcome.FALSE_NEGATIVE
                            Surface(
                                color = if (isError) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%s: %.3f (%s)",
                                        label,
                                        prob,
                                        outcome?.shortCode ?: "-",
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                }
            }
        }
    }
}

@Composable
private fun FeedbackBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            contentColor = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                contentDescription = null,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("OK")
            }
        }
    }
}

private fun formatMetric(value: Double): String =
    String.format(Locale.US, "%.3f", value)
