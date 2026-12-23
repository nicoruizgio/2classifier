package com.screen.classifier.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationRun
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import com.screen.classifier.domain.LabelEvaluationMetrics
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.export.EvaluationCsvExporter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvaluationDatasetDetailScreen(
    uiState: EvaluationDatasetDetailUiState,
    onSelectTab: (EvaluationDetailTab) -> Unit,
    onSelectLabelFilter: (LabelFilter) -> Unit,
    onLabelSearchQueryChanged: (String) -> Unit,
    onToggleShowPredictionsOnLabelTab: (Boolean) -> Unit,
    onSetUnitGroundTruthLabels: (EvaluationLabelableUnit, List<String>) -> Unit,
    onToggleUnitGroundTruthLabel: (EvaluationLabelableUnit, String) -> Unit,
    onClearUnitGroundTruth: (EvaluationLabelableUnit) -> Unit,
    onOpenEditCandidateLabelsDialog: () -> Unit,
    onDismissEditCandidateLabelsDialog: () -> Unit,
    onUpdateEditCandidateLabelsText: (String) -> Unit,
    onConfirmEditCandidateLabels: () -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onOpenEditSessionsDialog: () -> Unit,
    onDismissEditSessionsDialog: () -> Unit,
    onToggleEditSessionSelection: (Long) -> Unit,
    onToggleEditSelectAllSessions: () -> Unit,
    onConfirmEditSessions: () -> Unit,
    onSelectBackend: (ClassifierBackendType) -> Unit,
    onSelectPrompt: (Long?) -> Unit,
    onSelectRun: (Long) -> Unit,
    onDeleteRun: (Long) -> Unit,
    onOpenErrorDrillDown: (ConfusionOutcome, String?) -> Unit,
    onOpenInvalidOutputsDrillDown: () -> Unit,
    onCloseErrorDrillDown: () -> Unit,
    onDrillDownOutcomeChanged: (ConfusionOutcome) -> Unit,
    onDrillDownShowInvalidChanged: (Boolean) -> Unit,
    onDrillDownLabelChanged: (String?) -> Unit,
    onDrillDownSearchQueryChanged: (String) -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
    onOpenModelSetup: (ModelSubTab) -> Unit,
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

    var editingUnit by remember { mutableStateOf<EvaluationLabelableUnit?>(null) }
    var showRunClassifierDialog by remember { mutableStateOf(false) }
    var runPendingDeletion by remember { mutableStateOf<EvaluationRun?>(null) }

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

    val labelListState = rememberLazyListState()
    val metricsListState = rememberLazyListState()
    val collapseThresholdPx = with(LocalDensity.current) { 48.dp.toPx() }
    val headerScrollState = remember(dataset.id, collapseThresholdPx) {
        CollapsibleHeaderScrollState(collapseThresholdPx = collapseThresholdPx)
    }

    val activeListState = when (uiState.selectedTab) {
        EvaluationDetailTab.LABEL -> labelListState
        EvaluationDetailTab.METRICS -> metricsListState
    }

    LaunchedEffect(dataset.id, uiState.selectedTab) {
        headerScrollState.syncToScrollPosition(
            firstVisibleItemIndex = activeListState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = activeListState.firstVisibleItemScrollOffset,
        )
    }

    val nestedScrollConnection = remember(headerScrollState, activeListState) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                headerScrollState.onPostScroll(
                    consumedY = consumed.y,
                    availableY = available.y,
                    firstVisibleItemIndex = activeListState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = activeListState.firstVisibleItemScrollOffset,
                )
                return Offset.Zero
            }
        }
    }

    if (activeDrillDown != null) {
        ErrorDrillDownView(
            sourceName = dataset.name,
            drillDown = activeDrillDown,
            isDiscreteRun = uiState.isSelectedRunDiscrete,
            threshold = uiState.confidenceThreshold,
            availableLabels = uiState.summary?.perLabel?.map { it.label } ?: dataset.candidateLabels,
            filteredUnits = uiState.drillDownUnits,
            fpCount = uiState.drillDownFpCount,
            fnCount = uiState.drillDownFnCount,
            invalidCount = uiState.drillDownInvalidCount,
            onClose = onCloseErrorDrillDown,
            onThresholdChanged = onThresholdChanged,
            onOutcomeChanged = onDrillDownOutcomeChanged,
            onShowInvalidChanged = onDrillDownShowInvalidChanged,
            onLabelChanged = onDrillDownLabelChanged,
            onSearchQueryChanged = onDrillDownSearchQueryChanged,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(nestedScrollConnection),
    ) {
        CompactEvaluationHeader(
            dataset = dataset,
            labeledCount = uiState.labeledUnitCount,
            scoredCount = uiState.scoredUnitCount,
            totalCount = uiState.allLabelableUnits.size,
            unfinishedEvaluationNotice = uiState.unfinishedEvaluationNotice,
            collapsed = headerScrollState.isCollapsed,
            onToggleCollapsed = { headerScrollState.toggleCollapsed() },
            onEditCandidateLabels = onOpenEditCandidateLabelsDialog,
            onEditSessions = onOpenEditSessionsDialog,
            onRunClassification = { showRunClassifierDialog = true },
            onCancelClassification = onCancelClassification,
        )

        val tabs = EvaluationDetailTab.entries
        val selectedTabIndex = tabs.indexOf(uiState.selectedTab).coerceAtLeast(0)
        PrimaryTabRow(selectedTabIndex = selectedTabIndex) {
            tabs.forEach { tab ->
                val title = when (tab) {
                    EvaluationDetailTab.LABEL -> "Label (${uiState.allLabelableUnits.size})"
                    EvaluationDetailTab.METRICS -> "Metrics"
                }
                Tab(
                    selected = uiState.selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    text = { Text(title) },
                )
            }
        }

        when (uiState.selectedTab) {
            EvaluationDetailTab.LABEL -> {
                EvaluationLabelTabContent(
                    uiState = uiState,
                    dataset = dataset,
                    listState = labelListState,
                    onSelectLabelFilter = onSelectLabelFilter,
                    onLabelSearchQueryChanged = onLabelSearchQueryChanged,
                    onToggleShowPredictions = onToggleShowPredictionsOnLabelTab,
                    onSetUnitGroundTruthLabels = onSetUnitGroundTruthLabels,
                    onToggleUnitGroundTruthLabel = onToggleUnitGroundTruthLabel,
                    onClearUnitGroundTruth = onClearUnitGroundTruth,
                    onEditUnitCustomLabels = { unit -> editingUnit = unit },
                    onDismissFeedback = onDismissFeedback,
                    modifier = Modifier.weight(1f),
                )
            }
            EvaluationDetailTab.METRICS -> {
                EvaluationMetricsTabContent(
                    uiState = uiState,
                    dataset = dataset,
                    listState = metricsListState,
                    onSelectRun = onSelectRun,
                    onRequestDeleteRun = { run -> runPendingDeletion = run },
                    onThresholdChanged = onThresholdChanged,
                    onOpenErrorDrillDown = onOpenErrorDrillDown,
                    onOpenInvalidOutputsDrillDown = onOpenInvalidOutputsDrillDown,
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
                    onDismissFeedback = onDismissFeedback,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showRunClassifierDialog) {
        RunEvaluationClassifierDialog(
            datasetName = dataset.name,
            candidateLabels = dataset.candidateLabels,
            selectedBackend = uiState.selectedBackend,
            isOnnxConfigured = uiState.isModelConfigured,
            isLocalLlmConfigured = uiState.isLocalLlmConfigured,
            localLlmModelName = uiState.localLlmModelName,
            availablePrompts = uiState.availablePrompts,
            selectedPromptId = uiState.selectedPromptId,
            onSelectBackend = onSelectBackend,
            onSelectPrompt = { promptId -> onSelectPrompt(promptId) },
            onOpenModelSetup = onOpenModelSetup,
            onConfirmRun = onRunClassification,
            onDismiss = { showRunClassifierDialog = false },
        )
    }

    val runToDelete = runPendingDeletion
    if (runToDelete != null) {
        AlertDialog(
            onDismissRequest = { runPendingDeletion = null },
            title = { Text("Delete Evaluation Run?") },
            text = {
                Text(
                    "Delete this ${if (runToDelete.isLlm) "Local LLM" else "ONNX"} Evaluation Run (${runToDelete.modelName}) and its stored predictions? Ground-truth labels will be preserved.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        runPendingDeletion = null
                        onDeleteRun(runToDelete.id)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { runPendingDeletion = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    val unitToEdit = editingUnit
    if (unitToEdit != null) {
        EditEvaluationUnitGroundTruthDialog(
            unit = unitToEdit,
            onSave = { labels ->
                editingUnit = null
                onSetUnitGroundTruthLabels(unitToEdit, labels)
            },
            onDismiss = { editingUnit = null },
        )
    }

    val editLabels = uiState.editCandidateLabelsDialog
    if (editLabels != null) {
        val parsedLabels = remember(editLabels.labelsText) {
            SessionClassificationDefaults.parseCandidateLabels(editLabels.labelsText)
        }
        AlertDialog(
            onDismissRequest = { if (!editLabels.isSaving) onDismissEditCandidateLabelsDialog() },
            title = { Text("Edit Candidate Labels") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Candidate labels drive quick-label chips and the next classification run.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = editLabels.labelsText,
                        onValueChange = onUpdateEditCandidateLabelsText,
                        label = { Text("Candidate labels (comma-separated)") },
                        singleLine = true,
                        enabled = !editLabels.isSaving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    CandidateLabelChips(
                        labels = parsedLabels,
                        onRemoveLabel = { label ->
                            onUpdateEditCandidateLabelsText(
                                SessionClassificationDefaults.removeCandidateLabel(
                                    editLabels.labelsText,
                                    label,
                                ),
                            )
                        },
                    )
                    if (!editLabels.errorMessage.isNullOrBlank()) {
                        Text(
                            text = editLabels.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmEditCandidateLabels,
                    enabled = !editLabels.isSaving && parsedLabels.isNotEmpty(),
                ) {
                    Text(if (editLabels.isSaving) "Saving..." else "Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissEditCandidateLabelsDialog,
                    enabled = !editLabels.isSaving,
                ) {
                    Text("Cancel")
                }
            },
        )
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

internal class CollapsibleHeaderScrollState(
    private val collapseThresholdPx: Float,
    initialCollapsed: Boolean = false,
) {
    var isCollapsed by mutableStateOf(initialCollapsed)
        private set

    private var downwardScrollSinceExpandPx = 0f

    fun toggleCollapsed() {
        isCollapsed = !isCollapsed
        downwardScrollSinceExpandPx = 0f
    }

    fun syncToScrollPosition(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
    ) {
        downwardScrollSinceExpandPx = 0f
        isCollapsed = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > collapseThresholdPx
    }

    fun onPostScroll(
        consumedY: Float,
        availableY: Float,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
    ) {
        if (consumedY < 0f) {
            if (!isCollapsed) {
                downwardScrollSinceExpandPx += -consumedY
                val pastTopThreshold = firstVisibleItemIndex > 0 ||
                    firstVisibleItemScrollOffset >= collapseThresholdPx
                if (downwardScrollSinceExpandPx >= collapseThresholdPx && pastTopThreshold) {
                    isCollapsed = true
                    downwardScrollSinceExpandPx = 0f
                }
            }
        } else if (consumedY > 0f || availableY > 0f) {
            downwardScrollSinceExpandPx = 0f
            val isAtTop = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0
            if (isCollapsed && isAtTop) {
                isCollapsed = false
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactEvaluationHeader(
    dataset: EvaluationDataset,
    labeledCount: Int,
    scoredCount: Int,
    totalCount: Int,
    unfinishedEvaluationNotice: UnfinishedEvaluationNotice?,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onEditCandidateLabels: () -> Unit,
    onEditSessions: () -> Unit,
    onRunClassification: () -> Unit,
    onCancelClassification: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleCollapsed)
                    .padding(
                        horizontal = 16.dp,
                        vertical = if (collapsed) 8.dp else 10.dp,
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = dataset.name,
                    style = if (collapsed) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (collapsed) {
                    Text(
                        text = "Labeled $labeledCount/$totalCount",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else {
                    DatasetSourceBadge(dataset = dataset)
                }
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    contentDescription = if (collapsed) "Expand dataset header" else "Collapse dataset header",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(
                visible = !collapsed,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Labeled: $labeledCount / $totalCount · Scored: $scoredCount / $totalCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            dataset.candidateLabels.forEach { label ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        TextButton(
                            onClick = onEditCandidateLabels,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Labels", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    if (dataset.classificationStatus.isInProgress) {
                        val progressText = if (dataset.classificationStatus == EvaluationClassificationStatus.QUEUED) {
                            "Queued for on-device classification..."
                        } else {
                            "Classifying ${dataset.classifiedUnitCount} / $totalCount units..."
                        }
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.labelSmall,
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

                    if (unfinishedEvaluationNotice != null) {
                        Text(
                            text = unfinishedEvaluationNotice.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (unfinishedEvaluationNotice.isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        if (unfinishedEvaluationNotice.earlierResultsNote != null) {
                            Text(
                                text = unfinishedEvaluationNotice.earlierResultsNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (dataset.classificationStatus.isInProgress) {
                            OutlinedButton(
                                onClick = onCancelClassification,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Cancel,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Cancel", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            val isRerun = dataset.classificationStatus == EvaluationClassificationStatus.COMPLETED ||
                                dataset.classificationStatus == EvaluationClassificationStatus.FAILED ||
                                dataset.classificationStatus == EvaluationClassificationStatus.CANCELLED
                            OutlinedButton(
                                onClick = onRunClassification,
                                enabled = totalCount > 0,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = if (isRerun) Icons.Default.Refresh else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isRerun) "Re-run Classifier" else "Run Classifier",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        if (dataset.isSessionBacked) {
                            OutlinedButton(
                                onClick = onEditSessions,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Edit Sessions", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            if (collapsed && dataset.classificationStatus.isInProgress) {
                if (dataset.classificationStatus == EvaluationClassificationStatus.QUEUED) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { dataset.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EvaluationLabelTabContent(
    uiState: EvaluationDatasetDetailUiState,
    dataset: EvaluationDataset,
    listState: LazyListState,
    onSelectLabelFilter: (LabelFilter) -> Unit,
    onLabelSearchQueryChanged: (String) -> Unit,
    onToggleShowPredictions: (Boolean) -> Unit,
    onSetUnitGroundTruthLabels: (EvaluationLabelableUnit, List<String>) -> Unit,
    onToggleUnitGroundTruthLabel: (EvaluationLabelableUnit, String) -> Unit,
    onClearUnitGroundTruth: (EvaluationLabelableUnit) -> Unit,
    onEditUnitCustomLabels: (EvaluationLabelableUnit) -> Unit,
    onDismissFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val taggingLabels = uiState.taggingLabels.ifEmpty {
        dataset.candidateLabels.ifEmpty { SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (uiState.actionError != null) {
            item(key = "label_action_error") {
                FeedbackBanner(
                    message = uiState.actionError,
                    isError = true,
                    onDismiss = onDismissFeedback,
                )
            }
        }

        if (uiState.exportMessage != null) {
            item(key = "label_status_message") {
                FeedbackBanner(
                    message = uiState.exportMessage,
                    isError = false,
                    onDismiss = onDismissFeedback,
                )
            }
        }

        item(key = "label_filter_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = uiState.labelFilter == LabelFilter.ALL,
                    onClick = { onSelectLabelFilter(LabelFilter.ALL) },
                    label = { Text("All (${uiState.allLabelableUnits.size})") },
                )
                FilterChip(
                    selected = uiState.labelFilter == LabelFilter.UNLABELED,
                    onClick = { onSelectLabelFilter(LabelFilter.UNLABELED) },
                    label = { Text("Unlabeled (${uiState.unlabeledUnitCount})") },
                )
                FilterChip(
                    selected = uiState.labelFilter == LabelFilter.LABELED,
                    onClick = { onSelectLabelFilter(LabelFilter.LABELED) },
                    label = { Text("Labeled (${uiState.labeledUnitCount})") },
                )
            }
        }

        item(key = "label_search_bar") {
            OutlinedTextField(
                value = uiState.labelSearchQuery,
                onValueChange = onLabelSearchQueryChanged,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        if (dataset.isSessionBacked) {
                            "Search text or @author..."
                        } else {
                            "Search text..."
                        },
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search units",
                    )
                },
                trailingIcon = {
                    if (uiState.labelSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { onLabelSearchQueryChanged("") }) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear search",
                            )
                        }
                    }
                },
            )
        }

        item(key = "label_show_predictions_toggle") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Show predictions & scores",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (uiState.showPredictionsOnLabelTab) {
                            "Showing classifier scores on scored units"
                        } else {
                            "Hidden to prevent labeling bias"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = uiState.showPredictionsOnLabelTab,
                    onCheckedChange = onToggleShowPredictions,
                )
            }
        }

        if (uiState.allLabelableUnits.isEmpty()) {
            item(key = "label_empty_dataset") {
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
                            text = "No units in this Evaluation Dataset",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (dataset.isSessionBacked) {
                                "Use Edit Sessions above to add captured Sessions to this Evaluation Dataset."
                            } else {
                                "This CSV Evaluation Dataset has no rows."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else if (uiState.filteredLabelableUnits.isEmpty()) {
            item(key = "label_empty_filter") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "No units match the current filter or search.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(
                items = uiState.filteredLabelableUnits,
                key = { unit -> "label_unit_${if (unit.isSessionUnit) "s" else "c"}_${unit.id}" },
            ) { unit ->
                EvaluationLabelableUnitCard(
                    unit = unit,
                    taggingLabels = taggingLabels,
                    showPredictions = uiState.showPredictionsOnLabelTab,
                    threshold = uiState.confidenceThreshold,
                    onSetGroundTruthLabels = { labels -> onSetUnitGroundTruthLabels(unit, labels) },
                    onToggleGroundTruthLabel = { label -> onToggleUnitGroundTruthLabel(unit, label) },
                    onClearGroundTruth = { onClearUnitGroundTruth(unit) },
                    onEditCustomLabels = { onEditUnitCustomLabels(unit) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationLabelableUnitCard(
    unit: EvaluationLabelableUnit,
    taggingLabels: List<String>,
    showPredictions: Boolean,
    threshold: Float,
    onSetGroundTruthLabels: (List<String>) -> Unit,
    onToggleGroundTruthLabel: (String) -> Unit,
    onClearGroundTruth: () -> Unit,
    onEditCustomLabels: () -> Unit,
) {
    val isSingleLabelMode = taggingLabels.size == 1

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (unit.isSessionUnit) {
                    val contentType = unit.contentType ?: ContentType.FEED_POST
                    val badgeContainer = when (contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.primaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.secondaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                    val badgeContent = when (contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.onPrimaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.onSecondaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.onTertiaryContainer
                    }
                    Surface(
                        color = badgeContainer,
                        contentColor = badgeContent,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = contentType.displayLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = "Session #${unit.sessionId}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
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
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = "Row #${(unit.rowIndex ?: 0) + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = unit.text,
                style = MaterialTheme.typography.bodyMedium,
            )

            if (showPredictions && unit.isScored) {
                Spacer(modifier = Modifier.height(8.dp))
                val llmPrediction = unit.llmPrediction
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
                        unit.scoresByLabel.entries
                            .sortedByDescending { it.value }
                            .forEach { (label, probability) ->
                                val isPositive = probability >= threshold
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
                                            label,
                                            probability,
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

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when {
                        !unit.isLabeled -> "Ground Truth: Unlabeled"
                        unit.groundTruthLabels.isEmpty() -> "Ground Truth: None / Negative"
                        else -> "Ground Truth: ${unit.groundTruthLabels.joinToString(", ")}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (unit.isLabeled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (unit.isLabeled) {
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
                    val isMarkedPositive = unit.isLabeled &&
                        unit.groundTruthLabels.any { it.equals(primaryLabel, ignoreCase = true) }
                    val isMarkedNegative = unit.isExplicitNegative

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
                    val isMarkedNegative = unit.isExplicitNegative
                    taggingLabels.forEach { label ->
                        val isSelected = unit.isLabeled &&
                            unit.groundTruthLabels.any { it.equals(label, ignoreCase = true) }
                        FilterChip(
                            selected = isSelected,
                            onClick = { onToggleGroundTruthLabel(label) },
                            label = { Text(label) },
                        )
                    }
                    FilterChip(
                        selected = isMarkedNegative,
                        onClick = { onSetGroundTruthLabels(emptyList()) },
                        label = { Text("None / Negative") },
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            val footerText = if (unit.isSessionUnit && unit.capturedAtMillis != null) {
                "Unit #${unit.id} · Captured: ${SessionFormatters.formatTimestamp(unit.capturedAtMillis)}"
            } else {
                "Unit #${unit.id}"
            }
            Text(
                text = footerText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EditEvaluationUnitGroundTruthDialog(
    unit: EvaluationLabelableUnit,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var labelsText by remember(unit.id, unit.isLabeled, unit.groundTruthLabels) {
        mutableStateOf(
            if (unit.isLabeled) unit.groundTruthLabels.joinToString(", ") else "",
        )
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
                    placeholder = { Text("e.g. politics, economy") },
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

@Composable
private fun EvaluationMetricsTabContent(
    uiState: EvaluationDatasetDetailUiState,
    dataset: EvaluationDataset,
    listState: LazyListState,
    onSelectRun: (Long) -> Unit,
    onRequestDeleteRun: (EvaluationRun) -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onOpenErrorDrillDown: (ConfusionOutcome, String?) -> Unit,
    onOpenInvalidOutputsDrillDown: () -> Unit,
    onSavePredictionsCsv: () -> Unit,
    onSharePredictionsCsv: () -> Unit,
    onSaveSummaryCsv: () -> Unit,
    onShareSummaryCsv: () -> Unit,
    onDismissFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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

        if (uiState.runs.isNotEmpty()) {
            item(key = "evaluation_run_switcher") {
                EvaluationRunSwitcherCard(
                    runs = uiState.runs,
                    selectedRun = uiState.selectedRun,
                    onSelectRun = onSelectRun,
                    onRequestDeleteRun = onRequestDeleteRun,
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
                            text = "No evaluated units yet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Label units on the Label tab and run the on-device classifier to view TP/FP/TN/FN confusion matrices, Precision, Recall, F1, and error drill-down.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            val summary = uiState.summary!!

            if (summary.isDiscrete) {
                item(key = "discrete_llm_summary_card") {
                    DiscreteLlmSummaryCard(
                        selectedRun = uiState.selectedRun,
                        summary = summary,
                        totalUnitCount = dataset.unitCount,
                        onInspectInvalidOutputs = onOpenInvalidOutputsDrillDown,
                    )
                }
            } else {
                item(key = "threshold_slider_card") {
                    EvaluationThresholdCard(
                        threshold = uiState.confidenceThreshold,
                        evaluatedUnitCount = summary.evaluatedUnitCount,
                        totalUnitCount = dataset.unitCount,
                        onThresholdChanged = onThresholdChanged,
                    )
                }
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
                    isDiscreteRun = summary.isDiscrete,
                    threshold = uiState.confidenceThreshold,
                    onSavePredictionsCsv = onSavePredictionsCsv,
                    onSharePredictionsCsv = onSharePredictionsCsv,
                    onSaveSummaryCsv = onSaveSummaryCsv,
                    onShareSummaryCsv = onShareSummaryCsv,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationRunSwitcherCard(
    runs: List<EvaluationRun>,
    selectedRun: EvaluationRun?,
    onSelectRun: (Long) -> Unit,
    onRequestDeleteRun: (EvaluationRun) -> Unit,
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
                    text = "Evaluation Runs (${runs.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (selectedRun != null) {
                    IconButton(
                        onClick = { onRequestDeleteRun(selectedRun) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete selected Evaluation Run",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                runs.forEachIndexed { index, run ->
                    val isSelected = run.id == selectedRun?.id
                    val backendTag = if (run.isLlm) "LLM" else "ONNX"
                    val summaryLabel = if (run.isLlm) {
                        run.promptName?.takeIf { it.isNotBlank() } ?: run.modelName
                    } else {
                        run.modelName
                    }
                    val runLabel = "#${runs.size - index} · $backendTag · $summaryLabel"
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectRun(run.id) },
                        label = { Text(runLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            if (selectedRun != null) {
                val timestamp = selectedRun.completedAtMillis ?: selectedRun.createdAtMillis
                val backendLabel = if (selectedRun.isLlm) "Local LLM" else "ONNX Zero-Shot"
                val detailLine = if (selectedRun.isLlm) {
                    val promptSummary = selectedRun.promptName?.takeIf { it.isNotBlank() } ?: "Prompt"
                    val classesSummary = selectedRun.promptClasses.joinToString(", ") { "${it.label}: ${it.code}" }
                    "$backendLabel · ${selectedRun.modelName} · $promptSummary ($classesSummary)"
                } else {
                    "$backendLabel · ${selectedRun.modelName} · Labels: ${selectedRun.effectiveLabels.joinToString(", ")}"
                }
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Run at ${SessionFormatters.formatTimestamp(timestamp)} · ${selectedRun.processedUnits}/${selectedRun.totalUnits} units",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiscreteLlmSummaryCard(
    selectedRun: EvaluationRun?,
    summary: EvaluationSummaryMetrics,
    totalUnitCount: Int,
    onInspectInvalidOutputs: () -> Unit,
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
                    text = "Discrete Local LLM Metrics",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = "No threshold",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = "Evaluated ${summary.evaluatedUnitCount} / $totalUnitCount labeled units with valid discrete predictions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val negativeBaseline = selectedRun?.negativeClassLabel?.takeIf { it.isNotBlank() }
            if (negativeBaseline != null) {
                Text(
                    text = "Negative / baseline class alignment: \"$negativeBaseline\"",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (summary.totalInvalidCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Invalid / Unparseable Outputs: ${summary.totalInvalidCount}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Invalid output: ${summary.invalidOutputCount} · Inference errors: ${summary.inferenceErrorCount} (excluded from TP/FP/TN/FN)",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        TextButton(onClick = onInspectInvalidOutputs) {
                            Text("Inspect")
                        }
                    }
                }
            } else {
                Text(
                    text = "Invalid / unparseable outputs: 0",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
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
                    text = "Recomputes metrics live from stored raw scores ($evaluatedUnitCount/$totalUnitCount evaluated)",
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
    isDiscreteRun: Boolean,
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
                text = if (isDiscreteRun) {
                    "Exports use the selected Local LLM Evaluation Run (includes predicted code, label, parse status, and raw output)."
                } else {
                    "Exports use the selected ONNX Evaluation Run at confidence threshold $thresholdStr."
                },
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
    isDiscreteRun: Boolean,
    threshold: Float,
    availableLabels: List<String>,
    filteredUnits: List<EvaluationUnitOutcome>,
    fpCount: Int,
    fnCount: Int,
    invalidCount: Int,
    onClose: () -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onOutcomeChanged: (ConfusionOutcome) -> Unit,
    onShowInvalidChanged: (Boolean) -> Unit,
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
                        text = if (drillDown.showInvalidOutputs) {
                            "Invalid / Unparseable Outputs"
                        } else {
                            "${drillDown.outcome.displayLabel}s"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (drillDown.showInvalidOutputs) {
                            "$sourceName · Local LLM output inspection"
                        } else {
                            "$sourceName · ${drillDown.selectedLabel ?: "All labels"}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (!isDiscreteRun) {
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
        }

        item(key = "drilldown_outcome_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !drillDown.showInvalidOutputs && drillDown.outcome == ConfusionOutcome.FALSE_POSITIVE,
                    onClick = { onOutcomeChanged(ConfusionOutcome.FALSE_POSITIVE) },
                    label = { Text("False Positives ($fpCount)") },
                )
                FilterChip(
                    selected = !drillDown.showInvalidOutputs && drillDown.outcome == ConfusionOutcome.FALSE_NEGATIVE,
                    onClick = { onOutcomeChanged(ConfusionOutcome.FALSE_NEGATIVE) },
                    label = { Text("False Negatives ($fnCount)") },
                )
                if (isDiscreteRun) {
                    FilterChip(
                        selected = drillDown.showInvalidOutputs,
                        onClick = { onShowInvalidChanged(true) },
                        label = { Text("Invalid Outputs ($invalidCount)") },
                    )
                }
            }
        }

        if (!drillDown.showInvalidOutputs && availableLabels.size > 1) {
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
                placeholder = {
                    Text(
                        if (isDiscreteRun) {
                            "Filter by text, label, or raw LLM output"
                        } else {
                            "Filter misclassified units by text or label"
                        },
                    )
                },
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
                            text = if (drillDown.showInvalidOutputs) {
                                "No invalid or unparseable LLM outputs match the current filter."
                            } else {
                                "No ${drillDown.outcome.displayLabel.lowercase()}s match the current filter."
                            },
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
                    showInvalidOutputs = drillDown.showInvalidOutputs,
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
    showInvalidOutputs: Boolean = false,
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
                    val badgeText = if (showInvalidOutputs) {
                        unit.parseStatus?.name ?: "INVALID"
                    } else {
                        val matchingLabels = unit.outcomesByLabel.entries
                            .filter { (label, outcome) ->
                                outcome == activeOutcome &&
                                    (activeLabel == null || label.equals(activeLabel, ignoreCase = true))
                            }
                            .map { it.key }
                        if (matchingLabels.isEmpty()) {
                            activeOutcome.shortCode
                        } else {
                            "${activeOutcome.shortCode}: ${matchingLabels.joinToString(", ")}"
                        }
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
                        text = "None / Negative",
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

            val parseStatus = unit.parseStatus
            if (parseStatus != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Local LLM Prediction",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LlmPredictionDetailBlock(
                        predictedLabel = unit.predictedLabels.firstOrNull(),
                        predictedCode = unit.predictedCode,
                        parseStatus = parseStatus,
                        rawOutput = unit.rawOutput,
                        classProbabilities = unit.classProbabilities,
                    )
                }
            }

            if (unit.scoresByLabel.isNotEmpty()) {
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
