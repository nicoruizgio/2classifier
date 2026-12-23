package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.LocalLlmBatchClassifier
import com.screen.classifier.classifier.LocalLlmGenerationOptions
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelKind
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.LocalLlmStorageSnapshot
import com.screen.classifier.classifier.LocalLlmUnitClassification
import com.screen.classifier.coroutines.runCatchingCancellable
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.domain.ClassProbability
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassificationPromptValidationResult
import com.screen.classifier.domain.ClassificationPromptValidator
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ClassificationPromptEditorState(
    val editingPromptId: Long? = null,
    val name: String = "",
    val instructions: String = "",
    val classes: List<ClassificationPromptClass> = defaultClasses(),
    val negativeClassLabel: String? = null,
    val validationErrors: List<String> = emptyList(),
    val isSaving: Boolean = false,
) {
    val isEditing: Boolean
        get() = editingPromptId != null

    companion object {
        fun defaultClasses(): List<ClassificationPromptClass> = listOf(
            ClassificationPromptClass(label = "", code = "1"),
            ClassificationPromptClass(label = "", code = "2"),
        )
    }
}

sealed interface LocalLlmAdHocTestResult {
    val promptName: String
    val durationMs: Long

    data class Parsed(
        override val promptName: String,
        val label: String,
        val code: String,
        val rawOutput: String,
        val truncated: Boolean,
        override val durationMs: Long,
        /** Empty when the model gives no probabilities. */
        val classProbabilities: List<ClassProbability> = emptyList(),
    ) : LocalLlmAdHocTestResult

    data class InvalidOutput(
        override val promptName: String,
        val rawOutput: String,
        val truncated: Boolean,
        override val durationMs: Long,
    ) : LocalLlmAdHocTestResult

    data class Error(
        override val promptName: String,
        val message: String,
        override val durationMs: Long,
    ) : LocalLlmAdHocTestResult
}

private fun LocalLlmUnitClassification.toAdHocTestResult(
    promptName: String,
    durationMs: Long,
): LocalLlmAdHocTestResult = when (parseStatus) {
    LlmParseStatus.VALID -> LocalLlmAdHocTestResult.Parsed(
        promptName = promptName,
        label = predictedLabel.orEmpty(),
        code = predictedCode.orEmpty(),
        rawOutput = rawOutput,
        truncated = wasTruncated,
        durationMs = durationMs,
        classProbabilities = classProbabilities,
    )
    LlmParseStatus.INVALID_OUTPUT -> LocalLlmAdHocTestResult.InvalidOutput(
        promptName = promptName,
        rawOutput = rawOutput,
        truncated = wasTruncated,
        durationMs = durationMs,
    )
    LlmParseStatus.INFERENCE_ERROR -> LocalLlmAdHocTestResult.Error(
        promptName = promptName,
        message = rawOutput,
        durationMs = durationMs,
    )
}

data class LocalLlmSetupUiState(
    val storage: LocalLlmStorageSnapshot = LocalLlmStorageSnapshot(""),
    val llmStatus: LocalLlmStatus = LocalLlmStatus.NotConfigured,
    val isImporting: Boolean = false,
    val importMessage: String? = null,
    val prompts: List<ClassificationPrompt> = emptyList(),
    val editor: ClassificationPromptEditorState? = null,
    val selectedTestPromptId: Long? = null,
    val testText: String = "",
    val isRunningTest: Boolean = false,
    val lastTestResult: LocalLlmAdHocTestResult? = null,
    val errorMessage: String? = null,
) {
    /** The kind of model the prompt editor writes for: the loaded one, or a decision model if none is loaded. */
    val editorModelKind: LocalLlmModelKind
        get() = (llmStatus as? LocalLlmStatus.Loaded)?.kind ?: LocalLlmModelKind.DECISION

    /** What the model will read for the prompt being edited, or why it cannot read it. */
    val editorPromptPreview: String?
        get() = editor?.let {
            LocalLlmBatchClassifier.previewPrompt(it.instructions, it.classes, editorModelKind)
                .getOrElse { error -> error.message ?: "This prompt cannot be shown." }
        }
}

private data class LocalLlmInteractionState(
    val isImporting: Boolean = false,
    val importMessage: String? = null,
    val editor: ClassificationPromptEditorState? = null,
    val selectedTestPromptId: Long? = null,
    val testText: String = "",
    val isRunningTest: Boolean = false,
    val lastTestResult: LocalLlmAdHocTestResult? = null,
    val errorMessage: String? = null,
)

class LocalLlmSetupViewModel(
    private val localLlmManager: LocalLlmManager,
    private val promptRepository: ClassificationPromptRepository,
) : ViewModel() {

    private val interaction = MutableStateFlow(LocalLlmInteractionState())

    val uiState: StateFlow<LocalLlmSetupUiState> = combine(
        localLlmManager.modelStore.snapshot,
        localLlmManager.status,
        promptRepository.observePrompts(),
        interaction,
    ) { storage, status, prompts, ui ->
        val effectiveSelectedPromptId = ui.selectedTestPromptId
            ?.takeIf { id -> prompts.any { it.id == id } }
            ?: prompts.firstOrNull()?.id

        LocalLlmSetupUiState(
            storage = storage,
            llmStatus = status,
            isImporting = ui.isImporting,
            importMessage = ui.importMessage,
            prompts = prompts,
            editor = ui.editor,
            selectedTestPromptId = effectiveSelectedPromptId,
            testText = ui.testText,
            isRunningTest = ui.isRunningTest,
            lastTestResult = ui.lastTestResult,
            errorMessage = ui.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LocalLlmSetupUiState(
            storage = localLlmManager.modelStore.snapshot.value,
            llmStatus = localLlmManager.status.value,
        ),
    )

    fun refresh() {
        viewModelScope.launch {
            localLlmManager.refreshStorage()
        }
    }

    fun importGgufModel(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            interaction.update {
                it.copy(
                    isImporting = true,
                    importMessage = "Importing GGUF model...",
                    errorMessage = null,
                )
            }
            val result = runCatchingCancellable {
                localLlmManager.unloadModel()
                withContext(Dispatchers.IO) {
                    localLlmManager.modelStore.importGgufModel(appContext, uri)
                }
                localLlmManager.refreshStorage()
            }
            interaction.update { current ->
                current.copy(
                    isImporting = false,
                    importMessage = null,
                    errorMessage = result.exceptionOrNull()?.let { err ->
                        err.message ?: "Import failed (${err.javaClass.simpleName})"
                    },
                )
            }
        }
    }

    fun loadModel() {
        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null) }
            val result = localLlmManager.loadModel()
            result.exceptionOrNull()?.let { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Failed to load local LLM model.")
                }
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            localLlmManager.unloadModel()
        }
    }

    fun clearModelFiles() {
        viewModelScope.launch {
            localLlmManager.unloadModel()
            withContext(Dispatchers.IO) {
                localLlmManager.modelStore.clearAll()
            }
            localLlmManager.refreshStorage()
            interaction.update {
                it.copy(
                    lastTestResult = null,
                    errorMessage = null,
                )
            }
        }
    }

    fun openCreatePromptEditor() {
        interaction.update {
            it.copy(
                editor = ClassificationPromptEditorState(),
                errorMessage = null,
            )
        }
    }

    fun openEditPromptEditor(prompt: ClassificationPrompt) {
        interaction.update {
            it.copy(
                editor = ClassificationPromptEditorState(
                    editingPromptId = prompt.id,
                    name = prompt.name,
                    instructions = prompt.instructions,
                    classes = prompt.classes,
                    negativeClassLabel = prompt.negativeClassLabel,
                ),
                errorMessage = null,
            )
        }
    }

    fun dismissPromptEditor() {
        interaction.update { it.copy(editor = null) }
    }

    fun updateEditorName(name: String) {
        updateEditor { it.copy(name = name, validationErrors = emptyList()) }
    }

    fun updateEditorInstructions(instructions: String) {
        updateEditor { it.copy(instructions = instructions, validationErrors = emptyList()) }
    }

    fun updateEditorClassLabel(index: Int, label: String) {
        updateEditor { editor ->
            if (index !in editor.classes.indices) return@updateEditor editor
            val previousLabel = editor.classes[index].label
            val updatedClasses = editor.classes.toMutableList().apply {
                this[index] = this[index].copy(label = label)
            }
            val updatedNegative = when {
                editor.negativeClassLabel == null -> null
                editor.negativeClassLabel.equals(previousLabel.trim(), ignoreCase = true) ->
                    label.trim().takeIf { it.isNotEmpty() }
                else -> editor.negativeClassLabel
            }
            editor.copy(
                classes = updatedClasses,
                negativeClassLabel = updatedNegative,
                validationErrors = emptyList(),
            )
        }
    }

    fun updateEditorClassCode(index: Int, code: String) {
        updateEditor { editor ->
            if (index !in editor.classes.indices) return@updateEditor editor
            val updatedClasses = editor.classes.toMutableList().apply {
                this[index] = this[index].copy(code = code)
            }
            editor.copy(
                classes = updatedClasses,
                validationErrors = emptyList(),
            )
        }
    }

    fun addEditorClassRow() {
        updateEditor { editor ->
            val nextCode = (editor.classes.size + 1).toString()
            editor.copy(
                classes = editor.classes + ClassificationPromptClass(label = "", code = nextCode),
                validationErrors = emptyList(),
            )
        }
    }

    fun removeEditorClassRow(index: Int) {
        updateEditor { editor ->
            if (editor.classes.size <= ClassificationPromptValidator.MIN_CLASS_COUNT ||
                index !in editor.classes.indices
            ) {
                return@updateEditor editor
            }
            val removedLabel = editor.classes[index].label.trim()
            val updatedClasses = editor.classes.toMutableList().apply { removeAt(index) }
            val updatedNegative = if (
                editor.negativeClassLabel != null &&
                editor.negativeClassLabel.equals(removedLabel, ignoreCase = true)
            ) {
                null
            } else {
                editor.negativeClassLabel
            }
            editor.copy(
                classes = updatedClasses,
                negativeClassLabel = updatedNegative,
                validationErrors = emptyList(),
            )
        }
    }

    fun selectEditorNegativeClass(label: String?) {
        updateEditor { editor ->
            editor.copy(
                negativeClassLabel = label?.trim()?.takeIf { it.isNotEmpty() },
                validationErrors = emptyList(),
            )
        }
    }

    fun savePromptEditor() {
        val currentEditor = interaction.value.editor ?: return
        if (currentEditor.isSaving) return

        val draft = ClassificationPromptDraft(
            name = currentEditor.name,
            instructions = currentEditor.instructions,
            classes = currentEditor.classes,
            negativeClassLabel = currentEditor.negativeClassLabel,
        )

        when (val validation = ClassificationPromptValidator.validate(draft)) {
            is ClassificationPromptValidationResult.Invalid -> {
                updateEditor { it.copy(validationErrors = validation.errors) }
                return
            }
            is ClassificationPromptValidationResult.Valid -> {
                val validDraft = validation.draft
                val editingId = currentEditor.editingPromptId
                updateEditor { it.copy(isSaving = true, validationErrors = emptyList()) }
                viewModelScope.launch {
                    val result = runCatchingCancellable {
                        if (editingId == null) {
                            promptRepository.createPrompt(validDraft)
                        } else {
                            promptRepository.updatePrompt(editingId, validDraft)
                        }
                    }
                    interaction.update { state ->
                        result.fold(
                            onSuccess = { saved ->
                                state.copy(
                                    editor = null,
                                    selectedTestPromptId = state.selectedTestPromptId ?: saved.id,
                                    errorMessage = null,
                                )
                            },
                            onFailure = { err ->
                                state.copy(
                                    editor = state.editor?.copy(
                                        isSaving = false,
                                        validationErrors = listOf(
                                            err.message ?: "Failed to save Classification Prompt.",
                                        ),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    fun deletePrompt(promptId: Long) {
        viewModelScope.launch {
            val result = runCatchingCancellable {
                promptRepository.deletePrompt(promptId)
            }
            result.exceptionOrNull()?.let { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Failed to delete Classification Prompt.")
                }
            }
        }
    }

    fun selectTestPrompt(promptId: Long) {
        interaction.update {
            it.copy(
                selectedTestPromptId = promptId,
                errorMessage = null,
            )
        }
    }

    fun updateTestText(text: String) {
        interaction.update {
            it.copy(
                testText = text,
                errorMessage = null,
            )
        }
    }

    fun runAdHocTest() {
        val currentState = uiState.value
        val text = interaction.value.testText.trim()
        if (text.isEmpty()) {
            interaction.update { it.copy(errorMessage = "Enter sample text to classify.") }
            return
        }
        val promptId = currentState.selectedTestPromptId
        if (promptId == null) {
            interaction.update { it.copy(errorMessage = "Create and select a Classification Prompt first.") }
            return
        }

        viewModelScope.launch {
            val prompt = promptRepository.getPrompt(promptId)
            if (prompt == null) {
                interaction.update {
                    it.copy(errorMessage = "Selected Classification Prompt no longer exists.")
                }
                return@launch
            }

            interaction.update {
                it.copy(
                    isRunningTest = true,
                    errorMessage = null,
                )
            }

            val startMs = System.currentTimeMillis()
            val classification = localLlmManager.ensureModelLoaded().map { loaded ->
                LocalLlmBatchClassifier.classifyUnit(
                    instructions = prompt.instructions,
                    classes = prompt.classes,
                    contentUnitText = text,
                    kind = loaded.kind,
                    model = localLlmManager,
                    options = LocalLlmGenerationOptions(contextSize = loaded.contextSize),
                )
            }
            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

            val adHocResult = classification.fold(
                onSuccess = { it.toAdHocTestResult(prompt.name, elapsedMs) },
                onFailure = { err ->
                    LocalLlmAdHocTestResult.Error(
                        promptName = prompt.name,
                        message = err.message ?: "Failed to load local LLM model.",
                        durationMs = elapsedMs,
                    )
                },
            )

            interaction.update {
                it.copy(
                    isRunningTest = false,
                    lastTestResult = adHocResult,
                    errorMessage = null,
                )
            }
        }
    }

    fun dismissError() {
        interaction.update { it.copy(errorMessage = null) }
    }

    private fun updateEditor(
        transform: (ClassificationPromptEditorState) -> ClassificationPromptEditorState,
    ) {
        interaction.update { state ->
            val editor = state.editor ?: return@update state
            state.copy(editor = transform(editor))
        }
    }

    class Factory(
        private val localLlmManager: LocalLlmManager,
        private val promptRepository: ClassificationPromptRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(LocalLlmSetupViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return LocalLlmSetupViewModel(
                localLlmManager = localLlmManager,
                promptRepository = promptRepository,
            ) as T
        }
    }
}
