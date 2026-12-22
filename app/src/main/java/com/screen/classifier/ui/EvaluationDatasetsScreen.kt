package com.screen.classifier.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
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
import androidx.compose.material3.CircularProgressIndicator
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
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvaluationDatasetsScreen(
    uiState: EvaluationDatasetsUiState,
    onPickCsvFile: (Uri) -> Unit,
    onUpdatePendingName: (String) -> Unit,
    onUpdatePendingTemplate: (String) -> Unit,
    onConfirmImport: () -> Unit,
    onDismissPendingImport: () -> Unit,
    onSelectDataset: (Long) -> Unit,
    onRunClassification: (Long) -> Unit,
    onCancelClassification: (Long) -> Unit,
    onDeleteDataset: (Long) -> Unit,
    onDismissMessages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var datasetToDelete by remember { mutableStateOf<EvaluationDataset?>(null) }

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
        item(key = "import_header_card") {
            ImportEvaluationDatasetCard(
                isParsingFile = uiState.isParsingFile,
                onImportClick = {
                    csvPicker.launch(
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

        if (!uiState.isModelConfigured) {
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
                            text = "Import an ONNX model and tokenizer in the Model tab to run on-device classification on Evaluation Datasets.",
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
                            text = "No Evaluation Datasets imported yet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Import a UTF-8 CSV file with 'text' and 'labels' columns to benchmark the on-device classifier.",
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
                    isModelConfigured = uiState.isModelConfigured,
                    onOpen = { onSelectDataset(dataset.id) },
                    onRun = { onRunClassification(dataset.id) },
                    onCancel = { onCancelClassification(dataset.id) },
                    onDelete = { datasetToDelete = dataset },
                )
            }
        }
    }

    val pending = uiState.pendingImport
    if (pending != null) {
        ConfirmCsvImportDialog(
            pending = pending,
            isSaving = uiState.isSavingImport,
            onNameChanged = onUpdatePendingName,
            onTemplateChanged = onUpdatePendingTemplate,
            onConfirm = onConfirmImport,
            onDismiss = onDismissPendingImport,
        )
    }

    val deleting = datasetToDelete
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { datasetToDelete = null },
            title = { Text("Delete Evaluation Dataset?") },
            text = {
                Text(
                    "Delete '${deleting.name}' along with its ${deleting.unitCount} unit(s) and stored classification scores?",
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
private fun ImportEvaluationDatasetCard(
    isParsingFile: Boolean,
    onImportClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Import Evaluation Dataset CSV",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "UTF-8 CSV with 'text' and 'labels' columns. Supports binary labels (0/1, true/false, empty/political) and multi-label semicolon-separated names (e.g., political;economy).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onImportClick,
                enabled = !isParsingFile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isParsingFile) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Validating CSV...")
                } else {
                    Icon(imageVector = Icons.Default.FileUpload, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Select CSV File")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationDatasetCard(
    dataset: EvaluationDataset,
    isModelConfigured: Boolean,
    onOpen: () -> Unit,
    onRun: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val importedText = SessionFormatters.formatTimestamp(dataset.importedAtMillis)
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = dataset.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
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
                        text = "$unitLabel · Imported $importedText",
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
                            enabled = isModelConfigured,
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
                            enabled = isModelConfigured,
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
    onTemplateChanged: (String) -> Unit,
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
                OutlinedTextField(
                    value = pending.hypothesisTemplate,
                    onValueChange = onTemplateChanged,
                    label = { Text("NLI hypothesis template") },
                    supportingText = { Text("Use {} where each candidate label is inserted.") },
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
