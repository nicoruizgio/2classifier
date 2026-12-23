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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.StoredModelFile
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptValidator
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalLlmSetupScreen(
    uiState: LocalLlmSetupUiState,
    onImportGgufModel: (Uri) -> Unit,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onRefresh: () -> Unit,
    onClearFiles: () -> Unit,
    onOpenCreatePrompt: () -> Unit,
    onOpenEditPrompt: (ClassificationPrompt) -> Unit,
    onDismissPromptEditor: () -> Unit,
    onUpdateEditorName: (String) -> Unit,
    onUpdateEditorInstructions: (String) -> Unit,
    onUpdateEditorClassLabel: (Int, String) -> Unit,
    onUpdateEditorClassCode: (Int, String) -> Unit,
    onAddEditorClassRow: () -> Unit,
    onRemoveEditorClassRow: (Int) -> Unit,
    onSelectEditorNegativeClass: (String?) -> Unit,
    onSavePromptEditor: () -> Unit,
    onDeletePrompt: (Long) -> Unit,
    onSelectTestPrompt: (Long) -> Unit,
    onTestTextChanged: (String) -> Unit,
    onRunAdHocTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showClearDialog by remember { mutableStateOf(false) }
    var promptPendingDelete by remember { mutableStateOf<ClassificationPrompt?>(null) }

    val ggufPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportGgufModel(uri)
    }

    val isModelBusy = uiState.isImporting || uiState.llmStatus is LocalLlmStatus.Loading

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "llm_status_card") {
            LocalLlmStatusCard(
                status = uiState.llmStatus,
                ggufModel = uiState.storage.ggufModel,
                isImporting = uiState.isImporting,
                importMessage = uiState.importMessage,
                canLoad = uiState.storage.isConfigured,
                onLoadModel = onLoadModel,
                onUnloadModel = onUnloadModel,
                onRefresh = onRefresh,
            )
        }

        if (uiState.errorMessage != null) {
            item(key = "llm_error_banner") {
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

        item(key = "llm_gguf_file_card") {
            LocalLlmModelFileCard(
                modelsDirectoryPath = uiState.storage.modelsDirectoryPath,
                ggufModel = uiState.storage.ggufModel,
                isBusy = isModelBusy,
                onPickGguf = { ggufPicker.launch(arrayOf("*/*")) },
                onClearFiles = { showClearDialog = true },
            )
        }

        item(key = "classification_prompts_card") {
            ClassificationPromptsCard(
                prompts = uiState.prompts,
                onCreatePrompt = onOpenCreatePrompt,
                onEditPrompt = onOpenEditPrompt,
                onRequestDeletePrompt = { promptPendingDelete = it },
            )
        }

        item(key = "llm_ad_hoc_test_card") {
            LocalLlmAdHocTestCard(
                prompts = uiState.prompts,
                selectedPromptId = uiState.selectedTestPromptId,
                testText = uiState.testText,
                isRunningTest = uiState.isRunningTest,
                canRun = uiState.storage.isConfigured &&
                    uiState.selectedTestPromptId != null &&
                    !isModelBusy &&
                    !uiState.isRunningTest,
                lastResult = uiState.lastTestResult,
                onSelectPrompt = onSelectTestPrompt,
                onTestTextChanged = onTestTextChanged,
                onRunTest = onRunAdHocTest,
            )
        }
    }

    val activeEditor = uiState.editor
    if (activeEditor != null) {
        ClassificationPromptEditorDialog(
            editor = activeEditor,
            preview = uiState.editorPromptPreview.orEmpty(),
            modelKind = uiState.editorModelKind,
            isModelLoaded = uiState.llmStatus is LocalLlmStatus.Loaded,
            onDismiss = onDismissPromptEditor,
            onNameChanged = onUpdateEditorName,
            onInstructionsChanged = onUpdateEditorInstructions,
            onClassLabelChanged = onUpdateEditorClassLabel,
            onClassCodeChanged = onUpdateEditorClassCode,
            onAddClassRow = onAddEditorClassRow,
            onRemoveClassRow = onRemoveEditorClassRow,
            onSelectNegativeClass = onSelectEditorNegativeClass,
            onSave = onSavePromptEditor,
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Remove local GGUF model?") },
            text = {
                Text("This unloads the Local LLM and deletes the imported .gguf model from the app's local storage directory.")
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

    val deletingPrompt = promptPendingDelete
    if (deletingPrompt != null) {
        AlertDialog(
            onDismissRequest = { promptPendingDelete = null },
            title = { Text("Delete Classification Prompt?") },
            text = {
                Text("Delete \"${deletingPrompt.name}\"? Existing Evaluation Runs will keep their stored results, but this prompt will no longer be available for new runs.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        promptPendingDelete = null
                        onDeletePrompt(deletingPrompt.id)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { promptPendingDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun LocalLlmStatusCard(
    status: LocalLlmStatus,
    ggufModel: StoredModelFile?,
    isImporting: Boolean,
    importMessage: String?,
    canLoad: Boolean,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onRefresh: () -> Unit,
) {
    val containerColor = when (status) {
        is LocalLlmStatus.Loaded -> MaterialTheme.colorScheme.primaryContainer
        is LocalLlmStatus.Error -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (status) {
        is LocalLlmStatus.Loaded -> MaterialTheme.colorScheme.onPrimaryContainer
        is LocalLlmStatus.Error -> MaterialTheme.colorScheme.onErrorContainer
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
                        is LocalLlmStatus.Loaded -> Icons.Default.CheckCircle
                        is LocalLlmStatus.Error -> Icons.Default.ErrorOutline
                        else -> Icons.Default.Memory
                    }
                    Icon(imageVector = icon, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isImporting -> "Importing GGUF Model"
                            status is LocalLlmStatus.Loaded -> "Local LLM Loaded (Offline)"
                            status is LocalLlmStatus.Loading -> "Loading Local LLM..."
                            status is LocalLlmStatus.ReadyToLoad -> "GGUF Ready (Not Loaded)"
                            status is LocalLlmStatus.Error -> "Local LLM Error"
                            else -> "Local LLM Not Configured"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh local LLM files")
                }
            }

            val detailText = when {
                isImporting -> importMessage ?: "Copying .gguf file into local storage..."
                status is LocalLlmStatus.Loaded -> {
                    val sizePart = ggufModel?.let { " (${formatGgufSize(it.sizeBytes)})" } ?: ""
                    "${status.modelName}$sizePart\nContext window: ${status.contextSize} tokens"
                }
                status is LocalLlmStatus.Loading -> status.message
                status is LocalLlmStatus.ReadyToLoad ->
                    "${status.modelName} (${formatGgufSize(status.sizeBytes)})"
                status is LocalLlmStatus.Error -> status.message
                else -> "Import a .gguf model (recommended: ${LocalLlmModelStore.DEFAULT_GGUF_NAME}) from device storage."
            }
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
            )

            if (isImporting || status is LocalLlmStatus.Loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status is LocalLlmStatus.Loaded) {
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
private fun LocalLlmModelFileCard(
    modelsDirectoryPath: String,
    ggufModel: StoredModelFile?,
    isBusy: Boolean,
    onPickGguf: () -> Unit,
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
                    text = "Local GGUF Model",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (ggufModel != null) {
                    IconButton(onClick = onClearFiles, enabled = !isBusy) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Remove local GGUF model",
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GGUF Model File (.gguf)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (ggufModel != null) {
                            "${ggufModel.name} (${formatGgufSize(ggufModel.sizeBytes)})"
                        } else {
                            "Not imported"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onPickGguf, enabled = !isBusy) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (ggufModel == null) "Import" else "Replace")
                }
            }

            Text(
                text = "Offline setup: Transfer a GGUF model (recommended: the official ${LocalLlmModelStore.DEFAULT_GGUF_NAME}) to your device and import it here. This app has zero internet permission and runs all inference strictly on-device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun ClassificationPromptsCard(
    prompts: List<ClassificationPrompt>,
    onCreatePrompt: () -> Unit,
    onEditPrompt: (ClassificationPrompt) -> Unit,
    onRequestDeletePrompt: (ClassificationPrompt) -> Unit,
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
                    text = "Classification Prompts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedButton(onClick = onCreatePrompt) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Prompt")
                }
            }

            if (prompts.isEmpty()) {
                Text(
                    text = "No Classification Prompts yet. Create one with task instructions and mutually exclusive label -> code mappings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                prompts.forEach { prompt ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = prompt.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = prompt.classes.joinToString(", ") { "${it.label} -> ${it.code}" },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (prompt.negativeClassLabel != null) {
                                    Text(
                                        text = "Negative/baseline: ${prompt.negativeClassLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row {
                                IconButton(onClick = { onEditPrompt(prompt) }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit ${prompt.name}",
                                    )
                                }
                                IconButton(onClick = { onRequestDeletePrompt(prompt) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete ${prompt.name}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val LocalLlmModelKind.instructionsHelp: String
    get() = when (this) {
        LocalLlmModelKind.DECISION ->
            "The Content Unit text always comes first. If you write {{text}}, the model reads \"the text above\"."
        LocalLlmModelKind.GENERATIVE ->
            "Say what each class includes. Optional: use {{text}} where the Content Unit text should be " +
                "inserted; otherwise it is appended automatically."
    }

private val LocalLlmModelKind.classesHelp: String
    get() = when (this) {
        LocalLlmModelKind.DECISION ->
            "d1 reads the class labels, not the output codes, so make the labels descriptive."
        LocalLlmModelKind.GENERATIVE ->
            "This model answers with an output code, so use words as codes: \"political\", not \"1\"."
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClassificationPromptEditorDialog(
    editor: ClassificationPromptEditorState,
    preview: String,
    modelKind: LocalLlmModelKind,
    isModelLoaded: Boolean,
    onDismiss: () -> Unit,
    onNameChanged: (String) -> Unit,
    onInstructionsChanged: (String) -> Unit,
    onClassLabelChanged: (Int, String) -> Unit,
    onClassCodeChanged: (Int, String) -> Unit,
    onAddClassRow: () -> Unit,
    onRemoveClassRow: (Int) -> Unit,
    onSelectNegativeClass: (String?) -> Unit,
    onSave: () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (!editor.isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .heightIn(max = 680.dp),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (editor.isEditing) {
                        "Edit Classification Prompt"
                    } else {
                        "New Classification Prompt"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = editor.name,
                        onValueChange = onNameChanged,
                        label = { Text("Prompt name") },
                        placeholder = { Text("e.g., Political Speech Binary") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = editor.instructions,
                        onValueChange = onInstructionsChanged,
                        label = { Text("Task instructions") },
                        placeholder = { Text("Describe the coding rules for this task...") },
                        supportingText = {
                            Text(modelKind.instructionsHelp)
                        },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Classes (label -> code)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TextButton(onClick = onAddClassRow) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add Class")
                        }
                    }

                    Text(
                        text = modelKind.classesHelp,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    val canRemoveRow = editor.classes.size > ClassificationPromptValidator.MIN_CLASS_COUNT
                    editor.classes.forEachIndexed { index, entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = entry.label,
                                onValueChange = { onClassLabelChanged(index, it) },
                                label = { Text("Label ${index + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = entry.code,
                                onValueChange = { onClassCodeChanged(index, it) },
                                label = { Text("Code") },
                                singleLine = true,
                                modifier = Modifier.width(92.dp),
                            )
                            IconButton(
                                onClick = { onRemoveClassRow(index) },
                                enabled = canRemoveRow,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Remove class ${index + 1}",
                                )
                            }
                        }
                    }

                    val definedLabels = editor.classes
                        .map { it.label.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Negative / baseline class (optional)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Select a baseline class if this prompt aligns with binary ground truth.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = editor.negativeClassLabel == null,
                                onClick = { onSelectNegativeClass(null) },
                                label = { Text("None") },
                            )
                            definedLabels.forEach { label ->
                                FilterChip(
                                    selected = editor.negativeClassLabel.equals(label, ignoreCase = true),
                                    onClick = { onSelectNegativeClass(label) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    if (editor.validationErrors.isNotEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                editor.validationErrors.forEach { err ->
                                    Text(
                                        text = "• $err",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Live Rendered Prompt Preview",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (isModelLoaded) {
                                "What the loaded model reads."
                            } else {
                                "No model is loaded. This is what d1 reads."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = preview,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !editor.isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onSave,
                        enabled = !editor.isSaving,
                    ) {
                        if (editor.isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text("Save Prompt")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalLlmAdHocTestCard(
    prompts: List<ClassificationPrompt>,
    selectedPromptId: Long?,
    testText: String,
    isRunningTest: Boolean,
    canRun: Boolean,
    lastResult: LocalLlmAdHocTestResult?,
    onSelectPrompt: (Long) -> Unit,
    onTestTextChanged: (String) -> Unit,
    onRunTest: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Offline Local LLM Test",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Select a saved Classification Prompt and run single-text grammar-constrained classification strictly on-device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (prompts.isEmpty()) {
                Text(
                    text = "Create a Classification Prompt above to run an ad-hoc test.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "Classification Prompt",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    prompts.forEach { prompt ->
                        FilterChip(
                            selected = prompt.id == selectedPromptId,
                            onClick = { onSelectPrompt(prompt.id) },
                            label = { Text(prompt.name) },
                        )
                    }
                }
            }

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
                value = testText,
                onValueChange = onTestTextChanged,
                label = { Text("Sample text") },
                placeholder = { Text("Paste a caption or comment in any language...") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = onRunTest,
                enabled = canRun,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isRunningTest) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Running local LLM inference...")
                } else {
                    Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run Local LLM Test")
                }
            }

            if (lastResult != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                AdHocTestResultCard(result = lastResult)
            }
        }
    }
}

@Composable
private fun AdHocTestResultCard(result: LocalLlmAdHocTestResult) {
    val containerColor = when (result) {
        is LocalLlmAdHocTestResult.Parsed -> MaterialTheme.colorScheme.primaryContainer
        is LocalLlmAdHocTestResult.InvalidOutput -> MaterialTheme.colorScheme.tertiaryContainer
        is LocalLlmAdHocTestResult.Error -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when (result) {
        is LocalLlmAdHocTestResult.Parsed -> MaterialTheme.colorScheme.onPrimaryContainer
        is LocalLlmAdHocTestResult.InvalidOutput -> MaterialTheme.colorScheme.onTertiaryContainer
        is LocalLlmAdHocTestResult.Error -> MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val icon = when (result) {
                        is LocalLlmAdHocTestResult.Parsed -> Icons.Default.CheckCircle
                        is LocalLlmAdHocTestResult.InvalidOutput -> Icons.Default.WarningAmber
                        is LocalLlmAdHocTestResult.Error -> Icons.Default.ErrorOutline
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when (result) {
                            is LocalLlmAdHocTestResult.Parsed -> "Parsed Classification"
                            is LocalLlmAdHocTestResult.InvalidOutput -> "Invalid / Unparseable Output"
                            is LocalLlmAdHocTestResult.Error -> "Inference Error"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "${result.durationMs} ms",
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            when (result) {
                is LocalLlmAdHocTestResult.Parsed -> {
                    Text(
                        text = "Label: ${result.label}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Matched code: ${result.code}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    ClassProbabilityList(result.classProbabilities, predictedCode = result.code)
                    Text(
                        text = "Raw LLM output: \"${result.rawOutput}\"",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (result.truncated) {
                        Text(
                            text = "Note: Input text was truncated to fit the model context window.",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                is LocalLlmAdHocTestResult.InvalidOutput -> {
                    Text(
                        text = "The model output did not match any configured output code for \"${result.promptName}\".",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "Raw LLM output: \"${result.rawOutput}\"",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (result.truncated) {
                        Text(
                            text = "Note: Input text was truncated to fit the model context window.",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                is LocalLlmAdHocTestResult.Error -> {
                    Text(
                        text = result.message,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

private fun formatGgufSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
        else -> "$bytes B"
    }
}
