package com.screen.classifier.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SessionClassificationDefaults

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvaluationDatasetsScreen(
    uiState: EvaluationDatasetsUiState,
    onPickCsvFile: (Uri) -> Unit,
    onUpdatePendingName: (String) -> Unit,
    onConfirmImport: () -> Unit,
    onDismissPendingImport: () -> Unit,
    onOpenAddSessionsDialog: () -> Unit,
    onDismissAddSessionsDialog: () -> Unit,
    onToggleSessionSelection: (Long) -> Unit,
    onToggleSelectAllSessions: () -> Unit,
    onUpdateAddSessionsName: (String) -> Unit,
    onUpdateAddSessionsCandidateLabels: (String) -> Unit,
    onConfirmCreateSessionDataset: () -> Unit,
    onSelectDataset: (Long) -> Unit,
    onRunClassification: (Long) -> Unit,
    onRunLlmClassification: (Long, Long) -> Unit,
    onCancelClassification: (Long) -> Unit,
    onDeleteDataset: (Long) -> Unit,
    onOpenModelSetup: (ModelSubTab) -> Unit,
    onDismissMessages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var datasetToDelete by remember { mutableStateOf<EvaluationDataset?>(null) }
    var datasetToRun by remember { mutableStateOf<EvaluationDataset?>(null) }
    var selectedRunBackend by remember { mutableStateOf(ClassifierBackendType.ONNX) }
    var selectedRunPromptId by remember { mutableStateOf<Long?>(null) }

    val csvPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onPickCsvFile(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "create_dataset_header_card") {
            CreateEvaluationDatasetCard(
                isParsingFile = uiState.isParsingFile,
                hasSessions = uiState.availableSessions.isNotEmpty(),
                onImportCsvClick = {
                    csvPicker.launch(
                        arrayOf(
                            "text/csv",
                            "text/comma-separated-values",
                            "text/plain",
                            "*/*",
                        ),
                    )
                },
                onAddSessionsClick = onOpenAddSessionsDialog,
            )
        }

        if (!uiState.isAnyBackendConfigured) {
            item(key = "model_not_configured_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(imageVector = Icons.Default.Warning, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Configure an ONNX model or a Local LLM (.gguf) + Classification Prompt in the Model tab to run on-device classification.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (uiState.errorMessage != null) {
            item(key = "error_banner") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(imageVector = Icons.Default.ErrorOutline, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = uiState.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onDismissMessages) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }

        if (uiState.statusMessage != null) {
            item(key = "status_banner") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(imageVector = Icons.Default.CheckCircle, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissMessages) {
                            Text("OK")
                        }
                    }
                }
            }
        }

        item(key = "datasets_section_header") {
            Text(
                text = "Evaluation Datasets (${uiState.datasets.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (uiState.datasets.isEmpty()) {
            item(key = "empty_datasets_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "No Evaluation Datasets yet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Import an externally labeled CSV file or add captured Sessions to label ground truth and benchmark the on-device classifier.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(
                items = uiState.datasets,
                key = { dataset -> dataset.id },
            ) { dataset ->
                EvaluationDatasetCard(
                    dataset = dataset,
                    onOpen = { onSelectDataset(dataset.id) },
                    onRun = {
                        if (selectedRunPromptId == null) {
                            selectedRunPromptId = uiState.availablePrompts.firstOrNull()?.id
                        }
                        datasetToRun = dataset
                    },
                    onCancel = { onCancelClassification(dataset.id) },
                    onDelete = { datasetToDelete = dataset },
                )
            }
        }
    }

    val runningDataset = datasetToRun
    if (runningDataset != null) {
        val resolvedPromptId = selectedRunPromptId
            ?.takeIf { id -> uiState.availablePrompts.any { it.id == id } }
            ?: uiState.availablePrompts.firstOrNull()?.id
        RunEvaluationClassifierDialog(
            datasetName = runningDataset.name,
            candidateLabels = runningDataset.candidateLabels,
            selectedBackend = selectedRunBackend,
            isOnnxConfigured = uiState.isModelConfigured,
            isLocalLlmConfigured = uiState.isLocalLlmConfigured,
            localLlmModelName = uiState.localLlmModelName,
            availablePrompts = uiState.availablePrompts,
            selectedPromptId = resolvedPromptId,
            onSelectBackend = { selectedRunBackend = it },
            onSelectPrompt = { selectedRunPromptId = it },
            onOpenModelSetup = onOpenModelSetup,
            onConfirmRun = {
                when (selectedRunBackend) {
                    ClassifierBackendType.ONNX -> onRunClassification(runningDataset.id)
                    ClassifierBackendType.LOCAL_LLM -> {
                        if (resolvedPromptId != null) {
                            onRunLlmClassification(runningDataset.id, resolvedPromptId)
                        }
                    }
                }
            },
            onDismiss = { datasetToRun = null },
        )
    }

    val pending = uiState.pendingImport
    if (pending != null) {
        ConfirmCsvImportDialog(
            pending = pending,
            isSaving = uiState.isSavingImport,
            onNameChanged = onUpdatePendingName,
            onConfirm = onConfirmImport,
            onDismiss = onDismissPendingImport,
        )
    }

    val addSessions = uiState.addSessionsDialog
    if (addSessions != null) {
        AddSessionsDatasetDialog(
            dialogState = addSessions,
            sessions = uiState.availableSessions,
            onToggleSession = onToggleSessionSelection,
            onToggleSelectAll = onToggleSelectAllSessions,
            onNameChanged = onUpdateAddSessionsName,
            onCandidateLabelsChanged = onUpdateAddSessionsCandidateLabels,
            onConfirm = onConfirmCreateSessionDataset,
            onDismiss = onDismissAddSessionsDialog,
        )
    }

    val deleting = datasetToDelete
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { datasetToDelete = null },
            title = { Text("Delete Evaluation Dataset?") },
            text = {
                Text(
                    if (deleting.isSessionBacked) {
                        "Delete '${deleting.name}' and its dataset-scoped evaluation scores? Underlying Sessions and their shared ground-truth labels will be preserved."
                    } else {
                        "Delete '${deleting.name}' along with its ${deleting.unitCount} unit(s) and stored classification scores?"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        datasetToDelete = null
                        onDeleteDataset(deleting.id)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { datasetToDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CreateEvaluationDatasetCard(
    isParsingFile: Boolean,
    hasSessions: Boolean,
    onImportCsvClick: () -> Unit,
    onAddSessionsClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Create Evaluation Dataset",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Import an externally labeled UTF-8 CSV or assemble a dataset from captured Sessions to label ground truth and benchmark classifier performance.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onImportCsvClick,
                    enabled = !isParsingFile,
                    modifier = Modifier.weight(1f),
                ) {
                    if (isParsingFile) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Validating...")
                    } else {
                        Icon(
                            imageVector = Icons.Default.FileUpload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import CSV")
                    }
                }
                OutlinedButton(
                    onClick = onAddSessionsClick,
                    enabled = !isParsingFile && hasSessions,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Sessions")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationDatasetCard(
    dataset: EvaluationDataset,
    onOpen: () -> Unit,
    onRun: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val createdText = SessionFormatters.formatTimestamp(dataset.importedAtMillis)
    val unitLabel = "${dataset.unitCount} ${if (dataset.unitCount == 1) "unit" else "units"}"

    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = dataset.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        DatasetSourceBadge(dataset = dataset)
                        StatusBadge(status = dataset.classificationStatus)
                    }

                    if (!dataset.sourceFileName.isNullOrBlank() && dataset.sourceFileName != dataset.name) {
                        Text(
                            text = "File: ${dataset.sourceFileName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Text(
                        text = "$unitLabel · Labeled: ${dataset.labeledUnitCount}/${dataset.unitCount} · ${if (dataset.isSessionBacked) "Created" else "Imported"} $createdText",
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
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete ${dataset.name}",
                    )
                }
            }

            if (dataset.candidateLabels.isNotEmpty()) {
                FlowRow(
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
            }

            if (dataset.classificationStatus.isInProgress) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
            }

            if (dataset.classificationStatus == EvaluationClassificationStatus.FAILED &&
                !dataset.lastError.isNullOrBlank()
            ) {
                Text(
                    text = "Error: ${dataset.lastError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (dataset.classificationStatus == EvaluationClassificationStatus.COMPLETED ||
                    dataset.classifiedUnitCount > 0
                ) {
                    Button(onClick = onOpen) {
                        Icon(
                            imageVector = Icons.Default.Assessment,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("View Metrics")
                    }
                }
                if (dataset.classificationStatus.isInProgress) {
                    OutlinedButton(onClick = onCancel) {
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
                    if (isRerun) {
                        OutlinedButton(
                            onClick = onRun,
                            enabled = dataset.unitCount > 0,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Re-run")
                        }
                    } else {
                        Button(
                            onClick = onRun,
                            enabled = dataset.unitCount > 0,
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Run Classifier")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DatasetSourceBadge(dataset: EvaluationDataset) {
    val label = if (dataset.isSessionBacked) {
        if (dataset.sessionCount == 1) "1 Session" else "${dataset.sessionCount} Sessions"
    } else {
        "CSV"
    }
    Surface(
        color = if (dataset.isSessionBacked) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (dataset.isSessionBacked) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun StatusBadge(status: EvaluationClassificationStatus) {
    val (label, containerColor, contentColor) = when (status) {
        EvaluationClassificationStatus.NOT_CLASSIFIED -> Triple(
            "Not classified",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        EvaluationClassificationStatus.QUEUED -> Triple(
            "Queued",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        EvaluationClassificationStatus.RUNNING -> Triple(
            "Running",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        EvaluationClassificationStatus.COMPLETED -> Triple(
            "Classified",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        EvaluationClassificationStatus.CANCELLED -> Triple(
            "Cancelled",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        EvaluationClassificationStatus.FAILED -> Triple(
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

@Composable
private fun ConfirmCsvImportDialog(
    pending: PendingCsvImport,
    isSaving: Boolean,
    onNameChanged: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text("Import Evaluation Dataset") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Validated ${pending.parsed.units.size} unit(s) with candidate labels: ${pending.parsed.candidateLabels.joinToString(", ")}.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = pending.datasetName,
                    onValueChange = onNameChanged,
                    label = { Text("Dataset name") },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !isSaving && pending.datasetName.isNotBlank(),
            ) {
                Text(if (isSaving) "Importing..." else "Import")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSaving,
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun AddSessionsDatasetDialog(
    dialogState: AddSessionsDialogState,
    sessions: List<Session>,
    onToggleSession: (Long) -> Unit,
    onToggleSelectAll: () -> Unit,
    onNameChanged: (String) -> Unit,
    onCandidateLabelsChanged: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val allSelected = sessions.isNotEmpty() && sessions.all { it.id in dialogState.selectedSessionIds }
    val parsedLabels = remember(dialogState.candidateLabelsText) {
        SessionClassificationDefaults.parseCandidateLabels(dialogState.candidateLabelsText)
    }

    AlertDialog(
        onDismissRequest = { if (!dialogState.isSaving) onDismiss() },
        title = { Text("Add Sessions to Evaluation Dataset") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = dialogState.datasetName,
                    onValueChange = onNameChanged,
                    label = { Text("Dataset name") },
                    placeholder = { Text("e.g. Week 1 sessions") },
                    singleLine = true,
                    enabled = !dialogState.isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = dialogState.candidateLabelsText,
                    onValueChange = onCandidateLabelsChanged,
                    label = { Text("Candidate labels (comma-separated)") },
                    singleLine = true,
                    enabled = !dialogState.isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )

                CandidateLabelChips(
                    labels = parsedLabels,
                    onRemoveLabel = { label ->
                        onCandidateLabelsChanged(
                            SessionClassificationDefaults.removeCandidateLabel(
                                dialogState.candidateLabelsText,
                                label,
                            ),
                        )
                    },
                )

                HorizontalDivider()

                SessionMultiSelectList(
                    sessions = sessions,
                    selectedSessionIds = dialogState.selectedSessionIds,
                    allSelected = allSelected,
                    enabled = !dialogState.isSaving,
                    onToggleSelectAll = onToggleSelectAll,
                    onToggleSession = onToggleSession,
                )

                if (!dialogState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = dialogState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !dialogState.isSaving &&
                    dialogState.selectedSessionIds.isNotEmpty() &&
                    dialogState.datasetName.isNotBlank() &&
                    parsedLabels.isNotEmpty(),
            ) {
                Text(if (dialogState.isSaving) "Creating..." else "Create")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !dialogState.isSaving,
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun SessionMultiSelectList(
    sessions: List<Session>,
    selectedSessionIds: Set<Long>,
    allSelected: Boolean,
    enabled: Boolean,
    onToggleSelectAll: () -> Unit,
    onToggleSession: (Long) -> Unit,
) {
    val nowMillis = System.currentTimeMillis()

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled && sessions.isNotEmpty(), onClick = onToggleSelectAll)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = allSelected,
                onCheckedChange = { if (enabled) onToggleSelectAll() },
                enabled = enabled && sessions.isNotEmpty(),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Select All (${selectedSessionIds.size}/${sessions.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (sessions.isEmpty()) {
            Text(
                text = "No captured Sessions available.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                sessions.forEach { session ->
                    val checked = session.id in selectedSessionIds
                    val startText = SessionFormatters.formatTimestamp(session.startedAtMillis)
                    val durationText = SessionFormatters.formatDuration(session.durationMillis(nowMillis))
                    val unitCountText = "${session.contentUnitCount} ${if (session.contentUnitCount == 1) "Content Unit" else "Content Units"}"

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) { onToggleSession(session.id) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { if (enabled) onToggleSession(session.id) },
                            enabled = enabled,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Session #${session.id} · $unitCountText",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "$startText · $durationText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
