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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.StoredModelFile
import com.screen.classifier.domain.SessionClassificationDefaults
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelSetupScreen(
    uiState: ModelSetupUiState,
    onImportOnnxModel: (Uri) -> Unit,
    onImportTokenizer: (Uri) -> Unit,
    onImportConfig: (Uri) -> Unit,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onRefresh: () -> Unit,
    onClearFiles: () -> Unit,
    onTestTextChanged: (String) -> Unit,
    onCandidateLabelsChanged: (String) -> Unit,
    onRunTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showClearDialog by remember { mutableStateOf(false) }

    val onnxPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportOnnxModel(uri)
    }

    val tokenizerPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportTokenizer(uri)
    }

    val configPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportConfig(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "model_status_card") {
            ModelStatusCard(
                status = uiState.classifierStatus,
                isImporting = uiState.isImporting,
                importMessage = uiState.importMessage,
                canLoad = uiState.storage.isComplete,
                onLoadModel = onLoadModel,
                onUnloadModel = onUnloadModel,
                onRefresh = onRefresh,
            )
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
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(imageVector = Icons.Default.ErrorOutline, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        item(key = "local_files_card") {
            LocalModelFilesCard(
                modelsDirectoryPath = uiState.storage.modelsDirectoryPath,
                onnxModel = uiState.storage.onnxModel,
                tokenizer = uiState.storage.tokenizer,
                config = uiState.storage.config,
                isBusy = uiState.isImporting || uiState.classifierStatus is ClassifierStatus.Loading,
                onPickOnnx = { onnxPicker.launch(arrayOf("*/*")) },
                onPickTokenizer = { tokenizerPicker.launch(arrayOf("*/*")) },
                onPickConfig = { configPicker.launch(arrayOf("application/json", "*/*")) },
                onClearFiles = { showClearDialog = true },
            )
        }

        item(key = "single_text_test_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Offline Zero-Shot Test",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Test single-text multilingual classification strictly on-device using the loaded ONNX model and SentencePiece tokenizer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AssistChip(
                            onClick = {
                                onTestTextChanged(
                                    "The parliament voted today on a new tax reform bill proposed by the prime minister.",
                                )
                            },
                            label = { Text("EN Political") },
                        )
                        AssistChip(
                            onClick = {
                                onTestTextChanged(
                                    "El congreso aprobó la nueva reforma electoral tras un intenso debate entre los partidos políticos.",
                                )
                            },
                            label = { Text("ES Political") },
                        )
                        AssistChip(
                            onClick = {
                                onTestTextChanged(
                                    "I baked a chocolate cake with strawberries for my sister's birthday.",
                                )
                            },
                            label = { Text("Non-Political") },
                        )
                    }

                    OutlinedTextField(
                        value = uiState.testText,
                        onValueChange = onTestTextChanged,
                        label = { Text("Input text") },
                        placeholder = { Text("Paste a caption or comment in any language...") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = uiState.candidateLabelsText,
                        onValueChange = onCandidateLabelsChanged,
                        label = { Text("Candidate labels (comma-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val parsedLabels = remember(uiState.candidateLabelsText) {
                        SessionClassificationDefaults.parseCandidateLabels(uiState.candidateLabelsText)
                    }
                    CandidateLabelChips(
                        labels = parsedLabels,
                        onRemoveLabel = { label ->
                            onCandidateLabelsChanged(
                                SessionClassificationDefaults.removeCandidateLabel(uiState.candidateLabelsText, label),
                            )
                        },
                    )

                    Button(
                        onClick = onRunTest,
                        enabled = uiState.storage.isComplete &&
                            !uiState.isImporting &&
                            !uiState.isRunningTest &&
                            uiState.classifierStatus !is ClassifierStatus.Loading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (uiState.isRunningTest) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Running on-device inference...")
                        } else {
                            Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Run Offline Classification")
                        }
                    }

                    val result = uiState.lastResult
                    if (result != null) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Entailment Probabilities",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            uiState.lastInferenceDurationMs?.let { duration ->
                                Text(
                                    text = "${duration} ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        result.scores.sortedByDescending { it.probability }.forEach { item ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%.4f (%.1f%%)",
                                            item.probability,
                                            item.probability * 100f,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { item.probability.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Remove local model files?") },
            text = {
                Text("This deletes the imported ONNX model, tokenizer, and config from the app's local storage directory.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearFiles()
                    },
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ModelStatusCard(
    status: ClassifierStatus,
    isImporting: Boolean,
    importMessage: String?,
    canLoad: Boolean,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onRefresh: () -> Unit,
) {
    val containerColor = when (status) {
        is ClassifierStatus.Loaded -> MaterialTheme.colorScheme.primaryContainer
        is ClassifierStatus.Error -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (status) {
        is ClassifierStatus.Loaded -> MaterialTheme.colorScheme.onPrimaryContainer
        is ClassifierStatus.Error -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val icon = when (status) {
                        is ClassifierStatus.Loaded -> Icons.Default.CheckCircle
                        is ClassifierStatus.Error -> Icons.Default.ErrorOutline
                        else -> Icons.Default.Memory
                    }
                    Icon(imageVector = icon, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isImporting -> "Importing Model Files"
                            status is ClassifierStatus.Loaded -> "Model Loaded (Offline)"
                            status is ClassifierStatus.Loading -> "Loading Model..."
                            status is ClassifierStatus.ReadyToLoad -> "Files Ready (Not Loaded)"
                            status is ClassifierStatus.Error -> "Model Error"
                            else -> "Model Not Configured"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh model files")
                }
            }

            val detailText = when {
                isImporting -> importMessage ?: "Copying file into local storage..."
                status is ClassifierStatus.Loaded ->
                    "${status.modelId}\nONNX: ${status.onnxModelName} | Tokenizer: ${status.tokenizerName}"
                status is ClassifierStatus.Loading -> status.message
                status is ClassifierStatus.ReadyToLoad ->
                    "ONNX: ${status.onnxModelName} | Tokenizer: ${status.tokenizerName}"
                status is ClassifierStatus.Error -> status.message
                else -> "Import an INT8 .onnx model and SentencePiece spm.model from device storage."
            }
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
            )

            if (isImporting || status is ClassifierStatus.Loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status is ClassifierStatus.Loaded) {
                        OutlinedButton(onClick = onUnloadModel) {
                            Text("Unload Model")
                        }
                    } else if (canLoad) {
                        Button(onClick = onLoadModel) {
                            Text("Load Model into Memory")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalModelFilesCard(
    modelsDirectoryPath: String,
    onnxModel: StoredModelFile?,
    tokenizer: StoredModelFile?,
    config: StoredModelFile?,
    isBusy: Boolean,
    onPickOnnx: () -> Unit,
    onPickTokenizer: () -> Unit,
    onPickConfig: () -> Unit,
    onClearFiles: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Local Model Artifacts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (onnxModel != null || tokenizer != null || config != null) {
                    IconButton(onClick = onClearFiles, enabled = !isBusy) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Remove local model files",
                        )
                    }
                }
            }

            FileArtifactRow(
                label = "ONNX Model (.onnx)",
                file = onnxModel,
                buttonLabel = if (onnxModel == null) "Import" else "Replace",
                enabled = !isBusy,
                onPick = onPickOnnx,
            )
            FileArtifactRow(
                label = "SentencePiece Tokenizer (spm.model)",
                file = tokenizer,
                buttonLabel = if (tokenizer == null) "Import" else "Replace",
                enabled = !isBusy,
                onPick = onPickTokenizer,
            )
            FileArtifactRow(
                label = "Model Config (optional JSON)",
                file = config,
                buttonLabel = if (config == null) "Import" else "Replace",
                enabled = !isBusy,
                onPick = onPickConfig,
            )

            if (modelsDirectoryPath.isNotBlank()) {
                Text(
                    text = "Local directory: $modelsDirectoryPath",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FileArtifactRow(
    label: String,
    file: StoredModelFile?,
    buttonLabel: String,
    enabled: Boolean,
    onPick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = if (file != null) {
                    "${file.name} (${formatFileSize(file.sizeBytes)})"
                } else {
                    "Not imported"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(onClick = onPick, enabled = enabled) {
            Icon(
                imageVector = Icons.Default.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(buttonLabel)
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
        else -> "$bytes B"
    }
}
