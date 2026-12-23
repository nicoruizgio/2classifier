package com.screen.classifier.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.LlmParseStatus

@Composable
internal fun BackendSelectorChips(
    selectedBackend: ClassifierBackendType,
    onSelectBackend: (ClassifierBackendType) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selectedBackend == ClassifierBackendType.ONNX,
            onClick = { onSelectBackend(ClassifierBackendType.ONNX) },
            label = { Text("ONNX Zero-Shot") },
            modifier = Modifier.weight(1f),
        )
        FilterChip(
            selected = selectedBackend == ClassifierBackendType.LOCAL_LLM,
            onClick = { onSelectBackend(ClassifierBackendType.LOCAL_LLM) },
            label = { Text("Local LLM") },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun LocalLlmPromptPickerSection(
    isLocalLlmConfigured: Boolean,
    localLlmModelName: String?,
    availablePrompts: List<ClassificationPrompt>,
    selectedPromptId: Long?,
    onSelectPrompt: (Long) -> Unit,
    onOpenLocalLlmSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!isLocalLlmConfigured) {
            SetupShortcutBanner(
                message = "No .gguf model imported yet. Import a GGUF model in Model → Local LLM.",
                buttonLabel = "Open Local LLM Setup",
                onClick = onOpenLocalLlmSetup,
            )
        } else if (!localLlmModelName.isNullOrBlank()) {
            Text(
                text = "Model: $localLlmModelName",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (availablePrompts.isEmpty()) {
            SetupShortcutBanner(
                message = "No Classification Prompts saved yet. Create one in Model → Local LLM.",
                buttonLabel = "Create Prompt",
                onClick = onOpenLocalLlmSetup,
            )
        } else {
            Text(
                text = "Classification Prompt",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                availablePrompts.forEach { prompt ->
                    val isSelected = prompt.id == selectedPromptId
                    OutlinedCard(
                        onClick = { onSelectPrompt(prompt.id) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        ),
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelectPrompt(prompt.id) },
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = prompt.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = prompt.classes.joinToString(", ") { "${it.label}: ${it.code}" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
internal fun SetupShortcutBanner(
    message: String,
    buttonLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(onClick = onClick) {
                Icon(
                    imageVector = Icons.Default.Memory,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(buttonLabel)
            }
        }
    }
}

@Composable
internal fun RunEvaluationClassifierDialog(
    datasetName: String,
    candidateLabels: List<String>,
    selectedBackend: ClassifierBackendType,
    isOnnxConfigured: Boolean,
    isLocalLlmConfigured: Boolean,
    localLlmModelName: String?,
    availablePrompts: List<ClassificationPrompt>,
    selectedPromptId: Long?,
    onSelectBackend: (ClassifierBackendType) -> Unit,
    onSelectPrompt: (Long) -> Unit,
    onOpenModelSetup: (ModelSubTab) -> Unit,
    onConfirmRun: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canRun = when (selectedBackend) {
        ClassifierBackendType.ONNX -> isOnnxConfigured
        ClassifierBackendType.LOCAL_LLM -> isLocalLlmConfigured && availablePrompts.isNotEmpty()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Run Classifier") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Dataset: $datasetName",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                BackendSelectorChips(
                    selectedBackend = selectedBackend,
                    onSelectBackend = onSelectBackend,
                )

                when (selectedBackend) {
                    ClassifierBackendType.ONNX -> {
                        if (!isOnnxConfigured) {
                            SetupShortcutBanner(
                                message = "Import an ONNX model and SentencePiece tokenizer in Model → ONNX Zero-Shot first.",
                                buttonLabel = "Open ONNX Setup",
                                onClick = {
                                    onDismiss()
                                    onOpenModelSetup(ModelSubTab.ONNX_ZERO_SHOT)
                                },
                            )
                        } else {
                            Text(
                                text = "Candidate labels: ${candidateLabels.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            onOpenLocalLlmSetup = {
                                onDismiss()
                                onOpenModelSetup(ModelSubTab.LOCAL_LLM)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirmRun()
                },
                enabled = canRun,
            ) {
                Text("Run")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/** All class probabilities of one unit, with the predicted class in bold. Shows nothing when there are none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClassProbabilityList(
    classProbabilities: List<ClassProbability>,
    predictedCode: String?,
    modifier: Modifier = Modifier,
) {
    if (classProbabilities.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Class probabilities",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            classProbabilities.forEach { entry ->
                Text(
                    text = "${entry.label}: ${SessionFormatters.formatProbability(entry.probability)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (entry.code == predictedCode) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LlmPredictionDetailBlock(
    predictedLabel: String?,
    predictedCode: String?,
    parseStatus: LlmParseStatus,
    rawOutput: String?,
    modifier: Modifier = Modifier,
    classProbabilities: List<ClassProbability> = emptyList(),
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val statusColors = when (parseStatus) {
                LlmParseStatus.VALID -> MaterialTheme.colorScheme.primaryContainer to
                    MaterialTheme.colorScheme.onPrimaryContainer
                LlmParseStatus.INVALID_OUTPUT -> MaterialTheme.colorScheme.errorContainer to
                    MaterialTheme.colorScheme.onErrorContainer
                LlmParseStatus.INFERENCE_ERROR -> MaterialTheme.colorScheme.errorContainer to
                    MaterialTheme.colorScheme.onErrorContainer
            }
            Surface(
                color = statusColors.first,
                contentColor = statusColors.second,
                shape = MaterialTheme.shapes.small,
            ) {
                val labelText = when {
                    parseStatus == LlmParseStatus.VALID && !predictedLabel.isNullOrBlank() ->
                        SessionFormatters.formatPrediction(predictedLabel, predictedCode, classProbabilities)
                    parseStatus == LlmParseStatus.INVALID_OUTPUT -> "Invalid output"
                    else -> "Inference error"
                }
                Text(
                    text = labelText,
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
                    text = parseStatus.name,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        ClassProbabilityList(classProbabilities, predictedCode)

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Raw LLM Output",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = rawOutput?.takeIf { it.isNotBlank() } ?: "(empty)",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
