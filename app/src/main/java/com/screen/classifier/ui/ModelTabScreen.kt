package com.screen.classifier.ui

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.screen.classifier.domain.ClassificationPrompt

enum class ModelSubTab(val label: String) {
    ONNX_ZERO_SHOT("ONNX Zero-Shot"),
    LOCAL_LLM("Local LLM"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelTabScreen(
    selectedSubTab: ModelSubTab,
    onSelectSubTab: (ModelSubTab) -> Unit,
    onnxUiState: ModelSetupUiState,
    onImportOnnxModel: (Uri) -> Unit,
    onImportTokenizer: (Uri) -> Unit,
    onImportConfig: (Uri) -> Unit,
    onLoadOnnxModel: () -> Unit,
    onUnloadOnnxModel: () -> Unit,
    onRefreshOnnx: () -> Unit,
    onClearOnnxFiles: () -> Unit,
    onOnnxTestTextChanged: (String) -> Unit,
    onOnnxCandidateLabelsChanged: (String) -> Unit,
    onRunOnnxTest: () -> Unit,
    localLlmUiState: LocalLlmSetupUiState,
    onImportGgufModel: (Uri) -> Unit,
    onLoadLocalLlm: () -> Unit,
    onUnloadLocalLlm: () -> Unit,
    onRefreshLocalLlm: () -> Unit,
    onClearLocalLlmFiles: () -> Unit,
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
    onLocalLlmTestTextChanged: (String) -> Unit,
    onRunLocalLlmTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedSubTab.ordinal) {
            ModelSubTab.entries.forEach { tab ->
                Tab(
                    selected = selectedSubTab == tab,
                    onClick = { onSelectSubTab(tab) },
                    text = { Text(tab.label) },
                )
            }
        }

        when (selectedSubTab) {
            ModelSubTab.ONNX_ZERO_SHOT -> {
                ModelSetupScreen(
                    uiState = onnxUiState,
                    onImportOnnxModel = onImportOnnxModel,
                    onImportTokenizer = onImportTokenizer,
                    onImportConfig = onImportConfig,
                    onLoadModel = onLoadOnnxModel,
                    onUnloadModel = onUnloadOnnxModel,
                    onRefresh = onRefreshOnnx,
                    onClearFiles = onClearOnnxFiles,
                    onTestTextChanged = onOnnxTestTextChanged,
                    onCandidateLabelsChanged = onOnnxCandidateLabelsChanged,
                    onRunTest = onRunOnnxTest,
                    modifier = Modifier.weight(1f),
                )
            }
            ModelSubTab.LOCAL_LLM -> {
                LocalLlmSetupScreen(
                    uiState = localLlmUiState,
                    onImportGgufModel = onImportGgufModel,
                    onLoadModel = onLoadLocalLlm,
                    onUnloadModel = onUnloadLocalLlm,
                    onRefresh = onRefreshLocalLlm,
                    onClearFiles = onClearLocalLlmFiles,
                    onOpenCreatePrompt = onOpenCreatePrompt,
                    onOpenEditPrompt = onOpenEditPrompt,
                    onDismissPromptEditor = onDismissPromptEditor,
                    onUpdateEditorName = onUpdateEditorName,
                    onUpdateEditorInstructions = onUpdateEditorInstructions,
                    onUpdateEditorClassLabel = onUpdateEditorClassLabel,
                    onUpdateEditorClassCode = onUpdateEditorClassCode,
                    onAddEditorClassRow = onAddEditorClassRow,
                    onRemoveEditorClassRow = onRemoveEditorClassRow,
                    onSelectEditorNegativeClass = onSelectEditorNegativeClass,
                    onSavePromptEditor = onSavePromptEditor,
                    onDeletePrompt = onDeletePrompt,
                    onSelectTestPrompt = onSelectTestPrompt,
                    onTestTextChanged = onLocalLlmTestTextChanged,
                    onRunAdHocTest = onRunLocalLlmTest,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
