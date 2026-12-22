package com.screen.classifier.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileUpload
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.export.SessionCsvExporter
import java.util.Locale

@Composable
fun SessionDetailScreen(
    uiState: SessionDetailUiState,
    onSelectType: (ContentType?) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onCandidateLabelsChanged: (String) -> Unit,
    onHypothesisTemplateChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onSelectResultFilter: (ClassificationResultFilter) -> Unit,
    onSetUnitGroundTruthLabels: (Long, List<String>) -> Unit,
    onToggleUnitGroundTruthLabel: (Long, String) -> Unit,
    onClearUnitGroundTruth: (Long) -> Unit,
    onImportGroundTruthCsv: (Uri) -> Unit,
    onOpenErrorDrillDown: (ConfusionOutcome, String?) -> Unit,
    onCloseErrorDrillDown: () -> Unit,
    onDrillDownOutcomeChanged: (ConfusionOutcome) -> Unit,
    onDrillDownLabelChanged: (String?) -> Unit,
    onDrillDownSearchQueryChanged: (String) -> Unit,
    onExportSessionToUri: (Uri) -> Unit,
    onShareSessionCsv: () -> Unit,
    onDismissExportFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeDrillDown = uiState.drillDown
    BackHandler(enabled = activeDrillDown != null) {
        onCloseErrorDrillDown()
    }

    if (activeDrillDown != null) {
        ErrorDrillDownView(
            sourceName = "Session #${uiState.session?.id ?: ""}",
            drillDown = activeDrillDown,
            threshold = uiState.confidenceThreshold,
            availableLabels = uiState.evaluationSummary?.perLabel?.map { it.label } ?: uiState.taggingLabels,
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

    var editingUnit by remember { mutableStateOf<ClassifiedContentUnit?>(null) }

    val createCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) onExportSessionToUri(uri)
    }

    val importLabelsCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportGroundTruthCsv(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        uiState.session?.let { session ->
            item(key = "session_summary") {
                SessionSummaryCard(
                    session = session,
                    totalCount = uiState.allUnits.size,
                    feedPostCount = uiState.feedPostCount,
                    reelCount = uiState.reelCount,
                    commentCount = uiState.commentCount,
                    labeledCount = uiState.labeledUnitCount,
                    isExporting = uiState.isExporting,
                    isImportingLabels = uiState.isImportingLabels,
                    onSaveCsv = {
                        createCsvLauncher.launch(
                            SessionCsvExporter.defaultSessionFileName(session.id),
                        )
                    },
                    onShareCsv = onShareSessionCsv,
                    onImportLabelsCsv = {
                        importLabelsCsvLauncher.launch(
                            arrayOf(
                                "text/csv",
                                "text/comma-separated-values",
                                "text/plain",
                                "*/*",
                            ),
                        )
                    },
                )
            }
        }

        if (uiState.exportError != null) {
            item(key = "export_error_banner") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(imageVector = Icons.Default.ErrorOutline, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.exportError,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissExportFeedback) {
                            Text("OK")
                        }
                    }
                }
            }
        }

        if (uiState.exportMessage != null) {
            item(key = "export_success_banner") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(imageVector = Icons.Default.CheckCircle, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.exportMessage,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissExportFeedback) {
                            Text("OK")
                        }
                    }
                }
            }
        }

        item(key = "session_classification_card") {
            SessionClassificationCard(
                latestRun = uiState.latestRun,
                isModelConfigured = uiState.isModelConfigured,
                hasUnits = uiState.allUnits.isNotEmpty(),
                candidateLabelsText = uiState.candidateLabelsText,
                hypothesisTemplate = uiState.hypothesisTemplate,
                classificationError = uiState.classificationError,
                onCandidateLabelsChanged = onCandidateLabelsChanged,
                onHypothesisTemplateChanged = onHypothesisTemplateChanged,
                onRunClassification = onRunClassification,
                onCancelClassification = onCancelClassification,
            )
        }

        if (uiState.scoredUnitCount > 0) {
            item(key = "threshold_and_result_filters") {
                ThresholdTuningCard(
                    threshold = uiState.confidenceThreshold,
                    scoredUnitCount = uiState.scoredUnitCount,
                    positiveUnitCount = uiState.positiveUnitCount,
                    negativeUnitCount = uiState.negativeUnitCount,
                    positiveCountsByLabel = uiState.positiveCountsByLabel,
                    selectedFilter = uiState.resultFilter,
                    onThresholdChanged = onThresholdChanged,
                    onSelectFilter = onSelectResultFilter,
                )
            }
        }

        val evalSummary = uiState.evaluationSummary
        if (evalSummary != null && evalSummary.evaluatedUnitCount > 0) {
            item(key = "session_evaluation_metrics_header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Session Evaluation Metrics",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Computed on ${evalSummary.evaluatedUnitCount} labeled & scored unit(s) at threshold ${String.format(Locale.US, "%.2f", evalSummary.threshold)}. Tap FP or FN to inspect errors.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(
                items = evalSummary.perLabel,
                key = { metric -> "session_eval_metric_${metric.label}" },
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
        }

        item(key = "search_bar") {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChanged,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search text or @author") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search Content Units",
                    )
                },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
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

        item(key = "type_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = uiState.selectedType == null,
                    onClick = { onSelectType(null) },
                    label = { Text("All (${uiState.allUnits.size})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.FEED_POST,
                    onClick = { onSelectType(ContentType.FEED_POST) },
                    label = { Text("${ContentType.FEED_POST.displayLabel} (${uiState.feedPostCount})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.REEL,
                    onClick = { onSelectType(ContentType.REEL) },
                    label = { Text("${ContentType.REEL.displayLabel} (${uiState.reelCount})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.COMMENT,
                    onClick = { onSelectType(ContentType.COMMENT) },
                    label = { Text("${ContentType.COMMENT.displayLabel} (${uiState.commentCount})") },
                )
            }
        }

        if (uiState.filteredUnits.isEmpty()) {
            item(key = "empty_units") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (uiState.allUnits.isEmpty()) {
                                "No Content Units captured in this Session"
                            } else {
                                "No matching Content Units"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (uiState.allUnits.isEmpty()) {
                                "Feed Posts, Reels, and Comments encountered while browsing Instagram during this Session appear here."
                            } else {
                                "Try clearing your search query, adjusting the threshold, or switching filters."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(
                items = uiState.filteredUnits,
                key = { item -> item.unit.id },
            ) { item ->
                ContentUnitCard(
                    classifiedUnit = item,
                    threshold = uiState.confidenceThreshold,
                    taggingLabels = uiState.taggingLabels,
                    onSetGroundTruthLabels = { labels ->
                        onSetUnitGroundTruthLabels(item.unit.id, labels)
                    },
                    onToggleGroundTruthLabel = { label ->
                        onToggleUnitGroundTruthLabel(item.unit.id, label)
                    },
                    onClearGroundTruth = {
                        onClearUnitGroundTruth(item.unit.id)
                    },
                    onEditCustomLabels = {
                        editingUnit = item
                    },
                )
            }
        }
    }

    val unitBeingEdited = editingUnit
    if (unitBeingEdited != null) {
        EditGroundTruthDialog(
            unit = unitBeingEdited,
            onSave = { labels ->
                editingUnit = null
                onSetUnitGroundTruthLabels(unitBeingEdited.unit.id, labels)
            },
            onDismiss = { editingUnit = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionSummaryCard(
    session: Session,
    totalCount: Int,
    feedPostCount: Int,
    reelCount: Int,
    commentCount: Int,
    labeledCount: Int,
    isExporting: Boolean,
    isImportingLabels: Boolean,
    onSaveCsv: () -> Unit,
    onShareCsv: () -> Unit,
    onImportLabelsCsv: () -> Unit,
) {
    val nowMillis = System.currentTimeMillis()
    val startText = SessionFormatters.formatTimestamp(session.startedAtMillis)
    val endText = session.endedAtMillis?.let { SessionFormatters.formatTimestamp(it) } ?: "Ongoing"
    val durationText = SessionFormatters.formatDuration(session.durationMillis(nowMillis))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Session #${session.id} · $totalCount Content ${if (totalCount == 1) "Unit" else "Units"}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Start: $startText · End: $endText",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Duration: $durationText",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Feed Posts: $feedPostCount · Reels: $reelCount · Comments: $commentCount · Ground Truth: $labeledCount/$totalCount",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSaveCsv,
                    enabled = !isExporting && !isImportingLabels,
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
                    onClick = onShareCsv,
                    enabled = !isExporting && !isImportingLabels,
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share CSV")
                }
                OutlinedButton(
                    onClick = onImportLabelsCsv,
                    enabled = !isExporting && !isImportingLabels && totalCount > 0,
                ) {
                    Icon(
                        imageVector = Icons.Default.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isImportingLabels) "Importing..." else "Import Labels CSV")
                }
            }
        }
    }
}

@Composable
private fun SessionClassificationCard(
    latestRun: SessionClassificationRun?,
    isModelConfigured: Boolean,
    hasUnits: Boolean,
    candidateLabelsText: String,
    hypothesisTemplate: String,
    classificationError: String?,
    onCandidateLabelsChanged: (String) -> Unit,
    onHypothesisTemplateChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
) {
    val isInProgress = latestRun?.status?.isInProgress == true

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "On-Device Classification",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (latestRun != null) {
                    RunStatusChip(status = latestRun.status)
                }
            }

            if (latestRun != null && !isInProgress) {
                val timestamp = latestRun.completedAtMillis ?: latestRun.createdAtMillis
                Text(
                    text = "Model: ${latestRun.modelName} · Labels: ${latestRun.labels.joinToString(", ")} · ${SessionFormatters.formatTimestamp(timestamp)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (latestRun != null && latestRun.status.isInProgress) {
                val progressText = if (latestRun.status == SessionClassificationStatus.QUEUED) {
                    "Queued for background classification..."
                } else {
                    "Classifying ${latestRun.processedUnits} / ${latestRun.totalUnits} Content Units..."
                }
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                if (latestRun.status == SessionClassificationStatus.QUEUED) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { latestRun.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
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
                OutlinedTextField(
                    value = candidateLabelsText,
                    onValueChange = onCandidateLabelsChanged,
                    label = { Text("Candidate labels (comma-separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = hypothesisTemplate,
                    onValueChange = onHypothesisTemplateChanged,
                    label = { Text("NLI hypothesis template") },
                    supportingText = { Text("Use {} where each candidate label is inserted.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                val errorToDisplay = classificationError ?: latestRun?.lastError
                if (!errorToDisplay.isNullOrBlank()) {
                    Text(
                        text = errorToDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (!isModelConfigured) {
                    Text(
                        text = "Import an ONNX model and tokenizer in the Model tab to classify this Session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Button(
                    onClick = onRunClassification,
                    enabled = isModelConfigured && hasUnits,
                ) {
                    Icon(
                        imageVector = if (latestRun != null) Icons.Default.Refresh else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (latestRun != null) "Re-classify Session" else "Classify Session")
                }
            }
        }
    }
}

@Composable
private fun ThresholdTuningCard(
    threshold: Float,
    scoredUnitCount: Int,
    positiveUnitCount: Int,
    negativeUnitCount: Int,
    positiveCountsByLabel: Map<String, Int>,
    selectedFilter: ClassificationResultFilter,
    onThresholdChanged: (Float) -> Unit,
    onSelectFilter: (ClassificationResultFilter) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    text = String.format(Locale.US, "%.2f", threshold),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }

            Slider(
                value = threshold,
                onValueChange = onThresholdChanged,
                valueRange = 0f..1f,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = "$positiveUnitCount of $scoredUnitCount scored units predicted positive at >= ${String.format(Locale.US, "%.2f", threshold)} (live from stored scores)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = selectedFilter == ClassificationResultFilter.All,
                    onClick = { onSelectFilter(ClassificationResultFilter.All) },
                    label = { Text("All") },
                )
                FilterChip(
                    selected = selectedFilter == ClassificationResultFilter.PredictedPositive,
                    onClick = { onSelectFilter(ClassificationResultFilter.PredictedPositive) },
                    label = { Text("Positive ($positiveUnitCount)") },
                )
                FilterChip(
                    selected = selectedFilter == ClassificationResultFilter.PredictedNegative,
                    onClick = { onSelectFilter(ClassificationResultFilter.PredictedNegative) },
                    label = { Text("Negative ($negativeUnitCount)") },
                )
                if (positiveCountsByLabel.size > 1) {
                    positiveCountsByLabel.forEach { (label, count) ->
                        val filter = ClassificationResultFilter.PredictedLabel(label)
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { onSelectFilter(filter) },
                            label = { Text("$label ($count)") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RunStatusChip(status: SessionClassificationStatus) {
    val (label, containerColor, contentColor) = when (status) {
        SessionClassificationStatus.QUEUED -> Triple(
            "Queued",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        SessionClassificationStatus.RUNNING -> Triple(
            "Running",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        SessionClassificationStatus.COMPLETED -> Triple(
            "Classified",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        SessionClassificationStatus.CANCELLED -> Triple(
            "Cancelled",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SessionClassificationStatus.FAILED -> Triple(
            "Failed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContentUnitCard(
    classifiedUnit: ClassifiedContentUnit,
    threshold: Float,
    taggingLabels: List<String>,
    onSetGroundTruthLabels: (List<String>) -> Unit,
    onToggleGroundTruthLabel: (String) -> Unit,
    onClearGroundTruth: () -> Unit,
    onEditCustomLabels: () -> Unit,
) {
    val unit = classifiedUnit.unit
    val capturedText = SessionFormatters.formatTimestamp(unit.capturedAtMillis)
    val groundTruth = classifiedUnit.groundTruth
    val isSingleLabelMode = taggingLabels.size == 1

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = when (unit.contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.primaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.tertiaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = when (unit.contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.onPrimaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.onTertiaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = unit.contentType.displayLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                if (unit.isSponsored) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = "Sponsored",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                if (!unit.authorHandle.isNullOrBlank()) {
                    Text(
                        text = "@${unit.authorHandle}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = unit.text,
                style = MaterialTheme.typography.bodyMedium,
            )

            if (classifiedUnit.isScored) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    classifiedUnit.scores.forEach { score ->
                        val isPositive = score.probability >= threshold
                        Surface(
                            color = if (isPositive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = if (isPositive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%s: %.2f",
                                    score.label,
                                    score.probability,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (isPositive) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (groundTruth == null) {
                        "Ground Truth: Unlabeled"
                    } else if (groundTruth.labels.isEmpty()) {
                        "Ground Truth: Negative"
                    } else {
                        "Ground Truth: ${groundTruth.labels.joinToString(", ")}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (groundTruth != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (groundTruth != null) {
                        TextButton(onClick = onClearGroundTruth) {
                            Text("Clear", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    IconButton(
                        onClick = onEditCustomLabels,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit ground-truth labels",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isSingleLabelMode) {
                    val primaryLabel = taggingLabels.single()
                    val isMarkedPositive = groundTruth != null &&
                        groundTruth.labels.any { it.equals(primaryLabel, ignoreCase = true) }
                    val isMarkedNegative = groundTruth != null && groundTruth.labels.isEmpty()

                    FilterChip(
                        selected = isMarkedPositive,
                        onClick = { onSetGroundTruthLabels(listOf(primaryLabel)) },
                        label = { Text(primaryLabel) },
                    )
                    FilterChip(
                        selected = isMarkedNegative,
                        onClick = { onSetGroundTruthLabels(emptyList()) },
                        label = { Text("Not $primaryLabel") },
                    )
                } else {
                    val isMarkedNegative = groundTruth != null && groundTruth.labels.isEmpty()
                    taggingLabels.forEach { label ->
                        val isSelected = groundTruth != null &&
                            groundTruth.labels.any { it.equals(label, ignoreCase = true) }
                        FilterChip(
                            selected = isSelected,
                            onClick = { onToggleGroundTruthLabel(label) },
                            label = { Text(label) },
                        )
                    }
                    FilterChip(
                        selected = isMarkedNegative,
                        onClick = { onSetGroundTruthLabels(emptyList()) },
                        label = { Text("None") },
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Unit #${unit.id} · Captured: $capturedText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EditGroundTruthDialog(
    unit: ClassifiedContentUnit,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var labelsText by remember(unit.unit.id, unit.groundTruth) {
        mutableStateOf(unit.groundTruthLabels.joinToString(", "))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Ground-Truth Labels") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Enter comma- or semicolon-separated label names. Leave empty to mark this unit as explicitly negative.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = labelsText,
                    onValueChange = { labelsText = it },
                    label = { Text("Ground-truth labels") },
                    placeholder = { Text("e.g. political, economy") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val parsed = SessionClassificationDefaults.parseCandidateLabels(labelsText)
                    onSave(parsed)
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
