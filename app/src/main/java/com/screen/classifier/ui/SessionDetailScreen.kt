package com.screen.classifier.ui

import android.net.Uri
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
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassifierBackendType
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
    onSelectBackend: (ClassifierBackendType) -> Unit,
    onSelectPrompt: (Long?) -> Unit,
    onCandidateLabelsChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
    onOpenModelSetup: (ModelSubTab) -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onSelectResultFilter: (ClassificationResultFilter) -> Unit,
    onExportSessionToUri: (Uri) -> Unit,
    onShareSessionCsv: () -> Unit,
    onDismissExportFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val createCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) onExportSessionToUri(uri)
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
                    isExporting = uiState.isExporting,
                    onSaveCsv = {
                        createCsvLauncher.launch(
                            SessionCsvExporter.defaultSessionFileName(session.id),
                        )
                    },
                    onShareCsv = onShareSessionCsv,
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
                selectedBackend = uiState.selectedBackend,
                isModelConfigured = uiState.isModelConfigured,
                isLocalLlmConfigured = uiState.isLocalLlmConfigured,
                localLlmModelName = uiState.localLlmModelName,
                availablePrompts = uiState.availablePrompts,
                selectedPromptId = uiState.selectedPromptId,
                hasUnits = uiState.allUnits.isNotEmpty(),
                candidateLabelsText = uiState.candidateLabelsText,
                classificationError = uiState.classificationError,
                onSelectBackend = onSelectBackend,
                onSelectPrompt = { promptId -> onSelectPrompt(promptId) },
                onCandidateLabelsChanged = onCandidateLabelsChanged,
                onRunClassification = onRunClassification,
                onCancelClassification = onCancelClassification,
                onOpenModelSetup = onOpenModelSetup,
            )
        }

        if (uiState.scoredUnitCount > 0) {
            item(key = "threshold_and_result_filters") {
                if (uiState.isLatestRunLlm) {
                    DiscreteSessionResultsCard(
                        scoredUnitCount = uiState.scoredUnitCount,
                        invalidUnitCount = uiState.invalidUnitCount,
                        positiveCountsByLabel = uiState.positiveCountsByLabel,
                        selectedFilter = uiState.resultFilter,
                        onSelectFilter = onSelectResultFilter,
                    )
                } else {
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
                )
            }
        }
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
    isExporting: Boolean,
    onSaveCsv: () -> Unit,
    onShareCsv: () -> Unit,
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
                text = "Feed Posts: $feedPostCount · Reels: $reelCount · Comments: $commentCount",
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
                    enabled = !isExporting,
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
                    enabled = !isExporting,
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share CSV")
                }
            }
        }
    }
}

@Composable
private fun SessionClassificationCard(
    latestRun: SessionClassificationRun?,
    selectedBackend: ClassifierBackendType,
    isModelConfigured: Boolean,
    isLocalLlmConfigured: Boolean,
    localLlmModelName: String?,
    availablePrompts: List<ClassificationPrompt>,
    selectedPromptId: Long?,
    hasUnits: Boolean,
    candidateLabelsText: String,
    classificationError: String?,
    onSelectBackend: (ClassifierBackendType) -> Unit,
    onSelectPrompt: (Long) -> Unit,
    onCandidateLabelsChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
    onOpenModelSetup: (ModelSubTab) -> Unit,
) {
    val isInProgress = latestRun?.status?.isInProgress == true
    val canRunSelectedBackend = when (selectedBackend) {
        ClassifierBackendType.ONNX -> isModelConfigured
        ClassifierBackendType.LOCAL_LLM -> isLocalLlmConfigured && availablePrompts.isNotEmpty()
    }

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
                val summaryLine = if (latestRun.isLlm) {
                    val promptSummary = latestRun.promptName?.takeIf { it.isNotBlank() } ?: "Prompt"
                    "Local LLM · ${latestRun.modelName} · $promptSummary · ${SessionFormatters.formatTimestamp(timestamp)}"
                } else {
                    "ONNX · ${latestRun.modelName} · Labels: ${latestRun.labels.joinToString(", ")} · ${SessionFormatters.formatTimestamp(timestamp)}"
                }
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (latestRun != null && latestRun.status.isInProgress) {
                val backendLabel = if (latestRun.isLlm) "Local LLM" else "ONNX"
                val progressText = if (latestRun.status == SessionClassificationStatus.QUEUED) {
                    "Queued for $backendLabel background classification..."
                } else {
                    "Classifying ($backendLabel) ${latestRun.processedUnits} / ${latestRun.totalUnits} Content Units..."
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
                BackendSelectorChips(
                    selectedBackend = selectedBackend,
                    onSelectBackend = onSelectBackend,
                )

                when (selectedBackend) {
                    ClassifierBackendType.ONNX -> {
                        OutlinedTextField(
                            value = candidateLabelsText,
                            onValueChange = onCandidateLabelsChanged,
                            label = { Text("Candidate labels (comma-separated)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val parsedLabels = remember(candidateLabelsText) {
                            SessionClassificationDefaults.parseCandidateLabels(candidateLabelsText)
                        }
                        CandidateLabelChips(
                            labels = parsedLabels,
                            onRemoveLabel = { label ->
                                onCandidateLabelsChanged(
                                    SessionClassificationDefaults.removeCandidateLabel(candidateLabelsText, label),
                                )
                            },
                        )

                        if (!isModelConfigured) {
                            SetupShortcutBanner(
                                message = "Import an ONNX model and tokenizer in Model → ONNX Zero-Shot to classify this Session.",
                                buttonLabel = "Open ONNX Setup",
                                onClick = { onOpenModelSetup(ModelSubTab.ONNX_ZERO_SHOT) },
                            )
                        }
                    }
                    ClassifierBackendType.LOCAL_LLM -> {
                        LocalLlmPromptPickerSection(
                            isLocalLlmConfigured = isLocalLlmConfigured,
                            localLlmModelName = localLlmModelName,
                            availablePrompts = availablePrompts,
                            selectedPromptId = selectedPromptId,
                            onSelectPrompt = onSelectPrompt,
                            onOpenLocalLlmSetup = { onOpenModelSetup(ModelSubTab.LOCAL_LLM) },
                        )
                    }
                }

                val errorToDisplay = classificationError ?: latestRun?.lastError
                if (!errorToDisplay.isNullOrBlank()) {
                    Text(
                        text = errorToDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Button(
                    onClick = onRunClassification,
                    enabled = canRunSelectedBackend && hasUnits,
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
private fun DiscreteSessionResultsCard(
    scoredUnitCount: Int,
    invalidUnitCount: Int,
    positiveCountsByLabel: Map<String, Int>,
    selectedFilter: ClassificationResultFilter,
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
                    text = "Local LLM Predictions",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "$scoredUnitCount classified",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (invalidUnitCount > 0) {
                Text(
                    text = "$invalidUnitCount unit(s) returned invalid or unparseable LLM output.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = selectedFilter == ClassificationResultFilter.All,
                    onClick = { onSelectFilter(ClassificationResultFilter.All) },
                    label = { Text("All ($scoredUnitCount)") },
                )
                positiveCountsByLabel.forEach { (label, count) ->
                    val filter = ClassificationResultFilter.PredictedLabel(label)
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = { Text("$label ($count)") },
                    )
                }
                if (invalidUnitCount > 0) {
                    FilterChip(
                        selected = selectedFilter == ClassificationResultFilter.InvalidOutput,
                        onClick = { onSelectFilter(ClassificationResultFilter.InvalidOutput) },
                        label = { Text("Invalid ($invalidUnitCount)") },
                    )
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
) {
    val unit = classifiedUnit.unit
    val capturedText = SessionFormatters.formatTimestamp(unit.capturedAtMillis)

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
                val llmPrediction = classifiedUnit.llmPrediction
                if (llmPrediction != null) {
                    LlmPredictionDetailBlock(
                        predictedLabel = llmPrediction.predictedLabel,
                        predictedCode = llmPrediction.predictedCode,
                        parseStatus = llmPrediction.parseStatus,
                        rawOutput = llmPrediction.rawOutput,
                        classProbabilities = llmPrediction.classProbabilities,
                    )
                } else {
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
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Unit #${unit.id} · Captured: $capturedText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
